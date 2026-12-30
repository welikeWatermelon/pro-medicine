package com.ucamp.app.domain.personalized.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ucamp.app.domain.personalized.planner.OptionKind;

// [학습] ========== 학습 38/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] 선택지 하나.
// [학습] - label: 화면에 보이는 글자. 예: "쉽게 피곤해요"
// [학습] - kind : 상태 태그. 예: CONCERN. OptionKind(학습 39)
// [학습] - code : 임신 고정 질문에만 있는 코드. 예: "PREGNANT". LLM이 만든 선택지는 null
// [학습] [다음] 학습 39 OptionKind
/**
 * ai_question_turns.options_json의 선택지 하나. code는 고정 질문(임신·수유)에만 있다 (NOT_APPLICABLE 등)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TurnOption(String label, OptionKind kind, String code) {
    // [학습] code가 없는 선택지(LLM이 만든 것)를 만드는 지름길.
    public static TurnOption of(String label, OptionKind kind) {
        return new TurnOption(label, kind, null);
    }
}
