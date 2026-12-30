package com.ucamp.app.domain.personalized.service;

import com.ucamp.app.domain.personalized.entity.AiQuestionSession;
import com.ucamp.app.domain.personalized.planner.Topic;
import com.ucamp.app.domain.personalized.planner.TopicPlanner;
import com.ucamp.app.domain.personalized.question.TopicPurposes;
import com.ucamp.app.domain.recommendation.config.RecommendationProperties;
import com.ucamp.app.domain.recommendation.dto.RecommendationResponse;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationResult;
import com.ucamp.app.domain.recommendation.pipeline.RuleOnlyPipeline;
import com.ucamp.app.domain.recommendation.service.RecommendationInputAssembler;
import com.ucamp.app.domain.recommendation.service.RecommendationService;
import com.ucamp.app.domain.recommendation.service.RecommendationStore;
import com.ucamp.app.global.exception.BusinessException;
import com.ucamp.app.global.exception.ErrorCode;
import com.ucamp.app.infra.llm.guard.LlmGuard;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

// [학습] ========== 학습 49/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] ★ 질문 흐름(①②)과 추천 본체(③~⑥)를 잇는 다리. 마지막 퍼즐 조각이다.
// [학습] [흐름] 회차가 READY인지 확인 → profile에 질문·답을 붙여 입력 완성 → RecommendationService.runInput() → 저장
// [학습] [여기까지 읽었다면] 전체 한 바퀴를 다 본 것이다. 처음 파일로 돌아가 주석 없이 흐름을 설명해 보자.
// [학습] [다음] 끝. 수고했다!
/**
 * V2 정밀 추천 (설계 7장). 프로필 + 회차 임신 답 + 맞춤 답변으로 입력을 만들고 기존 추천 파이프라인을 그대로 쓴다.
 * 조건 코드·사전 금지 목록·사후 규칙·서버 용량 계산은 프로필(과 임신 답) 기준으로 그대로 적용되고,
 * 맞춤 답변은 LLM의 성분 선택과 이유에만 영향을 준다. 결과는 V1과 같은 형식으로 ai_recommendations에 저장한다.
 * 항상 동기 처리한다 (큐 워커는 설문 응답 기준 입력만 다룬다).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PersonalizedRecommendationService {
    // [학습] 금기 규칙이 켜져 있는 버전들. 설정이 다른 버전이면 V4로 바꿔서 규칙이 빠진 채 추천하는 일을 막는다.
    /** 규칙(사전 금지·사후 검증)이 적용되는 버전. 설정이 이보다 낮으면(V0~V3) V4를 쓴다 */
    public static final Set<String> RULE_VERSIONS = Set.of("V4", "V6", "V7", "V8", RuleOnlyPipeline.VERSION);
    public static final String DEFAULT_VERSION = "V4";

    // [학습] 회차 읽기와 결과 저장.
    private final PersonalizedSessionStore sessionStore;
    // [학습] plannerProfile()과 측정 기능을 빌려 쓴다.
    private final PersonalizedSessionService sessionService;
    // [학습] profile 조립.
    private final RecommendationInputAssembler assembler;
    // [학습] 추천 본체 실행. RecommendationService(학습 02)
    private final RecommendationService recommendationService;
    // [학습] 이미 만든 추천 조회.
    private final RecommendationStore recommendationStore;
    private final RecommendationProperties properties;
    private final LlmGuard llmGuard;
    private final MeterRegistry meterRegistry;

    // [학습] 추천 만들기 입구.
    public RecommendationResponse recommend(Long userId, Long sessionId) {
        SessionState state = sessionStore.get(userId, sessionId);
        // [학습] 이미 추천이 끝난 회차면 LLM을 다시 부르지 않고 저장된 결과를 준다.
        if (state.is(AiQuestionSession.DONE) && state.recommendationId() != null) {
            return recommendationStore.get(state.recommendationId());
        }
        // [학습] 질문이 끝나지 않았으면 추천할 수 없다.
        if (!state.is(AiQuestionSession.READY)) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_STATE);
        }
        String lockValue = llmGuard.checkAndLock(userId, RecommendationService.FEATURE);
        try {
            return doRecommend(userId, sessionId, state);
        } finally {
            llmGuard.releaseInflight(userId, lockValue);
        }
    }

    // [학습] 입력 만들기 → 파이프라인 실행 → 저장. 아래 if 안은 모두 측정용이다.
    private RecommendationResponse doRecommend(Long userId, Long sessionId, SessionState state) {
        RecommendationInput input = input(userId, state);
        // [학습] ★ 여기서 ③~⑥이 실행된다. 설문 추천과 완전히 같은 코드다.
        RecommendationResult result = recommendationService.runInput(input, pipelineVersion());
        PersonalizedSessionStore.Completed completed = sessionStore.complete(userId, sessionId, result);
        if (!completed.alreadyDone()) {
            sessionService.countSession(AiQuestionSession.DONE, completed.stoppedByUser());
            DistributionSummary.builder("pq.session.questions").register(meterRegistry)
                    .record(completed.questionCount());
            RecommendationDiff diff = completed.diff();
            if (diff != null) {
                meterRegistry.counter("pq.recommendation.diff", "type", "added").increment(diff.added().size());
                meterRegistry.counter("pq.recommendation.diff", "type", "removed").increment(diff.removed().size());
                meterRegistry.counter("pq.recommendation.diff", "type", "rank").increment(diff.rankChanged().size());
            }
        }
        return completed.response();
    }

    // [학습] ★ profile(건강 정보) + state(질문·답) → 완성된 추천 입력.
    /** 정밀 추천 입력: 프로필 + 임신 답 + 맞춤 답변 (평가 러너도 같은 입력을 쓴다) */
    public RecommendationInput input(Long userId, SessionState state) {
        RecommendationInput profile = assembler.assembleForMember(userId, state.pregnancy());
        // [학습] 주제 코드 → 주제 객체. 한글 이름을 찾으려고 만든다.
        Map<String, Topic> topics = new TopicPlanner()
                .plan(sessionService.plannerProfile(profile), state.plannerHistory()).stream()
                .collect(Collectors.toMap(Topic::code, Function.identity(), (a, b) -> a));
        // [학습] 답한 질문들을 프롬프트용 모양으로 바꾼다.
        List<RecommendationInput.PersonalizedAnswer> answers = state.answeredLlmTurns().stream()
                .map(t -> new RecommendationInput.PersonalizedAnswer(t.topic(),
                        topics.containsKey(t.topic()) ? TopicPurposes.label(topics.get(t.topic())) : t.topic(),
                        t.question(), t.selectedOptions().stream().map(TurnOption::label).toList()))
                .toList();
        // [학습] 두 정보가 합쳐지는 한 줄. sessionId가 채워지므로 이후 isPersonalized()가 true가 된다.
        return profile.toBuilder().personalizedAnswers(answers).sessionId(state.sessionId()).build();
    }

    // [학습] 쓸 버전 정하기. 설정된 버전에 금기 규칙이 있으면 그대로, 없으면 V4
    public String pipelineVersion() {
        String configured = properties.getPipelineVersion();
        return RULE_VERSIONS.contains(configured) ? configured : DEFAULT_VERSION;
    }
}
