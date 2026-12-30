package com.ucamp.app.domain.recommendation.service;

import com.ucamp.app.domain.recommendation.dto.RecommendationResponse;
import com.ucamp.app.domain.recommendation.entity.AiRecommendation;
import com.ucamp.app.domain.recommendation.entity.AiRecommendationItem;
import com.ucamp.app.domain.recommendation.pipeline.RuleOnlyPipeline;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

// [학습] ========== 학습 33/49 · 7부 비상 경로와 저장 ==========
// [학습] [역할] DB 행 → 화면에 보낼 응답. 계산은 없고 모양만 바꾼다.
// [학습] [다음] 학습 34 RecommendationResponse
/**
 * 추천 엔티티 ↔ 저장 형식 ↔ 응답 DTO 변환을 한 곳에 둔다.
 * - applied_rule_ids: 콤마로 이은 문자열, warnings: JSON 배열 문자열. 비어 있으면 null
 * - model_name이 RULE_ONLY면 규칙 기반 폴백 결과 (fallback = true + 안내 문구)
 * - 숫자(용량·현재 섭취량)는 일반 표기로 맞춘다: 계산 직후(1E+2)와 DB에서 읽은 값(100.00)이 같은 100으로 나가도록
 */
@Component
@RequiredArgsConstructor
public class RecommendationMapper {
    private final ObjectMapper objectMapper;

    // [학습] 여기서 추천 성분(items)과 제외된 성분(excludedItems)이 둘로 나뉜다. ⑥에서 표시한 excluded가 쓰이는 곳이다.
    public RecommendationResponse toResponse(AiRecommendation rec, List<AiRecommendationItem> items) {
        // [학습] 모델 이름이 "RULE_ONLY"면 비상 추천이라는 뜻.
        boolean fallback = RuleOnlyPipeline.VERSION.equals(rec.getModelName());
        return new RecommendationResponse(rec.getRecommendationId(), rec.responseIdOrNull(),
                rec.getStatus(), rec.getErrorCode(), rec.getModelName(), rec.getSummary(), rec.getCreatedAt(),
                items.stream().filter(i -> !i.isExcluded()).map(this::toItem).toList(),
                items.stream().filter(AiRecommendationItem::isExcluded).map(this::toItem).toList(),
                fallback,
                fallback ? RuleOnlyPipeline.NOTICE : null);
    }

    // [학습] 규칙 번호 목록 → "R-01,R-06" 한 줄 글자.
    public String encodeRuleIds(List<String> ruleIds) {
        return ruleIds.isEmpty() ? null : String.join(",", ruleIds);
    }

    // [학습] 문구 목록 → JSON 글자. 문구 안에 쉼표가 있을 수 있어서 쉼표로 잇지 않는다.
    public String encodeWarnings(List<String> warnings) {
        return warnings.isEmpty() ? null : objectMapper.writeValueAsString(warnings);
    }

    // [학습] 성분 한 행 → 응답의 성분 하나.
    private RecommendationResponse.Item toItem(AiRecommendationItem item) {
        return new RecommendationResponse.Item(item.getIngredientName(), item.getReason(), item.getSortOrder(),
                plain(item.getRecommendedAmount()), item.getUnit(), plain(item.getCurrentIntake()), item.getIntakeStatus(),
                item.getDoseNote(), decodeWarnings(item.getWarnings()), decodeRuleIds(item.getAppliedRuleIds()));
    }

    // [학습] 숫자 표기 정리. 1.1E+2 같은 지수 표기를 110으로 바꾼다.
    // 끝자리 0을 지우고 지수 표기(1E+2)가 되지 않게 소수 자릿수를 0 이상으로 둔다
    private static BigDecimal plain(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    // [학습] encodeRuleIds의 반대.
    private static List<String> decodeRuleIds(String value) {
        return value == null ? null : Arrays.asList(value.split(","));
    }

    // [학습] encodeWarnings의 반대.
    // JSON 배열이 아니면(직접 넣은 데이터 등) 원문 한 줄로 보여준다
    private List<String> decodeWarnings(String json) {
        if (json == null) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (JacksonException e) {
            return List.of(json);
        }
    }
}
