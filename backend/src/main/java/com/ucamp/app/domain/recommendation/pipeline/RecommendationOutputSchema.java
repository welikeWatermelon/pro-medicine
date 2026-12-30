package com.ucamp.app.domain.recommendation.pipeline;

import com.ucamp.app.domain.health.entity.IngredientCode;
import com.ucamp.app.infra.llm.LlmOutputSchema;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// [학습] ========== 학습 14/49 · 3부 성분 고르기 ③ (입력을 모아 글로 바꾸고 LLM에 보내기) ==========
// [학습] [역할] LLM 답의 틀. "JSON으로 답해라"라고 말로 부탁하는 대신, API에 JSON Schema를 넘겨 모양을 강제한다. (그림 BEFORE와의 큰 차이)
// [학습] [코드가 어려워 보이면] 아래 자바 Map들은 결국 이 모양을 만드는 것뿐이다.
// [학습]   {
// [학습]     "recommendations": [ { "ingredient": "VITAMIN_C", "reason": "...", "priority": 1 } ],
// [학습]     "summary": "..."
// [학습]   }
// [학습] [그래도 ④ 검증이 필요한 이유] 이 스키마는 중복 성분, 순위 건너뜀, 요약 길이를 막지 못하고, 답이 중간에 잘릴 수도 있다.
// [학습] [다음] 학습 15 PipelineRequests
/**
 * 추천 결과 구조화 출력 스키마 (JSON Schema, strict). V1은 amount·unit 포함, V2부터는 뺀다.
 * strict 스키마는 additionalProperties=false와 모든 속성의 required가 필요하다 (OpenAI structured outputs 문서).
 * 이름 submit_recommendation은 프롬프트·검증 메시지에서 이 형식을 가리키는 말로 쓴다.
 */
public final class RecommendationOutputSchema {
    // [학습] 이 틀의 이름. 프롬프트와 재요청 문구에서도 같은 이름으로 부른다.
    public static final String NAME = "submit_recommendation";

    private RecommendationOutputSchema() {
    }

    // [학습] withDose: 용량 칸을 넣을지. V4는 false라서 LLM이 용량을 적을 칸 자체가 없다.
    // [학습] "적지 마라"고 부탁하는 것보다 칸을 없애는 쪽이 확실하다.
    public static LlmOutputSchema schema(boolean withDose) {
        Map<String, Object> itemProps = new LinkedHashMap<>();
        // [학습] 성분은 enum 목록 중 하나만 가능. 없는 성분을 지어낼 수 없게 한다.
        itemProps.put("ingredient", Map.of("type", "string",
                "enum", Arrays.stream(IngredientCode.values()).map(Enum::name).toList(),
                "description", "성분 코드"));
        itemProps.put("reason", Map.of("type", "string", "description", "이 사용자에게 필요한 이유 (한국어 한두 문장)"));
        // [학습] 추천 순서. "1부터 연속"은 설명일 뿐 스키마가 강제하지 못하므로 ④에서 다시 검사한다.
        itemProps.put("priority", Map.of("type", "integer", "description", "추천 순서. 1부터 빠짐없이 연속"));
        List<String> required = new ArrayList<>(List.of("ingredient", "reason", "priority"));
        // [학습] 옛 V1용 용량 칸. V4에서는 실행되지 않는다.
        if (withDose) {
            itemProps.put("amount", Map.of("type", List.of("number", "null"),
                    "description", "현재 복용 중인 영양제 함량을 뺀 하루 추가 섭취량. 모르면 null"));
            itemProps.put("unit", Map.of("type", List.of("string", "null"), "description", "amount의 단위. amount가 null이면 null"));
            required.add("amount");
            required.add("unit");
        }
        // [학습] 성분 하나의 틀. additionalProperties=false는 "정해진 칸 말고는 넣지 마라", required는 "이 칸은 꼭 채워라".
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "object");
        item.put("additionalProperties", false);
        item.put("required", required);
        item.put("properties", itemProps);

        // [학습] 바깥 틀: 성분 배열(recommendations)과 요약(summary).
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("recommendations", Map.of("type", "array", "items", item));
        props.put("summary", Map.of("type", "string", "description", "추천 전체 요약 (한국어)"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        schema.put("required", List.of("recommendations", "summary"));
        schema.put("properties", props);
        // [학습] 마지막 true가 strict. 모델이 답을 만들어 낼 때부터 이 틀을 지키게 한다.
        return new LlmOutputSchema(NAME, schema, true);
    }
}
