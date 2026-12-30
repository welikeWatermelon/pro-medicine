package com.ucamp.app.domain.recommendation.dose;

import com.ucamp.app.domain.recommendation.entity.IngredientStandard;

import java.math.BigDecimal;

// [학습] ========== 학습 25/49 · 5부 용량 계산 ⑤ (여기부터 LLM은 관여하지 않는다) ==========
// [학습] [역할] 기준표(ingredient_standards 테이블)의 한 행. "이런 사람은 이 성분을 하루 이만큼"이라는 뜻이다.
// [학습] [예시] 비타민 C의 19세 이상 행들
// [학습]   조건 없음       : 권장 100mg, 상한 2000mg
// [학습]   SMOKING_CURRENT : 권장 135mg, 상한 2000mg   ← 흡연자는 이 행
// [학습] [필드]
// [학습] - ingredientCode   : 성분 코드
// [학습] - gender           : M, F, 또는 ALL(성별 무관)
// [학습] - ageMin, ageMax   : 나이 범위. ageMax가 null이면 위로 끝이 없다
// [학습] - conditionCode    : 이 조건이 있는 사람만 해당. null이면 누구나
// [학습] - recommendedAmount: 하루 권장량
// [학습] - upperLimit       : 하루 상한. null이면 상한 검사를 하지 않는다
// [학습] - unit             : 단위
// [학습] - standardVersion  : 기준 자료의 버전. 예: KDRI-2025 (한국인 영양소 섭취기준)
// [학습] - sourceId         : 근거 자료 번호
// [학습] [엔티티와 왜 따로인가] IngredientStandard(JPA 엔티티)는 DB와 묶여 있다. 계산에는 값만 필요해서 가벼운 record로 옮겨 담는다.
// [학습] [다음] 학습 26 StandardsCache
// 기준값 한 행 (DB·JPA와 분리한 값 객체. DoseCalculator 단위 테스트에서 직접 만든다)
public record Standard(String ingredientCode, String gender, int ageMin, Integer ageMax, String conditionCode,
                       BigDecimal recommendedAmount, BigDecimal upperLimit, String unit, String standardVersion,
                       String sourceId) {

    // [학습] 성별 무관을 뜻하는 값.
    public static final String ALL = "ALL";

    // [학습] DB 엔티티 → 값 객체 변환.
    public static Standard from(IngredientStandard e) {
        return new Standard(e.getIngredientCode(), e.getGender(), e.getAgeMin(), e.getAgeMax(), e.getConditionCode(),
                e.getRecommendedAmount(), e.getUpperLimit(), e.getUnit(), e.getStandardVersion(), e.getSourceId());
    }
}
