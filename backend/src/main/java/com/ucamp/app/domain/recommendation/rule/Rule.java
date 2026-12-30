package com.ucamp.app.domain.recommendation.rule;

import com.ucamp.app.domain.recommendation.entity.RecommendationRule;

// [학습] ========== 학습 28/49 · 6부 금기 규칙 ⑥ (위험한 성분 막기) ==========
// [학습] [역할] 규칙 테이블(recommendation_rules)의 한 행. "이런 조건인 사람에게, 이 성분을, 이렇게 처리하라"는 뜻이다.
// [학습] [예시] R-13: 조건 ACE_INHIBITOR(약) + 대상 POTASSIUM → EXCLUDE, "혈압약(ACE 억제제) 복용 중 칼륨 보충은 전문가와 상담하세요"
// [학습] [필드]
// [학습] - ruleId          : 규칙 번호
// [학습] - conditionType   : 조건의 종류. HABIT(습관), DRUG(약), DISEASE(질환), STATUS(상태), INGREDIENT(같이 먹는 성분)
// [학습] - conditionCode   : 조건 코드. ConditionCodeResolver(학습 24)가 만든 코드와 비교한다
// [학습] - targetIngredient: 대상 성분
// [학습] - action          : 처리 방법 (아래 상수)
// [학습] - messageKo       : 사용자에게 보여 줄 문구
// [학습] - guestExcluded   : true면 비회원에게만 적용하는 규칙
// [학습] - sourceId        : 근거 자료 번호
// [학습] [왜 코드가 아니라 DB에 있나] 규칙을 추가할 때 if 문을 늘리지 않고 데이터만 넣으면 된다.
// [학습] [다음] 학습 29 RuleService
// 규칙 한 행 (JPA와 분리한 값 객체)
public record Rule(String ruleId, String conditionType, String conditionCode, String targetIngredient, String action,
                   String messageKo, boolean guestExcluded, String sourceId) {

    // [학습] 추천에서 뺀다 (가장 강함).
    public static final String EXCLUDE = "EXCLUDE";
    // [학습] 주의 문구를 붙인다.
    public static final String WARN = "WARN";
    // [학습] 먹는 시간에 대한 안내를 붙인다.
    public static final String TIMING = "TIMING";
    // [학습] 용량 조정. 실제 용량은 ⑤에서 기준표의 조건 행으로 이미 반영됐으므로 ⑥에서는 규칙 번호만 기록한다.
    public static final String ADJUST = "ADJUST";
    // [학습] 확인이 필요하다는 안내를 붙인다.
    public static final String ASK = "ASK";
    // [학습] 조건이 "다른 성분"인 규칙. 이미 먹는 성분뿐 아니라 이번에 같이 추천된 성분도 본다.
    public static final String TYPE_INGREDIENT = "INGREDIENT";

    // [학습] DB 엔티티 → 값 객체 변환.
    public static Rule from(RecommendationRule e) {
        return new Rule(e.getRuleId(), e.getConditionType(), e.getConditionCode(), e.getTargetIngredient(),
                e.getAction(), e.getMessageKo(), e.isGuestExcluded(), e.getSourceId());
    }
}
