package com.ucamp.app.domain.recommendation.pipeline;

import com.ucamp.app.domain.recommendation.dose.DoseService;
import com.ucamp.app.domain.recommendation.rule.RuleService;
import com.ucamp.app.global.metrics.StageTimer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

// [학습] ========== 학습 22/49 · 5부 용량 계산 ⑤ (여기부터 LLM은 관여하지 않는다) ==========
// [학습] [역할] LLM 답 이후의 두 단계(⑤ 용량, ⑥ 금기)를 부르는 얇은 연결 클래스. 시간 측정만 덧붙인다.
// [학습] [왜 따로 있나] 정상 경로(StructuredPipeline)와 비상 경로(RuleOnlyPipeline)가 같은 후처리를 쓰게 하려고. 비상일 때도 안전 검사는 빠지지 않는다.
// [학습] [다음] 학습 23 DoseService
// LLM 출력(또는 규칙 기반 폴백 결과)의 후처리 단계. 구조화 파이프라인과 RuleOnlyPipeline이 함께 쓴다
@Component
@RequiredArgsConstructor
public class PostProcessSteps {
    // [학습] ⑤ 용량. DoseService(학습 23)
    private final DoseService doseService;
    // [학습] ⑥ 금기. RuleService(학습 29)
    private final RuleService ruleService;
    // [학습] 시간 측정 도구.
    private final StageTimer stageTimer;

    // [학습] 성분 목록을 받아 용량이 채워진 새 목록을 돌려준다.
    /** 용량 = 기준표 권장량 − 현재 섭취량 (calc 단계) */
    public List<RecommendationItem> applyDoses(String version, RecommendationInput input, List<RecommendationItem> items) {
        return stageTimer.record(StageTimer.CALC, version, () -> doseService.applyDoses(input, items));
    }

    // [학습] 성분 목록을 받아 제외 표시와 경고가 붙은 새 목록을 돌려준다.
    /** 사후 규칙 검증: 금지 성분 제외, 경고 추가 (rule_post 단계) */
    public List<RecommendationItem> applyRules(String version, RecommendationInput input, List<RecommendationItem> items) {
        return stageTimer.record(StageTimer.RULE_POST, version, () -> ruleService.applyPost(input, items));
    }
}
