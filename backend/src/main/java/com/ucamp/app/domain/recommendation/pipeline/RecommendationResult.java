package com.ucamp.app.domain.recommendation.pipeline;

import lombok.Builder;

import java.util.List;

// [학습] ========== 학습 09/49 · 2부 데이터 모양 (단계 사이를 오가는 객체) ==========
// [학습] [역할] 파이프라인 전체의 결과. StructuredPipeline(학습 04)의 run()이 만들고 RecommendationStore(학습 32)가 저장한다.
// [학습] [다음] 학습 10 IngredientCode
/**
 * 파이프라인 실행 결과.
 * items에는 규칙으로 제외된 성분도 excluded=true로 남는다 (raw_violation_rate 계산용). 최종 추천은 finalItems().
 *
 * @param parseSuccess false면 재요청까지 다 해도 LLM 출력을 해석하지 못한 것 (parse_fail_rate)
 * @param llmCallLogIds 이 결과를 만드는 데 쓴 llm_call_logs 행 ID
 */
@Builder(toBuilder = true)
public record RecommendationResult(
        // [학습] 어떤 파이프라인이 만들었나. 예: "V4", "RULE_ONLY"
        String pipelineVersion,
        // [학습] 어떤 프롬프트를 썼나. 예: "v4.4-p"
        String promptVersion,
        // [학습] 어떤 모델이 답했나.
        String model,
        // [학습] LLM 답의 형식이 끝내 맞았나. false면 items가 비어 있다.
        boolean parseSuccess,
        // [학습] 성분 목록. 제외된 성분(excluded=true)도 들어 있다.
        List<RecommendationItem> items,
        // [학습] 추천 전체 요약 문장.
        String summary,
        // [학습] 이 결과에 쓰인 LLM 호출 기록 번호들. 문제가 생겼을 때 거슬러 찾을 수 있다.
        List<Long> llmCallLogIds,
        // [학습] LLM 없이 규칙만으로 만든 결과인지.
        boolean fallback,
        // [학습] 저장해 둔 LLM 답을 재사용했는지 (V6).
        boolean cacheHit,
        // [학습] 실패했을 때의 이유 코드. 성공이면 null
        String failureReason
) {
    // [학습] "형식 실패" 결과를 만드는 지름길. 성분은 빈 목록이다.
    // [학습] 참고: RecommendationService는 parseSuccess를 따로 검사하지 않으므로, 이 경우 성분이 없는 추천이 저장된다.
    /** 재요청까지 해도 LLM 출력을 해석하지 못한 결과 (빈 항목) */
    public static RecommendationResult parseFailure(String pipelineVersion, String promptVersion, String model,
                                                    List<Long> llmCallLogIds, String failureReason) {
        return builder().pipelineVersion(pipelineVersion).promptVersion(promptVersion).model(model)
                .llmCallLogIds(llmCallLogIds).parseSuccess(false).items(List.of()).failureReason(failureReason).build();
    }

    public List<RecommendationItem> itemsOrEmpty() {
        return items == null ? List.of() : items;
    }

    // [학습] 사용자에게 실제로 추천할 성분만 (제외된 것을 뺀 목록).
    public List<RecommendationItem> finalItems() {
        return itemsOrEmpty().stream().filter(i -> !i.excluded()).toList();
    }

    public List<Long> llmCallLogIdsOrEmpty() {
        return llmCallLogIds == null ? List.of() : llmCallLogIds;
    }
}
