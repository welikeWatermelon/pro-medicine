package com.ucamp.app.domain.personalized.service;

import com.ucamp.app.domain.personalized.config.PersonalizedProperties;
import com.ucamp.app.domain.personalized.dto.PersonalizedSessionResponse;
import com.ucamp.app.domain.personalized.dto.PersonalizedSessionResponse.OptionView;
import com.ucamp.app.domain.personalized.dto.PersonalizedSessionResponse.Progress;
import com.ucamp.app.domain.personalized.dto.PersonalizedSessionResponse.QuestionView;
import com.ucamp.app.domain.personalized.dto.RecommendationModeResponse;
import com.ucamp.app.domain.personalized.entity.AiQuestionSession;
import com.ucamp.app.domain.personalized.planner.Topic;
import com.ucamp.app.domain.personalized.planner.TopicPlanner;
import com.ucamp.app.domain.personalized.question.GeneratedQuestion;
import com.ucamp.app.domain.personalized.question.PersonalizedQuestionGenerator;
import com.ucamp.app.domain.personalized.question.QuestionBatchGenerator;
import com.ucamp.app.domain.personalized.question.QuestionGenerationException;
import com.ucamp.app.domain.personalized.prefetch.PrefetchStrategy;
import com.ucamp.app.domain.personalized.prefetch.QuestionPrefetcher;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import com.ucamp.app.domain.recommendation.rule.Rule;
import com.ucamp.app.domain.recommendation.rule.RuleService;
import com.ucamp.app.domain.recommendation.service.RecommendationInputAssembler;
import com.ucamp.app.global.exception.BusinessException;
import com.ucamp.app.global.exception.ErrorCode;
import com.ucamp.app.infra.llm.LlmRequest;
import com.ucamp.app.infra.llm.guard.LlmGuard;
import com.ucamp.app.infra.llm.guard.LlmGuardException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

// [학습] ========== 학습 36/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] 질문 흐름의 지휘자. 답을 저장하고, 다음 주제를 정하고, 질문을 만들게 한다.
// [학습] [읽는 법] answer() → doAnswer() → askNext() 순서. ★ askNext()가 그림의 ① ⇄ ②다.
// [학습] [변수 두 개를 구분하기]
// [학습]   SessionState state          : 지금까지 무엇을 묻고 답했나 (진행 상황)
// [학습]   RecommendationInput profile : 이 사람은 누구인가 (건강 정보)
// [학습] [어떻게 계속 반복되나] ★ for문도 while문도 없다. 서버는 질문 하나를 응답으로 보내고 일을 끝낸다.
// [학습]   사용자가 답을 누르면 브라우저가 새 HTTP 요청을 보내고, 서버는 같은 메서드를 처음부터 다시 실행한다.
// [학습]   서버가 앞의 대화를 기억하는 것이 아니라, 요청이 올 때마다 DB에 저장된 질문·답을 다시 읽는다.
// [학습]   요청 1: start()  → askNext() → 질문 1 응답, 끝
// [학습]   요청 2: answer() → 답 1 저장 → askNext() → 질문 2 응답, 끝
// [학습]   요청 N: answer() → 답 저장   → askNext() → 물을 주제 없음 → READY 응답, 끝
// [학습] [건너뛰어도 되는 것] prefetch로 시작하는 코드. 질문을 미리 만들어 기다리는 시간을 줄이는 기능이다.
// [학습] [다음] 학습 37 SessionState
/**
 * V2 맞춤 질문 회차 (설계 4-2 ~ 4-4). 순서: 답 저장(트랜잭션) → 다음 주제 결정(서버) → 질문 생성(LLM, 트랜잭션 없음) → 질문 저장.
 * 주제·깊이·종료는 TopicPlanner가 정하고 LLM은 질문 문장과 선택지만 만든다.
 * 맞춤 답변은 프로필(health_profiles 등)에 저장하지 않는다 (D9).
 * 질문 미리 만들기(pq.prefetch-strategy)가 켜져 있으면 미리 만든 질문을 먼저 쓰고, 없거나 쓸 수 없으면 단건 생성한다.
 */
