package com.ucamp.app.domain.recommendation.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.ucamp.app.domain.recommendation.entity.AiRecommendation;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

// [학습] ========== 학습 34/49 · 7부 비상 경로와 저장 ==========
// [학습] [역할] 프론트엔드가 받는 최종 추천 JSON의 모양. 여기까지 읽으면 설문 추천 한 바퀴가 끝난다.
// [학습] [다음] 학습 35 PersonalizedSessionController
/**
 * 저장된 추천 결과. POST(생성)와 GET(조회)이 같은 형식을 쓴다. 엔티티 → 응답 변환은 RecommendationMapper.
 * items = 최종 추천, excludedItems = 규칙으로 제외된 성분과 이유
 * status = PENDING | PROCESSING | DONE | FAILED (queue 모드). sync 모드 결과는 DONE
 * fallback·notice = LLM 장애로 규칙 기반 기본 안내를 보낸 경우
 */
public record RecommendationResponse(
        Long recommendationId,
        Long responseId,
        // [학습] PENDING, PROCESSING, DONE, FAILED 중 하나.
        String status,
        String errorCode,
        String modelName,
        // [학습] 추천 요약 문장.
        String summary,
        LocalDateTime createdAt,
        // [학습] 추천 성분.
        List<Item> items,
        // [학습] 금기로 빠진 성분과 이유. 왜 빠졌는지 설명할 수 있다.
        List<Item> excludedItems,
        // [학습] 비상 추천인지. true면 notice에 안내 문구가 있다.
        boolean fallback,
        @JsonInclude(JsonInclude.Include.NON_NULL) String notice
) {
    // [학습] 성분 하나. RecommendationItem과 거의 같은 구조다.
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(String ingredient, String reason, int sortOrder, BigDecimal amount, String unit,
                       BigDecimal currentIntake, String intakeStatus, String doseNote, List<String> warnings,
                       List<String> appliedRuleIds) {
    }

    // [학습] 처리가 끝났는지. 컨트롤러가 200과 202를 고를 때 쓴다.
    /** 처리가 끝났는지 (sync 모드 200, queue 접수 202를 고를 때 쓴다) */
    @JsonIgnore
    public boolean isDone() {
        return AiRecommendation.DONE.equals(status);
    }
}
