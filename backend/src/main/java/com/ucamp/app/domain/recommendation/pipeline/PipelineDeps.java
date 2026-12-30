package com.ucamp.app.domain.recommendation.pipeline;

import com.ucamp.app.domain.recommendation.cache.CacheKeyFactory;
import com.ucamp.app.domain.recommendation.cache.ResultCacheService;
import com.ucamp.app.domain.recommendation.rule.RuleService;
import com.ucamp.app.global.metrics.StageTimer;
import com.ucamp.app.infra.llm.LlmClient;
import com.ucamp.app.infra.llm.LlmProperties;
import com.ucamp.app.infra.llm.log.LlmCallLogService;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// [학습] ========== 학습 06/49 · 1부 큰 틀 (메서드 안쪽은 건너뛰고 "무엇을 어떤 순서로 부르나"만 보기) ==========
// [학습] [역할] 파이프라인이 쓰는 도구를 한 상자에 담은 것. 로직은 없다.
// [학습] [왜 묶었나] 버전 클래스마다 생성자에 12개를 나열하지 않으려고. StructuredPipeline에서는 deps.getXxx()로 꺼내 쓴다.
// [학습] [다음] 학습 07 RecommendationInput
// 구조화 출력 파이프라인(V1~)이 함께 쓰는 협력 객체 묶음. 버전 클래스의 생성자를 짧게 유지하기 위함
@Getter
@Component
@RequiredArgsConstructor
public class PipelineDeps {
    // [학습] LLM을 실제로 부르는 창구. LlmClient(학습 16)
    private final LlmClient llmClient;
    // [학습] LLM 호출 기록(llm_call_logs)에 검증 실패 같은 결과를 남긴다.
    private final LlmCallLogService llmCallLogService;
    // [학습] LLM 설정: 모델 이름, 최대 출력 토큰 수 등.
    private final LlmProperties llmProperties;
    // [학습] 프롬프트 파일을 읽고 빈칸을 채운다. PromptTemplates(학습 13)
    private final PromptTemplates promptTemplates;
    // [학습] 사용자 정보를 글로 바꾼다. InputFormatter(학습 12)
    private final InputFormatter inputFormatter;
    // [학습] ④ 형식 검증기. RecommendationOutputValidator(학습 19)
    private final RecommendationOutputValidator validator;
    // [학습] 단계별 시간 측정 도구.
    private final StageTimer stageTimer;
    // [학습] ⑤ 용량, ⑥ 금기를 실행하는 후처리 묶음. PostProcessSteps(학습 22)
    private final PostProcessSteps postProcessSteps;
    // [학습] 규칙 엔진의 창구. 여기서는 LLM 호출 전 금지 목록(preFilter)에 쓴다. RuleService(학습 29)
    private final RuleService ruleService;
    // [학습] 아래 셋은 V6~V8의 비용 절약 기능용이다. V4에서는 쓰지 않는다.
    private final ModelRouter modelRouter;
    private final ResultCacheService resultCacheService;
    private final CacheKeyFactory cacheKeyFactory;
}
