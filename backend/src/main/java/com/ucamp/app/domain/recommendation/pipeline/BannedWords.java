package com.ucamp.app.domain.recommendation.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

// [학습] ========== 학습 21/49 · 4부 출력 검증 ④ (LLM 답을 믿지 않고 검사하기) ==========
// [학습] [역할] 의료 행위처럼 들리는 금지 표현 목록. 질문 검증(②)과 요약 검사(④)가 같이 쓴다.
// [학습] [다음] 학습 22 PostProcessSteps
/**
 * LLM 응답·맞춤 질문에서 금지하는 표현의 단일 원본.
 * PersonalizedQuestionValidator(맞춤 질문)와 RecommendationQualityCheck(추천 요약)가 공유한다.
 */
public final class BannedWords {
    private BannedWords() {}

    // [학습] 공통 금지어.
    /** 기본 금지어 (맞춤 질문 검증용) */
    public static final List<String> BASE = List.of("중단", "끊으세요", "진단", "처방", "복용을 멈추");

    // [학습] 요약용. BASE에 "진료", "의료진", "검사 결과"를 더한 것.
    /** 추천 요약 검증용 (BASE + 추가 표현, 중복 제거·순서 유지) */
    public static final List<String> QUALITY_CHECK;

    // [학습] static 블록: 클래스가 처음 쓰일 때 한 번만 실행되어 QUALITY_CHECK를 채운다.
    static {
        LinkedHashSet<String> set = new LinkedHashSet<>(BASE);
        set.add("진료");
        set.add("의료진");
        set.add("검사 결과");
        QUALITY_CHECK = List.copyOf(set);
    }
}
