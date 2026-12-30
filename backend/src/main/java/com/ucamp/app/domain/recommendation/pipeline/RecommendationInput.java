package com.ucamp.app.domain.recommendation.pipeline;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.Year;
import java.util.List;

// [학습] ========== 학습 07/49 · 2부 데이터 모양 (단계 사이를 오가는 객체) ==========
// [학습] [역할] 추천에 필요한 사용자 정보를 전부 담은 입력 상자. 설문, 맞춤 질문, 대화 모두 이 모양으로 바뀐 뒤 같은 파이프라인으로 들어간다.
// [학습] [record란] 값을 담기만 하는 클래스. 한번 만들면 필드를 바꿀 수 없고, smoking()처럼 필드 이름으로 값을 꺼낸다.
// [학습] [toBuilder = true] 일부만 바꾼 복사본을 만들 수 있다. 예: input.toBuilder().feature("...").build()
// [학습] [헷갈리기 쉬움] 질문 흐름 코드에서는 이 객체의 변수 이름이 profile이다. 건강 정보 부분만 필요해서 그렇게 부를 뿐 같은 타입이다.
// [학습] [다음] 학습 08 RecommendationItem
/**
 * 추천 파이프라인의 정규화 입력. 설문 응답 + (회원이면) 프로필을 합친 값이다.
 * 값은 설문 value_code 그대로 (smoking = NONE, HALF_PACK …). 평가 러너도 이 객체를 직접 만들어 넣는다.
 * responseId, evalRunId, sessionId, chatSessionId는 기록용 메타데이터라 추천 내용(캐시 키 등)에 쓰지 않는다.
 * V2 정밀 추천은 설문 없이 프로필 + 회차 임신 답 + personalizedAnswers로 만든다 (responseId = null, sessionId = 회차).
 * V4 대화창 트랙 2는 프로필 + 대화 속 약·질환 + 대화 원문(personalizedAnswers)으로 만든다 (chatSessionId = 대화 세션).
 */