@Service
@RequiredArgsConstructor
public class PersonalizedSessionService {
    // [학습] 규칙의 조건 종류 중 "약"을 뜻하는 값.
    public static final String DRUG_CONDITION = "DRUG";

    // [학습] 이 회원이 맞춤 질문을 할 만큼 건강 정보가 있는지 판단한다.
    private final RecommendationModeService modeService;
    // [학습] profile을 만든다. RecommendationInputAssembler(학습 11)의 assembleForMember()
    private final RecommendationInputAssembler assembler;
    // [학습] "규칙이 있는 약 계열"을 알아내려고 쓴다. 그런 약을 먼저 묻는다.
    private final RuleService ruleService;
    // [학습] 회차와 질문·답을 DB에 저장한다. PersonalizedSessionStore(학습 47)
    private final PersonalizedSessionStore store;
    // [학습] ② LLM으로 질문을 만든다. PersonalizedQuestionGenerator(학습 42)
    private final PersonalizedQuestionGenerator generator;
    // [학습] 질문 미리 만들기 (지금은 건너뛰기).
    private final QuestionPrefetcher prefetcher;
    // [학습] 맞춤 질문 설정값.
    private final PersonalizedProperties properties;
    // [학습] 호출 제한과 예산.
    private final LlmGuard llmGuard;
    // [학습] 횟수 측정 도구.
    private final MeterRegistry meterRegistry;
    // [학습] ① 다음 주제를 정한다. 외부 의존이 없는 계산 클래스라 직접 new로 만든다. TopicPlanner(학습 41)
    private final TopicPlanner planner = new TopicPlanner();

    // [학습] 회차 시작. 실제 일은 doStart()가 하고, 여기서는 중복 요청 잠금만 건다.
    /** 회차 시작. 진행 중인 회차는 ABANDONED. 19~50세 여성이면 임신 고정 질문, 아니면 첫 LLM 질문(불편한 점) */
    public PersonalizedSessionResponse start(Long userId) {
        String lockValue = llmGuard.checkAndLock(userId, "personalized");
        try {
            return doStart(userId);
        } finally {
            llmGuard.releaseInflight(userId, lockValue);
        }
    }

    // [학습] 예산 확인 → 자격 확인 → profile 조립 → 회차 생성 → 첫 질문.
    private PersonalizedSessionResponse doStart(Long userId) {
        // V5: personalized 예산 초과 → 503
        if (llmGuard.isFeatureBudgetExceeded("personalized")) {
            throw new LlmGuardException(ErrorCode.LG_UNAVAILABLE);
        }
        RecommendationModeResponse mode = modeService.mode(userId);
        // [학습] 건강 정보가 모자라면 맞춤 질문을 할 수 없다. 무엇이 빠졌는지(missing)를 담아 알린다.
        if (!mode.isV2()) {
            throw new ProfileIncompleteException(mode.missing());
        }
        // [학습] ★ profile이 만들어지는 곳. 아직 임신 여부를 묻지 않았으므로 null을 넣는다.
        RecommendationInput profile = assembler.assembleForMember(userId, null);
        // [학습] 회차를 DB에 만든다. 대상이면 임신 고정 질문도 함께 넣는다.
        PersonalizedSessionStore.Started started = store.start(userId, PregnancyQuestion.applies(profile));
        for (Long abandoned : started.abandonedIds()) {
            prefetcher.finish(abandoned);
            countSession(AiQuestionSession.ABANDONED, false);
        }
        // [학습] ★ state가 만들어지는 곳. 방금 만든 회차의 현재 모습이다.
        SessionState state = started.state();
        prefetchAtStart(state, profile);
        // [학습] 임신 고정 질문이 이미 들어 있으면 그것부터 보여 준다.
        if (state.pendingTurn() != null) {
            return response(state);
        }
        return askNext(state, profile);
    }

