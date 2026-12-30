package com.ucamp.app.domain.personalized.question;

import com.ucamp.app.domain.personalized.planner.OptionKind;
import com.ucamp.app.domain.personalized.planner.Topic;
import com.ucamp.app.domain.personalized.question.PersonalizedQuestionValidator.Violation;
import com.ucamp.app.domain.recommendation.pipeline.InputFormatter;
import com.ucamp.app.domain.recommendation.pipeline.PromptTemplates;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import com.ucamp.app.infra.llm.LlmCallException;
import com.ucamp.app.infra.llm.LlmClient;
import com.ucamp.app.infra.llm.LlmMessage;
import com.ucamp.app.infra.llm.LlmProperties;
import com.ucamp.app.infra.llm.LlmRequest;
import com.ucamp.app.infra.llm.LlmResponse;
import com.ucamp.app.infra.llm.LlmUnavailableException;
import com.ucamp.app.infra.llm.guard.LlmGuardProperties;
import com.ucamp.app.infra.llm.log.LlmCallLog;
import com.ucamp.app.infra.llm.log.LlmCallLogService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

// [학습] ========== 학습 42/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] ② 질문 만들기. 서버가 정해 준 주제로 LLM이 질문 문장과 선택지를 쓰게 한다.
// [학습] [이미 아는 구조] StructuredPipeline.callLlm()과 같은 패턴이다: 호출 → 검증 → 이유 붙여 1회 재요청 → 그래도 틀리면 실패.
// [학습] [다른 점] 빨라야 하므로 추론 강도가 낮고(low), 실패하면 비상 경로 없이 예외를 던진다.
// [학습] [다음] 학습 43 TopicPurposes
/**
 * 맞춤 질문 1개 생성 (설계 6장): 구조화 출력 → 서버 검증 → 실패 시 이유를 붙여 1회 재요청.
 * V1 추천 파이프라인(StructuredPipeline)과 같은 방식이다.
 * - 첫 호출 검증 실패: 그 로그 행 outcome = VALIDATION_FAIL, 재요청은 call_tag = PQ_QUESTION_REPAIR
 * - 재요청도 실패: 재요청 로그 행 outcome = PARSE_FAIL → QuestionGenerationException (PQ005)
 * 모델은 추천과 같은 모델(llm.model), 추론 강도 low, 출력 한도 500 토큰. DB 트랜잭션 밖에서 부른다.
 * 첫 시도가 늦으면 이중 요청 (QuestionHedge, 기본 꺼짐).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PersonalizedQuestionGenerator {
    // [학습] 기록용 이름표들. PQ는 맞춤 질문(Personalized Question)을 뜻한다.
    public static final String PIPELINE_VERSION = "PQ";
    public static final String PROMPT_VERSION = "pq1.2";
    // [학습] 모델이 덜 고민하고 빨리 답하게 하는 설정.
    public static final String REASONING_EFFORT = "low";
    public static final int MAX_TOKENS = 500;
    // [학습] 두 개까지 고를 수 있는 질문 끝에 붙이는 안내.
    public static final String MULTI_SUFFIX = "(최대 2개)";

    // [학습] LLM 창구. LlmClient(학습 16)
    private final LlmClient llmClient;
    private final LlmCallLogService llmCallLogService;
    private final LlmProperties llmProperties;
    private final LlmGuardProperties guardProperties;
    // [학습] pq/ 폴더의 프롬프트를 읽는다.
    private final PromptTemplates promptTemplates;
    // [학습] "이미 알고 있는 정보" 글을 만든다 (formatKnown).
    private final InputFormatter inputFormatter;
    // [학습] 질문 검증기. PersonalizedQuestionValidator(학습 45)
    private final PersonalizedQuestionValidator validator;
    private final MeterRegistry meterRegistry;
    // [학습] 응답이 늦을 때 한 번 더 요청하는 속도 개선 기능. 기본은 꺼져 있다 (건너뛰기).
    private final QuestionHedge hedge;

    // [학습] 이전 질문과 고른 답 (프롬프트에 넣을 글자만).
    /** 이 회차에서 이미 낸 질문과 고른 답 (프롬프트의 "이전 질문과 답") */
    public record PastQuestion(String question, List<String> selectedLabels) {
    }

    // [학습] 질문 하나를 만드는 데 필요한 재료 묶음.
    // [학습] - sessionId: 회차 번호 (기록용)
    // [학습] - known    : 이 사람의 건강 정보 (= profile)
    // [학습] - topic    : ①에서 정한 주제
    // [학습] - depth    : 같은 주제의 몇 번째 질문인지
    // [학습] - history  : 지금까지 묻고 답한 것
    /**
     * @param known 프로필 기반 정보 (성별·나이·생활습관·질환·약·임신)
     */
    public record Context(Long sessionId, RecommendationInput known, Topic topic, int depth,
                          List<PastQuestion> history) {
    }

    // [학습] 바깥 입구. 시간과 성공·실패 횟수를 재고, 실제 일은 generateOnce()가 한다.
    public GeneratedQuestion generate(Context ctx) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            GeneratedQuestion q = generateOnce(ctx);
            count(q.repaired() ? "repair_success" : "success");
            return q;
        } catch (QuestionGenerationException e) {
            count("fail");
            throw e;
        } finally {
            sample.stop(meterRegistry.timer("pq.question.latency"));
        }
    }

    // [학습] ★ 본체. 프롬프트 조립 → 첫 호출 → 검증 → (필요하면) 재요청 → 질문 완성.
    private GeneratedQuestion generateOnce(Context ctx) {
        // [학습] 규칙 프롬프트. resources/prompts/pq/system.txt를 꼭 열어 볼 것.
        String system = promptTemplates.load("pq/system.txt");
        String user = userMessage(ctx);
        // [학습] 이전 질문 문장들. 같은 질문을 또 만들었는지 검사할 때 쓴다.
        List<String> previous = ctx.history().stream().map(PastQuestion::question).toList();
        // [학습] 하나 고르기인지 두 개까지인지는 LLM이 아니라 주제가 정한다.
        String answerType = ctx.topic().answerType();
        List<GeneratedQuestion.Attempt> attempts = new ArrayList<>();

        // 첫 시도만 이중 요청 대상 (pq.hedge-enabled). 먼저 온 검증 통과 응답을 쓴다
        // [학습] 첫 호출. 마지막 매개변수는 hedge 기능용이라 무시해도 된다.
        LlmResponse first = call(ctx, system, user, LlmRequest.TAG_PQ_QUESTION, attempts,
                r -> validator.validate(r.output(), answerType, previous).isEmpty());
        // [학습] 검증. 비어 있으면 통과.
        List<Violation> errors = validator.validate(first.output(), answerType, previous);
        attempts.add(attempt(LlmRequest.TAG_PQ_QUESTION, first, errors));
        if (errors.isEmpty()) {
            return accepted(first.output(), answerType, first.callLogId(), attempts);
        }
        llmCallLogService.markOutcome(first.callLogId(), LlmCallLog.VALIDATION_FAIL);
        // [학습] 틀린 이유를 붙여 다시 요청한다.
        String repairUser = user + "\n\n" + promptTemplates.render("pq/repair.txt",
                Map.of("errors", PromptTemplates.bulletList(errors.stream().map(Violation::message).toList())));
        LlmResponse repair = call(ctx, system, repairUser, LlmRequest.TAG_PQ_QUESTION_REPAIR, attempts, null);
        List<Violation> repairErrors = validator.validate(repair.output(), answerType, previous);
        attempts.add(attempt(LlmRequest.TAG_PQ_QUESTION_REPAIR, repair, repairErrors));
        // [학습] 두 번 다 틀리면 예외. PersonalizedSessionService.askNext()가 받아 회차를 FAILED로 바꾼다.
        if (!repairErrors.isEmpty()) {
            llmCallLogService.markOutcome(repair.callLogId(), LlmCallLog.PARSE_FAIL);
            log.warn("personalized question failed after repair: session={}, topic={}, errors={}", ctx.sessionId(),
                    ctx.topic().code(), repairErrors.stream().map(Violation::code).toList());
            throw new QuestionGenerationException(QuestionGenerationException.VALIDATION_FAIL_AFTER_REPAIR, attempts, null);
        }
        return accepted(repair.output(), answerType, repair.callLogId(), attempts);
    }

    // [학습] LLM 호출 한 번. 네트워크 실패 같은 예외는 "질문 생성 실패" 예외로 바꿔 던진다.
    // hedgeValid != null이면 이중 요청(QuestionHedge)으로 부른다
    private LlmResponse call(Context ctx, String system, String user, String tag,
                             List<GeneratedQuestion.Attempt> attempts, Predicate<LlmResponse> hedgeValid) {
        LlmRequest request = LlmRequest.builder()
                .model(llmProperties.getModel())
                .system(system)
                .messages(List.of(LlmMessage.user(user)))
                .maxTokens(guardProperties.getMaxTokensFor("personalized"))
                .reasoningEffort(REASONING_EFFORT)
                .outputSchema(PersonalizedQuestionSchema.schema())
                .callTag(tag)
                .pipelineVersion(PIPELINE_VERSION)
                .promptVersion(PROMPT_VERSION)
                .sessionId(ctx.sessionId())
                .userId(ctx.known().userId())
                .feature("personalized")
                .build();
        try {
            return hedgeValid == null ? llmClient.call(request) : hedge.call(request, hedgeValid);
        } catch (LlmUnavailableException e) {
            log.warn("personalized question LLM unavailable: reason={}, session={}", e.getReason(), ctx.sessionId());
            throw new QuestionGenerationException(QuestionGenerationException.LLM_UNAVAILABLE, attempts, e);
        } catch (LlmCallException e) {
            log.warn("personalized question LLM call failed: kind={}, status={}, session={}", e.getKind(),
                    e.getHttpStatus(), ctx.sessionId());
            throw new QuestionGenerationException(QuestionGenerationException.LLM_CALL_FAILED, attempts, e);
        }
    }

    // [학습] ★ ①의 결정이 LLM에게 전달되는 곳. 주제, 깊이, 답 방식, 목적, 이전 질문을 pq/user.txt의 빈칸에 채운다.
    String userMessage(Context ctx) {
        return promptTemplates.render("pq/user.txt", Map.of(
                "known", inputFormatter.formatKnown(ctx.known()),
                "topic", ctx.topic().code(),
                "topicLabel", TopicPurposes.label(ctx.topic()),
                "depth", String.valueOf(ctx.depth()),
                "maxDepth", String.valueOf(ctx.topic().maxDepth()),
                "answerType", ctx.topic().answerType(),
                "purpose", TopicPurposes.purpose(ctx.topic(), ctx.depth()),
                "history", history(ctx.history())));
    }

    // [학습] 이전 질문과 답을 "1. Q: … / A: …" 모양으로 적는다.
    static String history(List<PastQuestion> history) {
        if (history.isEmpty()) {
            return "없음 (이 회차의 첫 질문)";
        }
        return IntStream.range(0, history.size())
                .mapToObj(i -> (i + 1) + ". Q: " + history.get(i).question() + " / A: "
                        + String.join(", ", history.get(i).selectedLabels()))
                .collect(Collectors.joining("\n"));
    }

    // [학습] 검증을 통과한 JSON → 자바 객체. "(최대 2개)" 안내가 빠졌으면 재요청하지 않고 서버가 직접 붙인다.
    // 검증을 통과한 출력 → 질문. MULTI인데 "(최대 2개)" 안내가 빠졌으면 붙인다 (설계 D4)
    static GeneratedQuestion accepted(JsonNode out, String answerType, Long callLogId,
                                      List<GeneratedQuestion.Attempt> attempts) {
        String question = out.get("question").asString().strip();
        if (Topic.MULTI.equals(answerType) && !question.contains("최대 2개")) {
            question = question + " " + MULTI_SUFFIX;
        }
        List<GeneratedQuestion.Option> options = new ArrayList<>();
        for (JsonNode o : out.get("options")) {
            options.add(new GeneratedQuestion.Option(o.get("label").asString().strip(),
                    OptionKind.valueOf(o.get("kind").asString())));
        }
        return new GeneratedQuestion(question, answerType, List.copyOf(options), callLogId, List.copyOf(attempts));
    }

    // [학습] 여기부터는 측정용 기록을 만드는 도우미다.
    static GeneratedQuestion.Attempt attempt(String tag, LlmResponse r, List<Violation> violations) {
        return attempt(tag, r, r.output(), violations);
    }

    static GeneratedQuestion.Attempt attempt(String tag, LlmResponse r, JsonNode output, List<Violation> violations) {
        return new GeneratedQuestion.Attempt(tag, output, List.copyOf(violations), r.callLogId(), r.model(),
                r.latencyMs(), r.usage());
    }

    private void count(String outcome) {
        meterRegistry.counter("pq.question.generate", "outcome", outcome).increment();
    }
}