@Builder(toBuilder = true)
public record RecommendationInput(
        // [학습] 회원이면 "MEMBER", 비회원이면 "GUEST". 비회원에게만 적용되는 안전 규칙이 있다.
        String respondentType,
        // [학습] "M" 또는 "F". 기준표에서 맞는 권장량을 고를 때 쓴다. 모르면 null
        String gender,
        // [학습] 출생 연도. 나이는 저장하지 않고 age()로 그때그때 계산한다.
        Integer birthYear,
        // [학습] 흡연: NONE, HALF_PACK, ONE_PACK, TWO_PACK_PLUS. NONE이 아니면 흡연자로 본다.
        String smoking,
        // [학습] 음주. HIGH일 때 조건 코드가 생긴다.
        String drinking,
        // [학습] 커피·차. HIGH일 때 조건 코드가 생긴다.
        String caffeine,
        // [학습] 식단: OMNI(일반식), VEGETARIAN(채식), VEGAN(비건)
        String dietType,
        // [학습] 햇빛 노출: LOW(거의 실내), NORMAL(보통)
        String sunExposure,
        // [학습] 키. 아래 몸무게와 함께 담아 두지만, 프롬프트 글(InputFormatter)과 용량 계산(DoseCalculator)에는 쓰이지 않는다.
        BigDecimal height,
        BigDecimal weight,
        // [학습] 임신·수유: NOT_APPLICABLE, POSSIBLE(가능성), PREGNANT(임신), LACTATING(수유). 모르면 null
        String pregnancy,
        // [학습] 진단받은 질환 코드 목록. 예: ["HYPERTENSION"]
        List<String> conditions,
        // [학습] 복용 중인 약 목록. 금기 규칙에서 매우 중요하다.
        List<Medication> medications,
        // [학습] 최근 수면 상태 (GOOD, NORMAL, POOR)
        String sleep,
        // [학습] 최근 피로감
        String fatigue,
        // [학습] 원하는 효과 목록. 예: ["FATIGUE", "IMMUNITY"]
        List<String> goals,
        // [학습] 이미 먹고 있는 영양제 성분과 양. 용량 계산에서 권장량에서 빼는 값이다.
        List<Intake> currentIntake,
        // [학습] 어떤 설문 응답에서 왔나 (기록용). 맞춤 질문에서 왔으면 null
        Long responseId,
        // [학습] 품질 평가를 돌릴 때만 쓰는 기록용 번호.
        String evalRunId,
        // [학습] 맞춤 질문과 답. LLM이 성분을 고를 때 참고한다.
        // [학습] ★ 금기 규칙과 용량 계산은 이 값을 보지 않는다. 안전 판단은 정해진 항목으로만 한다.
        List<PersonalizedAnswer> personalizedAnswers,
        // [학습] 맞춤 질문 회차 번호 (기록용). 값이 있으면 맞춤 질문 추천이라는 뜻이다.
        Long sessionId,
        // [학습] 증상 대화 번호 (기록용). 값이 있으면 대화 추천이라는 뜻이다.
        Long chatSessionId,
        // [학습] 회원 번호. 비회원이면 null
        Long userId,
        /** LLM 호출의 feature 태그 (recommendation / recommendation-guest). null이면 "recommendation" */
        String feature
) {
    public static final String MEMBER = "MEMBER";
    public static final String GUEST = "GUEST";

    // [학습] 맞춤 질문 하나와 그 답.
    // [학습] - topic         : 주제 코드. 예: "MED:ACE_INHIBITOR"
    // [학습] - topicLabel    : 프롬프트에 보여 줄 한글 주제. 예: "복용 중인 약: ..."
    // [학습] - question      : 실제로 물은 문장
    // [학습] - selectedLabels: 사용자가 고른 선택지 글자
    /**
     * V2 맞춤 질문 답 하나 (NONE·UNKNOWN 답도 포함). topicLabel은 프롬프트에 보일 한글 주제 ("불편한 점: 쉽게 피곤해요").
     * 안전 규칙(조건 코드·금지 목록·사후 규칙·용량)은 이 값을 읽지 않는다. LLM의 성분 선택과 이유에만 쓴다.
     */
    public record PersonalizedAnswer(String topic, String topicLabel, String question, List<String> selectedLabels) {
    }

    // [학습] xxxOrEmpty() 메서드들은 null이면 빈 목록을 돌려준다. 쓰는 쪽에서 null 검사를 반복하지 않게 하려는 것이다.
    public List<PersonalizedAnswer> personalizedAnswersOrEmpty() {
        return personalizedAnswers == null ? List.of() : personalizedAnswers;
    }

    // [학습] 증상 대화에서 온 입력인지.
    /** V4 대화창 트랙 2 입력인지 (대화 세션에서 만든 입력) */
    public boolean isChat() {
        return chatSessionId != null;
    }

    // [학습] 맞춤 질문에서 온 입력인지.
    /** V2 정밀 추천 입력인지 (맞춤 질문 회차에서 만든 입력) */
    public boolean isPersonalized() {
        return sessionId != null;
    }

    // [학습] 복용 약 하나.
    // [학습] - drugId   : 약 마스터 테이블의 번호
    // [학습] - drugClass: 약의 계열. 예: "ACE_INHIBITOR". ★ 규칙은 약 이름이 아니라 이 계열로 판단한다
    // [학습] - name     : 약 이름. 예: "에날라프릴"
    // [학습] 약 마스터에 없는 약은 앞의 두 개가 null이라 계열 규칙에 걸리지 않는다.
    /** drugClass는 약 마스터의 계열(ACE_INHIBITOR 등). 마스터에 없는 약이면 drugId·drugClass가 null이고 name만 있다 */
    public record Medication(String drugId, String drugClass, String name) {
    }

    // [학습] 이미 먹는 성분 하나. 예: ("VITAMIN_C", 25, "mg")
    /** 현재 섭취 중인 성분과 하루 함량 (설문 Q-SUPPLEMENTS) */
    public record Intake(String ingredient, BigDecimal amount, String unit) {
    }

    // [학습] 비회원인지.
    public boolean isGuest() {
        return GUEST.equals(respondentType);
    }

    // [학습] 만 나이가 아니라 "올해 - 출생 연도"이다. 출생 연도를 모르면 null
    public Integer age() {
        return birthYear == null ? null : Year.now().getValue() - birthYear;
    }

    public List<String> conditionsOrEmpty() {
        return conditions == null ? List.of() : conditions;
    }

    public List<Medication> medicationsOrEmpty() {
        return medications == null ? List.of() : medications;
    }

    public List<String> goalsOrEmpty() {
        return goals == null ? List.of() : goals;
    }

    public List<Intake> currentIntakeOrEmpty() {
        return currentIntake == null ? List.of() : currentIntake;
    }
}
