package com.ucamp.app.domain.personalized.planner;

// [학습] ========== 학습 40/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] 질문 주제 하나.
// [학습] - type      : 주제의 종류 (아래 enum)
// [학습] - code      : 기록용 코드. 예: "MED:METFORMIN". 같은 주제를 두 번 묻지 않도록 비교하는 이름표다
// [학습] - subject   : LLM에 알려 줄 대상. 예: 약 이름
// [학습] - maxDepth  : 같은 주제로 최대 몇 번 물을 수 있는지
// [학습] - answerType: SINGLE(하나 고르기) 또는 MULTI(최대 두 개)
// [학습] [다음] 학습 41 TopicPlanner
/**
 * 맞춤 질문 주제 (설계 5-1).
 *
 * @param code     기록·로그용 코드. CONCERN_OPEN, CONCERN:쉽게 피곤해요, MED:METFORMIN, CONDITION:HYPERTENSION, LIFESTYLE:SMOKING
 * @param subject  LLM에 넣을 대상. CONCERN은 사용자가 고른 라벨, MED는 약 이름(계열), CONDITION·LIFESTYLE은 코드
 * @param maxDepth 같은 주제로 이어서 물을 수 있는 최대 깊이
 */
public record Topic(Type type, String code, String subject, int maxDepth, String answerType) {
    // [학습] 답 방식: 하나만 고르기. 아래 MULTI는 최대 두 개.
    public static final String SINGLE = "SINGLE";
    public static final String MULTI = "MULTI";
    // [학습] code의 최대 길이.
    public static final int CODE_LENGTH = 60;

    // [학습] 주제 종류: 불편한 점 묻기(첫 질문), 고른 불편한 점, 약, 질환, 생활습관.
    public enum Type {
        CONCERN_OPEN, CONCERN, MED, CONDITION, LIFESTYLE
    }

    // [학습] 모든 회차의 첫 LLM 질문(불편한 점 묻기). 유일하게 두 개까지 고를 수 있다.
    public static final Topic CONCERN_OPEN = new Topic(Type.CONCERN_OPEN, "CONCERN_OPEN", null, 1, MULTI);

    // [학습] 사용자가 고른 불편한 점. 깊이 2까지 묻는다.
    public static Topic concern(String label) {
        return new Topic(Type.CONCERN, code("CONCERN:", label), label, 2, SINGLE);
    }

    // [학습] 복용 약. 깊이 2까지 묻는다. 계열이 같은 약은 code가 같아서 한 주제로 합쳐진다.
    /** 계열이 있으면 MED:{계열}, 약 마스터에 없는 약이면 MED:{이름} (LLM에는 이름만) */
    public static Topic medication(String drugClass, String name) {
        String key = drugClass != null ? drugClass : name;
        String subject = drugClass == null ? name : (name == null ? drugClass : name + "(" + drugClass + ")");
        return new Topic(Type.MED, code("MED:", key), subject, 2, SINGLE);
    }

    // [학습] 질환. 한 번만 묻는다.
    public static Topic condition(String conditionCode) {
        return new Topic(Type.CONDITION, code("CONDITION:", conditionCode), conditionCode, 1, SINGLE);
    }

    // [학습] 생활습관. 한 번만 묻는다.
    public static Topic lifestyle(String habit) {
        return new Topic(Type.LIFESTYLE, code("LIFESTYLE:", habit), habit, 1, SINGLE);
    }

    // [학습] 앞 글자(예: "MED:")와 이름을 붙여 코드를 만들고, 너무 길면 자른다.
    private static String code(String prefix, String key) {
        String code = prefix + (key == null ? "" : key.strip());
        return code.length() <= CODE_LENGTH ? code : code.substring(0, CODE_LENGTH);
    }
}
