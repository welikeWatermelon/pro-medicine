package com.ucamp.app.infra.llm;

import lombok.Builder;

import java.util.List;

// [학습] ========== 학습 17/49 · 3부 성분 고르기 ③ (입력을 모아 글로 바꾸고 LLM에 보내기) ==========
// [학습] [역할] LLM에 보낼 요청 한 건. 위쪽은 LLM에 보내는 내용, callTag부터는 우리 DB에만 남기는 기록이다.
// [학습] [다음] 학습 18 LlmResponse
/**
 * LLM 요청. 아래 메타데이터(callTag ~ attemptNo)는 API로 보내지 않고 llm_call_logs 기록에만 쓴다.
 *
 * @param outputSchema 구조화 출력 스키마. null이면 텍스트 응답 (V0)
 * @param promptCache  true면 같은 고정 부분(시스템 프롬프트 + 스키마)끼리 캐시되도록 캐시 키를 보낸다 (V7~)
 * @param reasoningEffort 추론 강도(low 등). null이면 설정 기본값(spring.ai.openai.chat.reasoning-effort). V2 질문 생성만 low를 쓴다
 */
@Builder(toBuilder = true)
public record LlmRequest(
        // [학습] 모델 이름.
        String model,
        // [학습] 역할과 규칙.
        String system,
        // [학습] 사용자 메시지. 추천에서는 한 개만 보낸다.
        List<LlmMessage> messages,
        // [학습] 답의 최대 길이. 너무 작으면 JSON이 중간에 잘려 ④에서 실패한다.
        int maxTokens,
        // [학습] 답의 틀. RecommendationOutputSchema(학습 14)
        LlmOutputSchema outputSchema,
        // [학습] 프롬프트 캐시 사용 여부 (V7 이상). V4는 false
        boolean promptCache,
        // [학습] 모델이 얼마나 오래 생각할지. 질문 만들기(②)는 빨라야 해서 low를 쓴다.
        String reasoningEffort,
        // [학습] 무슨 호출인지. 아래 TAG_ 상수들 중 하나.
        String callTag,
        String pipelineVersion,
        String promptVersion,
        // [학습] 설문 응답 번호. 아래 evalRunId(평가), sessionId(맞춤 질문 회차)도 "어디서 온 호출인지" 기록용이다.
        Long responseId,
        String evalRunId,
        Long sessionId,
        // [학습] 같은 요청의 몇 번째 시도인지. ④의 "검증 실패 재요청"과는 다른 개념이다.
        int attemptNo,
        Long userId,
        String feature
) {
    public static final String TAG_RECOMMEND = "RECOMMEND";
    public static final String TAG_RECOMMEND_REPAIR = "RECOMMEND_REPAIR";
    /** V2 맞춤 질문 생성과 그 재요청 */
    public static final String TAG_PQ_QUESTION = "PQ_QUESTION";
    public static final String TAG_PQ_QUESTION_REPAIR = "PQ_QUESTION_REPAIR";
    /** V2 질문 미리 만들기: 프로필 주제 1단계 묶음 / 불편한 점 파생 주제 묶음 */
    public static final String TAG_PQ_QUESTION_BATCH = "PQ_QUESTION_BATCH";
    public static final String TAG_PQ_QUESTION_FOLLOWUP_BATCH = "PQ_QUESTION_FOLLOWUP_BATCH";
    /** V2 질문 이중 요청 (첫 요청이 늦을 때 보낸 두 번째 요청) */
    public static final String TAG_PQ_QUESTION_HEDGE = "PQ_QUESTION_HEDGE";

    // [학습] 값이 비어 있으면(0) 첫 번째 시도(1)로 본다.
    public int attemptNoOrDefault() {
        return attemptNo <= 0 ? 1 : attemptNo;
    }
}
