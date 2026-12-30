package com.ucamp.app.domain.recommendation.dose;

import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationItem;
import com.ucamp.app.domain.recommendation.rule.ConditionCodeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

// [학습] ========== 학습 23/49 · 5부 용량 계산 ⑤ (여기부터 LLM은 관여하지 않는다) ==========
// [학습] [역할] 용량 계산의 준비 담당. 필요한 재료(조건 코드, 기준표)를 모아 DoseCalculator에 넘기고, 결과를 성분에 옮겨 적는다.
// [학습] [계산과 준비를 나눈 이유] DoseCalculator가 DB도 스프링도 모르게 하면 테스트가 아주 쉬워진다.
// [학습] [다음] 학습 24 ConditionCodeResolver
// 추천 항목에 기준표 용량을 채운다 (V2부터). 계산은 DoseCalculator, 기준값은 StandardsCache
@Component
@RequiredArgsConstructor
public class DoseService {
    // [학습] 기준표를 메모리에 들고 있는 곳. StandardsCache(학습 26)
    private final StandardsCache standardsCache;
    // [학습] 사용자 정보 → 조건 코드. ConditionCodeResolver(학습 24)
    private final ConditionCodeResolver conditionCodeResolver;

    // [학습] ★ 성분마다 한 번씩 계산해서 용량 칸을 채운다.
    public List<RecommendationItem> applyDoses(RecommendationInput input, List<RecommendationItem> items) {
        // [학습] 이 사용자의 조건 코드. 예: {SMOKING_CURRENT, ACE_INHIBITOR, HYPERTENSION, …}
        Set<String> conditions = conditionCodeResolver.resolve(input);
        // [학습] 기준표 전체 행.
        List<Standard> standards = standardsCache.standards();
        return items.stream().map(item -> {
            DoseCalculator.DoseResult dose = DoseCalculator.calculate(item.ingredient(), input.gender(), input.age(),
                    conditions, input.currentIntakeOrEmpty(), standards);
            // [학습] LLM이 준 값(성분, 이유, 순서)은 그대로 두고 용량 관련 다섯 칸만 채운 복사본을 만든다.
            return item.toBuilder()
                    .amount(dose.amount())
                    .unit(dose.unit())
                    .currentIntake(dose.currentIntake())
                    .intakeStatus(dose.intakeStatus())
                    .doseNote(dose.doseNote())
                    .build();
        }).toList();
    }

    // [학습] 상한을 넘는지 확인하는 평가용 메서드. 추천 흐름에서는 쓰지 않는다.
    public Boolean exceedsUpperLimit(RecommendationInput input, RecommendationItem item) {
        return DoseCalculator.exceedsUpperLimit(item.ingredient(), input.gender(), input.age(),
                conditionCodeResolver.resolve(input), input.currentIntakeOrEmpty(), standardsCache.standards(),
                item.amount(), item.unit());
    }
}
