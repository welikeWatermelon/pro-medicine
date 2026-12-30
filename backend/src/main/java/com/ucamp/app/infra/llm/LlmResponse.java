package com.ucamp.app.infra.llm;

import tools.jackson.databind.JsonNode;
import lombok.Builder;

// [학습] ========== 학습 18/49 · 3부 성분 고르기 ③ (입력을 모아 글로 바꾸고 LLM에 보내기) ==========
// [학습] [역할] LLM이 돌려준 답. 추천에서 가장 많이 쓰는 값은 output(파싱된 JSON)과 callLogId다.
// [학습] [다음] 학습 19 RecommendationOutputValidator
/**
 * LLM 응답.
 *
 * @param text       텍스트 응답 (구조화 출력이면 빈 문자열)
 * @param output     구조화 출력을 파싱한 JSON (요청에 스키마가 없거나 파싱하지 못했으면 null)
 * @param stopReason 응답이 끝난 이유 (예: stop, length)
 * @param callLogId  LoggingLlmClient가 남긴 llm_call_logs 행 ID (기록하지 않았으면 null)
 */
@Builder(toBuilder = true)
public record LlmResponse(
        // [학습] 일반 글 답. 구조화 출력을 쓰면 비어 있다.
        String text,
        // [학습] ★ JSON으로 파싱된 답. 파싱에 실패하면 null이고, 그러면 ④가 "형식으로 답하지 않았다"로 잡는다.
        JsonNode output,
        // [학습] 답이 끝난 이유. length면 길이 제한에 걸려 잘렸다는 뜻이다.
        String stopReason,
        // [학습] 쓴 토큰 수 (비용 계산용).
        LlmUsage usage,
        // [학습] 걸린 시간 (밀리초).
        long latencyMs,
        String model,
        String requestId,
        // [학습] 이 호출의 기록 번호. 검증에 실패하면 이 번호로 기록에 결과를 표시한다.
        Long callLogId
) {
}
