package com.ucamp.app.domain.recommendation.service;

import com.ucamp.app.domain.recommendation.config.RecommendationProperties;
import com.ucamp.app.domain.recommendation.dto.RecommendationResponse;
import com.ucamp.app.domain.recommendation.pipeline.PipelineRegistry;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationResult;
import com.ucamp.app.domain.recommendation.pipeline.RuleOnlyPipeline;
import com.ucamp.app.global.exception.BusinessException;
import com.ucamp.app.global.exception.ErrorCode;
import com.ucamp.app.global.metrics.StageTimer;
import com.ucamp.app.infra.llm.LlmCallException;
import com.ucamp.app.infra.llm.LlmUnavailableException;
import com.ucamp.app.infra.llm.guard.ClientIpResolver;
import com.ucamp.app.infra.llm.guard.LlmGuard;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

// [학습] ========== 학습 02/49 · 1부 큰 틀 (메서드 안쪽은 건너뛰고 "무엇을 어떤 순서로 부르나"만 보기) ==========
// [학습] [역할] 추천 생성의 지휘자. 직접 계산하지 않고 "입력 조립 → 파이프라인 실행 → 저장" 순서만 책임진다.
// [학습] [읽는 법] create() → runPipeline() → execute() 순서. 가장 중요한 줄은 execute()의 pipelineRegistry.get(version).run(tagged)이다.
// [학습] [생각해 볼 질문] LLM이 죽어도 사용자는 왜 결과를 받을 수 있을까? (execute()의 catch에 답이 있다)
// [학습] [다음] 학습 03 PipelineRegistry
/**
 * 추천 생성. 입력 조립 → 파이프라인 실행(LLM, 트랜잭션 없음) → 저장. 요청 스레드가 LLM 응답을 기다린다.
 * 비회원도 자기 responseId로 호출할 수 있다. 소유권 확인은 RecommendationAccess가 담당한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendationService {
    // [학습] 설문 답 + 건강 프로필을 RecommendationInput 하나로 모은다. RecommendationInputAssembler(학습 11)
    private final RecommendationInputAssembler assembler;
    // [학습] 버전 이름("V4")으로 파이프라인 객체를 찾아 준다. PipelineRegistry(학습 03)
    private final PipelineRegistry pipelineRegistry;
    // [학습] 결과를 DB에 저장하고 응답 DTO로 바꾼다. RecommendationStore(학습 32)
    private final RecommendationStore store;
    // [학습] 설정값. 여기서는 pipelineVersion(기본 "V4")을 읽는 데 쓴다.
    private final RecommendationProperties properties;
    // [학습] 단계별 걸린 시간을 재는 도구. record(이름, 버전, 할 일)은 "할 일"을 실행하고 그 결과를 그대로 돌려준다. 흐름을 볼 때는 안쪽 람다만 보면 된다.
    private final StageTimer stageTimer;
    // [학습] LLM을 못 쓸 때 대신 실행하는 비상용 파이프라인. RuleOnlyPipeline(학습 31)
    private final RuleOnlyPipeline ruleOnlyPipeline;
    // [학습] 설문 응답의 주인이 맞는지 확인한다.
    private final RecommendationAccess recommendationAccess;
    // [학습] LLM 호출 횟수·동시 요청·하루 예산을 제한한다. 비용 폭주 방지용.
    private final LlmGuard llmGuard;
    // [학습] "비상 경로를 몇 번 탔나" 같은 횟수를 세는 측정 도구. 추천 결과에는 영향이 없다.
    private final MeterRegistry meterRegistry;

    // [학습] 호출 제한과 예산을 셀 때 쓰는 기능 이름. 회원용과 비회원용을 나눠 센다.
    public static final String FEATURE = "recommendation";
    public static final String FEATURE_GUEST = "recommendation-guest";

    // [학습] 설문 추천 만들기 (RecommendationController(학습 01)가 부른다).
    // [학습] 순서: 번호 확인 → 주인 확인 → 중복 요청 잠금 → 파이프라인 실행 → 저장 → 잠금 해제.
    public RecommendationResponse create(Long userId, Long responseId,
                                         String guestToken, HttpServletRequest httpRequest) {
        if (responseId == null) {
            throw new BusinessException(ErrorCode.RECOMMENDATION_INVALID_REQUEST);
        }
        // [학습] 남의 설문 번호를 넣어 추천을 만드는 것을 막는다. 주인이 아니면 여기서 예외로 끝난다.
        recommendationAccess.requireResponseOwned(userId, responseId, guestToken);
        String clientIp = userId == null ? ClientIpResolver.resolve(httpRequest) : null;
        // [학습] 같은 사람이 버튼을 연달아 눌러도 LLM을 한 번만 부르게 하는 잠금의 열쇠 값. 풀 때 같은 값을 낸다.
        String lockValue;
        if (userId == null) {
            lockValue = llmGuard.checkAndLockGuest(clientIp, FEATURE);
        } else {
            lockValue = llmGuard.checkAndLock(userId, FEATURE);
        }
        try {
            String feature = userId == null ? FEATURE_GUEST : FEATURE;
            // [학습] 어떤 버전의 파이프라인을 쓸지 설정에서 읽는다. 기본은 "V4".
            String version = properties.getPipelineVersion();
            return stageTimer.recordTotal(version, () -> {
                // [학습] LLM 호출은 이 안에서 일어난다. 오래 걸리므로 DB 트랜잭션을 열지 않은 상태로 실행한다.
                RecommendationResult result = runPipeline(responseId, version, feature);
                // [학습] 계산이 다 끝난 뒤에야 짧게 트랜잭션을 열어 저장한다.
                return store.save(responseId, result);
            });
        // [학습] 성공하든 예외가 나든 잠금은 반드시 푼다.
        } finally {
            if (userId != null) {
                llmGuard.releaseInflight(userId, lockValue);
            } else {
                llmGuard.releaseGuestInflight(clientIp, lockValue);
            }
        }
    }

    // [학습] 설문 추천 전용 다리: 설문 번호를 RecommendationInput으로 바꾼 뒤 execute()에 넘긴다.
    private RecommendationResult runPipeline(Long responseId, String version, String feature) {
        RecommendationInput input = stageTimer.record(StageTimer.ASSEMBLE, version, () -> assembler.assemble(responseId));
        return execute(input, version, feature);
    }

    // [학습] 입력이 이미 만들어져 있을 때 쓰는 입구. 맞춤 질문 추천(PersonalizedRecommendationService(학습 49))이 이쪽으로 들어온다.
    // [학습] 즉 설문 추천과 맞춤 질문 추천은 execute()부터 완전히 같은 길을 간다.
    /**
     * 이미 조립한 입력으로 파이프라인 실행 (V2 정밀 추천). 트랜잭션 없이 부른다.
     * LLM 장애(서킷 OPEN·재시도 소진)면 규칙 기반 폴백, 그 밖의 호출 실패는 R003
     */
    public RecommendationResult runInput(RecommendationInput input, String version) {
        return stageTimer.recordTotal(version, () -> execute(input, version, FEATURE));
    }

    // [학습] ★ 이 파일의 핵심. 세 갈래 중 하나로 끝난다.
    // [학습]   1) 예산 초과 → LLM을 부르지 않고 규칙만으로 추천
    // [학습]   2) 정상      → 설정된 버전의 파이프라인 실행
    // [학습]   3) LLM 장애  → 규칙만으로 추천. 그 밖의 호출 실패 → 에러 응답
    private RecommendationResult execute(RecommendationInput input, String version, String feature) {
        // 기능 예산 초과 → 규칙 기반 폴백 (LLM 호출 없이)
        if (llmGuard.isFeatureBudgetExceeded(feature)) {
            log.warn("recommendation budget exceeded, rule-only fallback: feature={}, responseId={}", feature, input.responseId());
            meterRegistry.counter("recommendation.fallback", "reason", "BUDGET_EXCEEDED").increment();
            return ruleOnlyPipeline.run(input);
        }
        // feature 태그를 입력에 설정 → 파이프라인 → LlmRequest.feature로 전달
        // [학습] 입력은 record라 값을 바꿀 수 없다. toBuilder()로 복사하면서 feature만 채운 새 객체를 만든다.
        RecommendationInput tagged = input.toBuilder().feature(feature).build();
        try {
            // [학습] ★ 여기서 V4Pipeline이 실행된다. run()은 부모 클래스에 있다: StructuredPipeline(학습 04)
            return pipelineRegistry.get(version).run(tagged);
        // [학습] 재시도를 다 썼거나 서킷 브레이커가 열려 LLM을 쓸 수 없는 상태. 에러 대신 규칙 기반 추천을 준다.
        } catch (LlmUnavailableException e) {
            // 서킷 OPEN·재시도 소진이면 규칙 기반 폴백 (각 파이프라인 코드는 바꾸지 않는다)
            log.warn("LLM unavailable, rule-only fallback: reason={}, responseId={}, sessionId={}", e.getReason(),
                    input.responseId(), input.sessionId());
            meterRegistry.counter("recommendation.fallback", "reason", e.getReason().name()).increment();
            return ruleOnlyPipeline.run(input);
        // [학습] 그 밖의 LLM 호출 실패. 비상 경로로 가리지 않고 에러로 알린다.
        } catch (LlmCallException e) {
            // 원문 대신 실패 종류만 남긴다
            log.warn("LLM call failed: kind={}, status={}, responseId={}, sessionId={}", e.getKind(), e.getHttpStatus(),
                    input.responseId(), input.sessionId());
            throw new BusinessException(ErrorCode.RECOMMENDATION_LLM_FAILED);
        }
    }

    // [학습] 저장된 추천을 번호로 조회한다. LLM과 무관하다.
    public RecommendationResponse get(Long recommendationId) {
        return store.get(recommendationId);
    }
}
