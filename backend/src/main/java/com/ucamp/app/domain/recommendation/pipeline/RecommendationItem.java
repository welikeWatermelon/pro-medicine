package com.ucamp.app.domain.recommendation.pipeline;

import lombok.Builder;

import java.math.BigDecimal;
import java.util.List;

// [학습] ========== 학습 08/49 · 2부 데이터 모양 (단계 사이를 오가는 객체) ==========
// [학습] [역할] 추천 성분 한 개. 단계를 지날 때마다 빈칸이 채워진다. 어느 단계가 어떤 칸을 채우는지가 핵심이다.
// [학습]   ③ LLM       → ingredient, reason, sortOrder
// [학습]   ⑤ 용량 계산 → amount, unit, currentIntake, intakeStatus, doseNote
// [학습]   ⑥ 금기 규칙 → excluded, appliedRuleIds, warnings
// [학습] [다음] 학습 09 RecommendationResult
/**
 * 추천 성분 한 개.
 *
 * @param ingredient     V0는 LLM이 준 이름 원문, V1부터는 성분 코드
 * @param amount         하루 추가 섭취량 (V0·V1은 LLM 값, V2부터 기준표 계산). 없으면 null
 * @param currentIntake  계산에 쓴 현재 섭취량
 * @param intakeStatus   KNOWN | UNKNOWN
 * @param excluded       규칙으로 제외됨. 제외돼도 목록에 남겨 LLM 원래 출력을 보존한다
 */
@Builder(toBuilder = true)
public record RecommendationItem(
        // [학습] 성분 코드. 예: "VITAMIN_C"
        String ingredient,
        // [학습] LLM이 쓴 "이 사람에게 필요한 이유"
        String reason,
        // [학습] 추천 순서 (LLM이 준 priority). 1이 맨 위
        int sortOrder,
        // [학습] 서버가 계산한 하루 추가 섭취량. 기준값이 없으면 null
        BigDecimal amount,
        // [학습] amount의 단위. 예: "mg"
        String unit,
        // [학습] 계산에 쓴 현재 섭취량. 모르면 null
        BigDecimal currentIntake,
        // [학습] 현재 섭취량을 알고 계산했으면 KNOWN, 모르고 계산했으면 UNKNOWN. 기준값이 없으면 null
        String intakeStatus,
        // [학습] 용량에 붙는 설명. 예: "현재 섭취량 미반영"
        String doseNote,
        // [학습] true면 금기로 제외된 성분. ★ 목록에서 지우지 않고 표시만 한다. LLM이 원래 무엇을 골랐는지와 제외 이유를 남기기 위해서다.
        boolean excluded,
        // [학습] 걸린 규칙 번호들. 예: ["R-13"]
        List<String> appliedRuleIds,
        // [학습] 사용자에게 보여 줄 안내 문구들.
        List<String> warnings
) {
    // [학습] 아래 둘은 null 대신 빈 목록을 주는 편의 메서드.
    public List<String> appliedRuleIdsOrEmpty() {
        return appliedRuleIds == null ? List.of() : appliedRuleIds;
    }

    public List<String> warningsOrEmpty() {
        return warnings == null ? List.of() : warnings;
    }
}
