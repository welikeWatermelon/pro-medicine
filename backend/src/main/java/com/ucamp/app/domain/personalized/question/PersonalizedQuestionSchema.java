package com.ucamp.app.domain.personalized.question;

import com.ucamp.app.infra.llm.LlmOutputSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// [학습] ========== 학습 44/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] ② 질문 답변의 JSON 틀. RecommendationOutputSchema와 같은 방식이다.
// [학습] [결과 모양]
// [학습]   {
// [학습]     "question": "얼마나 자주 피곤한가요?",
// [학습]     "answerType": "SINGLE",
// [학습]     "options": [ { "label": "거의 매일", "kind": "CONCERN" }, … ]
// [학습]   }
// [학습] [다음] 학습 45 PersonalizedQuestionValidator
/**
 * 맞춤 질문 구조화 출력 스키마 (설계 6-3, json_schema strict).
 * 개수·길이 제한은 strict 스키마로 보장되지 않을 수 있어 PersonalizedQuestionValidator가 따로 막는다.
 */
public final class PersonalizedQuestionSchema {
    public static final String NAME = "submit_question";

    // [학습] 틀은 항상 같으므로 한 번만 만들어 계속 쓴다.
    private static final LlmOutputSchema SCHEMA = build();

    private PersonalizedQuestionSchema() {
    }

    public static LlmOutputSchema schema() {
        return SCHEMA;
    }

    // [학습] 틀을 만드는 코드.
    private static LlmOutputSchema build() {
        Map<String, Object> optionProps = new LinkedHashMap<>();
        optionProps.put("label", Map.of("type", "string"));
        // [학습] ★ 상태 태그를 네 개 중 하나로만 쓰게 강제한다. OptionKind와 글자가 같아야 한다.
        optionProps.put("kind", Map.of("type", "string", "enum", List.of("NONE", "UNKNOWN", "NORMAL", "CONCERN")));
        Map<String, Object> option = new LinkedHashMap<>();
        option.put("type", "object");
        option.put("additionalProperties", false);
        option.put("required", List.of("label", "kind"));
        option.put("properties", optionProps);

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("question", Map.of("type", "string"));
        props.put("answerType", Map.of("type", "string", "enum", List.of("SINGLE", "MULTI")));
        props.put("options", Map.of("type", "array", "items", option));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        schema.put("required", List.of("question", "answerType", "options"));
        schema.put("properties", props);
        return new LlmOutputSchema(NAME, schema, true);
    }
}