    // [학습] 답 제출. 잠금만 걸고 doAnswer()에 맡긴다. 사용자가 답할 때마다 새로 실행된다.
    public PersonalizedSessionResponse answer(Long userId, Long sessionId, Long turnId, List<Integer> selected) {
        if (turnId == null) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_ANSWER);
        }
        String lockValue = llmGuard.checkAndLock(userId, "personalized");
        try {
            return doAnswer(userId, sessionId, turnId, selected);
        } finally {
            llmGuard.releaseInflight(userId, lockValue);
        }
    }

    // [학습] 답 저장 → 최신 profile 다시 조립 → 다음 질문.
    private PersonalizedSessionResponse doAnswer(Long userId, Long sessionId, Long turnId, List<Integer> selected) {
        // V5: personalized 예산 초과 → 503
        if (llmGuard.isFeatureBudgetExceeded("personalized")) {
            throw new LlmGuardException(ErrorCode.LG_UNAVAILABLE);
        }
        // [학습] 답을 저장하고, 그 답이 반영된 "새" state를 받는다. 예전 state를 고치는 것이 아니다.
        SessionState state = store.answer(userId, sessionId, turnId, selected);
        // [학습] 방금 답한 질문을 찾는다.
        SessionState.TurnState answered = state.turns().stream().filter(t -> t.turnId().equals(turnId))
                .findFirst().orElseThrow();
        if (!answered.fixed()) {
            answered.selectedOptions().forEach(o ->
                    meterRegistry.counter("pq.answer.kind", "kind", o.kind().name()).increment());
        }
        // [학습] 이번에는 회차에 저장된 임신 답을 함께 넣어 profile을 만든다.
        RecommendationInput profile = assembler.assembleForMember(userId, state.pregnancy());
        if (!answered.fixed() && Topic.CONCERN_OPEN.code().equals(answered.topic())) {
            prefetchConcerns(state, profile);
        }
        return askNext(state, profile);
    }

    // [학습] 중간에 그만하고 결과 보기. 상태가 READY가 된다.
    public PersonalizedSessionResponse stop(Long userId, Long sessionId) {
        SessionState state = store.stop(userId, sessionId);
        prefetcher.finish(sessionId);
        return response(state);
    }

    // [학습] 추천 없이 닫기. 상태가 ABANDONED가 된다.
    /** ✕ 닫기: 추천 없이 ABANDONED (사용자 중단) */
    public PersonalizedSessionResponse close(Long userId, Long sessionId) {
        SessionState before = store.get(userId, sessionId);
        SessionState state = store.close(userId, sessionId);
        prefetcher.finish(sessionId);
        if (!before.is(AiQuestionSession.ABANDONED)) {
            countSession(AiQuestionSession.ABANDONED, true);
        }
        return response(state);
    }

    // [학습] 다른 서비스가 회차 상태를 읽을 때 쓴다.
    /** 회차 상태 그대로 (정밀 추천 등 다른 서비스용) */
    public SessionState state(Long userId, Long sessionId) {
        return store.get(userId, sessionId);
    }

    // [학습] ★★ 이 파일의 핵심. 그림의 ① → ②가 "한 번" 돈다. 여러 번 도는 반복문이 아니다.
    // [학습]   ① planner.next()로 서버가 다음 주제를 정한다. 주제가 없으면 READY로 바꾸고 끝
    // [학습]   ② generator.generate()로 LLM이 그 주제의 질문을 만든다
    // [학습]   저장: store.addTurn()으로 질문을 저장하고 화면에 보낸다
    // [학습] 여기서 return하면 이번 요청은 끝이다. 사용자가 답하면 새 요청이 와서 doAnswer()가 이 메서드를 다시 부른다.
    // [학습] 이어지는 이유는 매번 DB에서 다시 만든 state 안에 지금까지의 질문과 답이 모두 들어 있기 때문이다.
    // 다음 주제를 정하고 질문을 만든다. 남은 주제가 없으면 READY
    private PersonalizedSessionResponse askNext(SessionState state, RecommendationInput profile) {
        // [학습] ★ 이 사람의 정보(profile) + 지금까지의 답(state) → 다음 주제와 깊이. LLM을 부르지 않는다.
        Optional<TopicPlanner.Next> next = planner.next(plannerProfile(profile), state.plannerHistory());
        // [학습] 더 물을 것이 없다. READY로 바꾼다. for문의 "종료 조건"에 해당하는 자리다.
        if (next.isEmpty()) {
            SessionState ready = store.markReady(state.sessionId());
            prefetcher.finish(state.sessionId());
            return response(ready);
        }
        GeneratedQuestion q;
        try {
            // [학습] 미리 만들어 둔 질문이 있으면 쓰고, 없으면 지금 LLM으로 만든다. 처음 읽을 때는 generator.generate(...)만 보면 된다.
            q = prefetcher.take(state.sessionId(), next.get().topic(), next.get().depth(), askedQuestions(state))
                    .orElseGet(() -> generator.generate(new PersonalizedQuestionGenerator.Context(state.sessionId(),
                            profile, next.get().topic(), next.get().depth(), pastQuestions(state))));
        // [학습] 질문을 만들지 못했다. 회차를 FAILED로 바꾸고 에러를 알린다.
        } catch (QuestionGenerationException e) {
            store.markFailed(state.sessionId(), ErrorCode.PERSONALIZED_QUESTION_FAILED.getCode());
            prefetcher.finish(state.sessionId());
            countSession(AiQuestionSession.FAILED, false);
            throw new BusinessException(ErrorCode.PERSONALIZED_QUESTION_FAILED);
        }
        // 생성 중에 그만하기가 오면 만든 질문은 버리고 지금 상태를 돌려준다
        // [학습] 질문을 만드는 사이에 사용자가 그만뒀을 수도 있다. 그러면 addTurn이 빈 값을 주고, 현재 상태를 다시 읽어 돌려준다.
        return response(store.addTurn(state.sessionId(), next.get().topic(), next.get().depth(), q)
                .orElseGet(() -> store.get(state.userId(), state.sessionId())));
    }

    // [학습] RecommendationInput(필드 20여 개)에서 주제 정하기에 필요한 값만 뽑아 작은 Profile로 바꾼다.
    public TopicPlanner.Profile plannerProfile(RecommendationInput in) {
        // [학습] 규칙이 있는 약 계열 목록. 이런 약을 먹으면 먼저 물어본다.
        Set<String> ruledClasses = ruleService.engine().rules().stream()
                .filter(r -> DRUG_CONDITION.equals(r.conditionType()))
                .map(Rule::conditionCode)
                .collect(Collectors.toSet());
        return new TopicPlanner.Profile(
                in.medicationsOrEmpty().stream().map(m -> new TopicPlanner.Medication(m.drugClass(), m.name())).toList(),
                ruledClasses, in.conditionsOrEmpty(), in.smoking(), in.drinking(), in.caffeine(), in.dietType(),
                in.sunExposure());
    }

    // ---------- 질문 미리 만들기 (pq.prefetch-strategy) ----------

    // [학습] (건너뛰기) 시작할 때 질문을 미리 만들어 두는 속도 개선 기능.
    /**
     * 회차 시작 때 묶음 생성. 묶음 주제 = 계획 순서의 프로필 주제(약 → 질환 → 생활습관) 1단계, 최대 pq.prefetch-topics개.
     * ① BACKGROUND: 첫 질문은 지금처럼 만들고, 묶음은 백그라운드
     * ②③ UPFRONT: 불편한 점까지 한 번에. 첫 질문이 임신 고정 질문이면 기다릴 필요가 없어 백그라운드, 아니면 지금 바로
     */
    private void prefetchAtStart(SessionState state, RecommendationInput profile) {
        PrefetchStrategy strategy = prefetcher.strategy();
        if (strategy == PrefetchStrategy.NONE) {
            return;
        }
        List<QuestionBatchGenerator.Item> items = new ArrayList<>();
        if (strategy.upfront()) {
            items.add(new QuestionBatchGenerator.Item(Topic.CONCERN_OPEN, false));
        }
        planner.plan(plannerProfile(profile), List.of()).stream()
                .filter(t -> t.type() != Topic.Type.CONCERN_OPEN && t.type() != Topic.Type.CONCERN)
                .limit(properties.getPrefetchTopics())
                .forEach(t -> items.add(new QuestionBatchGenerator.Item(t, strategy.followup() && t.maxDepth() > 1)));
        boolean async = !strategy.upfront() || state.pendingTurn() != null;
        prefetcher.submit(new QuestionBatchGenerator.Request(state.sessionId(), profile, items, List.of(),
                LlmRequest.TAG_PQ_QUESTION_BATCH), async);
    }

    // [학습] (건너뛰기) 불편한 점에 답한 뒤 이어질 질문을 미리 만드는 기능.
    /** ③ 불편한 점에 답하면 파생 주제(최대 2개)의 1단계 + CONCERN일 때의 2단계를 백그라운드로 한 번에 */
    private void prefetchConcerns(SessionState state, RecommendationInput profile) {
        if (!prefetcher.strategy().followup()) {
            return;
        }
        List<QuestionBatchGenerator.Item> items = planner.plan(plannerProfile(profile), state.plannerHistory()).stream()
                .filter(t -> t.type() == Topic.Type.CONCERN)
                .map(t -> new QuestionBatchGenerator.Item(t, t.maxDepth() > 1))
                .toList();
        if (!items.isEmpty()) {
            prefetcher.submit(new QuestionBatchGenerator.Request(state.sessionId(), profile, items, pastQuestions(state),
                    LlmRequest.TAG_PQ_QUESTION_FOLLOWUP_BATCH), true);
        }
    }

    // [학습] 이미 낸 질문 문장들. 같은 질문이 반복되는지 볼 때 쓴다.
    // 이 회차에서 이미 낸 LLM 질문 문장 (미리 만든 질문의 반복 검사용)
    private static List<String> askedQuestions(SessionState state) {
        return state.turns().stream().filter(t -> !t.fixed()).map(SessionState.TurnState::question).toList();
    }

    // [학습] 이미 묻고 답한 내용. 프롬프트의 "이전 질문과 답"에 들어간다.
    private static List<PersonalizedQuestionGenerator.PastQuestion> pastQuestions(SessionState state) {
        return state.answeredLlmTurns().stream()
                .map(t -> new PersonalizedQuestionGenerator.PastQuestion(t.question(),
                        t.selectedOptions().stream().map(TurnOption::label).toList()))
                .toList();
    }

    // [학습] SessionState → 화면 응답. 진행 중일 때만 답할 질문을 담는다.
    public static PersonalizedSessionResponse response(SessionState state) {
        SessionState.TurnState pending = state.is(AiQuestionSession.IN_PROGRESS) ? state.pendingTurn() : null;
        return new PersonalizedSessionResponse(state.sessionId(), state.status(), pending == null ? null : view(pending),
                new Progress(state.questionCount(), TopicPlanner.BASE_QUESTIONS, TopicPlanner.MAX_QUESTIONS),
                state.is(AiQuestionSession.IN_PROGRESS) && PersonalizedSessionStore.canStop(state));
    }

    // [학습] 질문 하나 → 화면용. 선택지의 kind(상태 태그)는 보내지 않는다. 서버가 판단에 쓰는 값이라서다.
    private static QuestionView view(SessionState.TurnState t) {
        List<OptionView> options = IntStream.range(0, t.options().size())
                .mapToObj(i -> new OptionView(i, t.options().get(i).label(), t.options().get(i).kind().isExclusive()))
                .toList();
        return new QuestionView(t.turnId(), t.turnNo(), t.fixed(), t.topic(), t.question(), t.answerType(),
                Topic.MULTI.equals(t.answerType()) ? TopicPlanner.MAX_CONCERN_TOPICS : 1, options);
    }

    // [학습] 회차가 어떻게 끝났는지 세는 측정.
    void countSession(String status, boolean stopped) {
        meterRegistry.counter("pq.session", "status", status, "stopped", String.valueOf(stopped)).increment();
    }
}
