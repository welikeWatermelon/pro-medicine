package com.ucamp.app.domain.recommendation.rule;

import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;

// [학습] ========== 학습 24/49 · 5부 용량 계산 ⑤ (여기부터 LLM은 관여하지 않는다) ==========
// [학습] [역할] 사용자 정보를 "조건 코드" 집합으로 번역한다. ⑤ 기준표 고르기와 ⑥ 금기 규칙이 모두 이 코드로 판단한다.
// [학습] [예시] 40세 남성, 하루 1갑, 술·커피 많음, 거의 실내, 고혈압, 에날라프릴 복용, 비타민 C 섭취 중
// [학습]   → {SMOKING_CURRENT, DRINKING_HIGH, CAFFEINE_HIGH, SUN_LOW, HYPERTENSION, ACE_INHIBITOR, VITAMIN_C}
// [학습] [왜 중요한가] 번역 규칙이 한 곳에만 있어서, 용량은 흡연자로 보고 금기는 비흡연자로 보는 어긋남이 생기지 않는다.
// [학습] [다음] 학습 25 Standard
/**
 * 정규화 입력 → 조건 코드. 기준표 조건 행 선택과 규칙 매칭이 같은 코드를 쓴다.
 * 매핑은 이 클래스 한 곳에서만 관리한다.
 *
 * | 입력 | 조건 코드 |
 * | smoking ≠ NONE | SMOKING_CURRENT |
 * | drinking = HIGH | DRINKING_HIGH |
 * | caffeine = HIGH | CAFFEINE_HIGH |
 * | diet_type = VEGAN | DIET_VEGAN |
 * | sun_exposure = LOW | SUN_LOW |
 * | Q-PREGNANCY = POSSIBLE | PREGNANCY_POSSIBLE |
 * | Q-PREGNANCY = PREGNANT, LACTATING | PREGNANT_OR_LACTATING |
 * | 복용 약의 drug_class | 그 값 그대로 (ACE_INHIBITOR 등) |
 * | 진단받은 질환 (회원 프로필) | 질환 코드 그대로 (KIDNEY, HYPERTENSION, DIABETES, THYROID. DISEASE 규칙용) |
 * | 성별 M, 19세 이상, 현재 섭취 성분에 IRON | ADULT_MALE_TAKING_IRON |
 * | 현재 섭취 성분 | 성분 코드 그대로 (INGREDIENT 규칙용. 추천 성분은 RuleEngine이 더한다) |
 * | 비회원 | GUEST |
 */
@Component
public class ConditionCodeResolver {
    // [학습] 여기부터가 조건 코드 이름들. 기준표와 규칙 테이블의 condition_code 값과 글자가 똑같아야 걸린다.
    public static final String SMOKING_CURRENT = "SMOKING_CURRENT";
    public static final String DRINKING_HIGH = "DRINKING_HIGH";
    public static final String CAFFEINE_HIGH = "CAFFEINE_HIGH";
    public static final String DIET_VEGAN = "DIET_VEGAN";
    public static final String SUN_LOW = "SUN_LOW";
    public static final String PREGNANCY_POSSIBLE = "PREGNANCY_POSSIBLE";
    public static final String PREGNANT_OR_LACTATING = "PREGNANT_OR_LACTATING";
    public static final String ADULT_MALE_TAKING_IRON = "ADULT_MALE_TAKING_IRON";
    public static final String GUEST = "GUEST";
    // [학습] 규칙에 쓰는 질환 코드. 이 네 개가 아닌 질환은 조건 코드가 되지 않는다.
    // 규칙(condition_type = DISEASE)에 쓰는 진단 질환 코드. user_conditions.condition_name 값과 같다
    public static final Set<String> DISEASES = Set.of("KIDNEY", "HYPERTENSION", "DIABETES", "THYROID");
    // [학습] 성인 기준 나이.
    private static final int ADULT_AGE = 19;

    // [학습] ★ 번역 본체. 조건에 맞으면 코드를 하나씩 추가한다. 위에서 아래로 읽기만 하면 된다.
    // [학습] 맞춤 질문 답(personalizedAnswers)은 여기서 읽지 않는다는 점에 주목. 안전 판단은 정해진 항목으로만 한다.
    public Set<String> resolve(RecommendationInput input) {
        Set<String> codes = new LinkedHashSet<>();
        // [학습] 흡연 "양"은 구분하지 않고 피우는지 여부만 본다.
        if (input.smoking() != null && !"NONE".equals(input.smoking())) {
            codes.add(SMOKING_CURRENT);
        }
        if ("HIGH".equals(input.drinking())) {
            codes.add(DRINKING_HIGH);
        }
        if ("HIGH".equals(input.caffeine())) {
            codes.add(CAFFEINE_HIGH);
        }
        if ("VEGAN".equals(input.dietType())) {
            codes.add(DIET_VEGAN);
        }
        if ("LOW".equals(input.sunExposure())) {
            codes.add(SUN_LOW);
        }
        if ("POSSIBLE".equals(input.pregnancy())) {
            codes.add(PREGNANCY_POSSIBLE);
        }
        if ("PREGNANT".equals(input.pregnancy()) || "LACTATING".equals(input.pregnancy())) {
            codes.add(PREGNANT_OR_LACTATING);
        }
        // [학습] 질환은 아는 코드일 때만 그대로 추가한다.
        for (String condition : input.conditionsOrEmpty()) {
            if (DISEASES.contains(condition)) {
                codes.add(condition);
            }
        }
        // [학습] ★ 약은 이름이 아니라 계열을 추가한다. 에날라프릴이든 다른 ACE 억제제든 같은 규칙에 걸린다.
        for (RecommendationInput.Medication m : input.medicationsOrEmpty()) {
            if (m.drugClass() != null) {
                codes.add(m.drugClass());
            }
        }
        // [학습] 성인 남성이 이미 철분을 먹고 있는 경우를 위한 코드.
        boolean takingIron = input.currentIntakeOrEmpty().stream().anyMatch(i -> "IRON".equals(i.ingredient()));
        Integer age = input.age();
        if ("M".equals(input.gender()) && age != null && age >= ADULT_AGE && takingIron) {
            codes.add(ADULT_MALE_TAKING_IRON);
        }
        // [학습] 이미 먹는 성분도 조건이 된다. 성분끼리의 규칙(INGREDIENT)에 쓴다.
        for (RecommendationInput.Intake i : input.currentIntakeOrEmpty()) {
            codes.add(i.ingredient());
        }
        // [학습] 비회원이면 GUEST 추가. 질환·약을 모르는 사람이라 더 조심하는 규칙이 걸린다.
        if (input.isGuest()) {
            codes.add(GUEST);
        }
        return codes;
    }
}
