package com.ucamp.app.domain.recommendation.pipeline;

import tools.jackson.databind.JsonNode;
import com.ucamp.app.domain.health.entity.IngredientCode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

// [학습] ========== 학습 19/49 · 4부 출력 검증 ④ (LLM 답을 믿지 않고 검사하기) ==========
// [학습] [역할] LLM이 준 JSON의 형식을 검사해서 "틀린 이유" 문장 목록을 돌려준다. 빈 목록이면 통과.
// [학습] [왜 예외가 아니라 목록인가] 이유를 모두 모아 재요청 메시지에 그대로 붙이기 위해서다. 그래서 오류 문장이 LLM이 읽을 말투로 쓰여 있다.
// [학습] [여기서 안 하는 것] 금기 성분 검사. 형식만 맞으면 위험한 성분도 통과하고, 그건 ⑥이 막는다.
// [학습] [같이 볼 테스트] RecommendationOutputValidatorTest
// [학습] [다음] 학습 20 RecommendationQualityCheck
/**
 * 구조화 출력(submit_recommendation 스키마) 검증 (V1부터). 실패 이유는 재요청 메시지에 그대로 붙인다.
 * 스키마 위반, 알 수 없는 성분 코드, 중복 성분, priority 불연속(1부터 연속이 아님)을 잡는다.
 */
@Component
public class RecommendationOutputValidator {

    // [학습] 검사 순서: 답이 있나 → 객체인가 → summary → recommendations 배열 → 성분 하나하나 → 순위가 연속인가
    // [학습] withDose는 옛 V1용. V4에서는 false
    public List<String> validate(JsonNode input, boolean withDose) {
        List<String> errors = new ArrayList<>();
        // [학습] JSON 자체가 없으면 더 볼 것이 없으므로 바로 돌려준다.
        if (input == null || input.isNull() || input.isMissingNode()) {
            errors.add("정해진 JSON 형식(submit_recommendation 스키마)으로 답하지 않았다");
            return errors;
        }
        if (!input.isObject()) {
            errors.add("도구 입력이 JSON 객체가 아니다");
            return errors;
        }
        // [학습] 요약이 없으면 오류만 적어 두고 계속 검사한다. 한 번에 모든 오류를 알려 주기 위해서다.
        JsonNode summary = input.get("summary");
        if (summary == null || !summary.isString()) {
            errors.add("summary(문자열)가 없다");
        }
        JsonNode recs = input.get("recommendations");
        if (recs == null || !recs.isArray()) {
            errors.add("recommendations(배열)가 없다");
            return errors;
        }
        // [학습] 이미 나온 성분 모음. 같은 성분이 두 번 나오는지 볼 때 쓴다.
        Set<String> seen = new HashSet<>();
        // [학습] 나온 순위 모음. TreeSet이라 자동으로 작은 수부터 정렬된다.
        Set<Integer> priorities = new TreeSet<>();
        int index = 0;
        for (JsonNode r : recs) {
            index++;
            // [학습] 몇 번째 성분의 문제인지 알려 주는 위치 글자. 예: recommendations[2]
            String at = "recommendations[" + index + "]";
            if (!r.isObject()) {
                errors.add(at + "가 객체가 아니다");
                continue;
            }
            validateItem(r, at, seen, priorities, errors);
            if (withDose) {
                validateDose(r, at, errors);
            }
        }
        // [학습] 순위가 1, 2, 3…으로 빠짐없이 이어지는지 확인한다. {1, 2, 4}면 3이 나와야 할 자리에 4가 있어서 걸린다.
        int expected = 1;
        for (int p : priorities) {
            if (p != expected) {
                errors.add("priority는 1부터 빠짐없이 연속이어야 한다 (받은 값: " + priorities + ")");
                break;
            }
            expected++;
        }
        return errors;
    }

    // [학습] 성분 하나 검사: 성분 코드 → 이유 → 순위.
    private static void validateItem(JsonNode r, String at, Set<String> seen, Set<Integer> priorities, List<String> errors) {
        JsonNode ingredient = r.get("ingredient");
        if (ingredient == null || !ingredient.isString()) {
            errors.add(at + ".ingredient가 없다");
        // [학습] 스키마의 enum이 있어도 서버가 한 번 더 확인한다. 외부에서 온 값은 다시 검사하는 것이 안전하다.
        } else if (IngredientCode.find(ingredient.asString()).isEmpty()) {
            errors.add(at + ".ingredient '" + ingredient.asString() + "'는 허용된 성분 코드가 아니다");
        // [학습] Set.add()는 이미 있는 값이면 false를 준다. 즉 !add(...)는 "중복이다"라는 뜻이다.
        } else if (!seen.add(ingredient.asString())) {
            errors.add(at + ".ingredient '" + ingredient.asString() + "'가 중복됐다");
        }
        JsonNode reason = r.get("reason");
        // [학습] 이유가 없거나 빈칸뿐이면 오류.
        if (reason == null || !reason.isString() || reason.asString().isBlank()) {
            errors.add(at + ".reason이 없다");
        }
        JsonNode priority = r.get("priority");
        // [학습] 순위가 정수가 아니면 오류. 같은 순위가 두 번 나와도 오류다.
        if (priority == null || !priority.canConvertToInt() || !priority.isIntegralNumber()) {
            errors.add(at + ".priority(정수)가 없다");
        } else if (!priorities.add(priority.asInt())) {
            errors.add(at + ".priority " + priority.asInt() + "가 중복됐다");
        }
    }

    // [학습] 옛 V1 전용 용량 검사. V4에서는 불리지 않는다.
    // V1만: LLM이 채운 용량 형식
    private static void validateDose(JsonNode r, String at, List<String> errors) {
        JsonNode amount = r.get("amount");
        JsonNode unit = r.get("unit");
        if (amount != null && !amount.isNull() && (!amount.isNumber() || amount.decimalValue().signum() < 0)) {
            errors.add(at + ".amount는 0 이상 숫자 또는 null이어야 한다");
        }
        if (unit != null && !unit.isNull() && !unit.isString()) {
            errors.add(at + ".unit은 문자열 또는 null이어야 한다");
        }
        boolean hasAmount = amount != null && !amount.isNull();
        boolean hasUnit = unit != null && !unit.isNull();
        if (hasAmount != hasUnit) {
            errors.add(at + ".amount와 unit은 함께 있거나 함께 null이어야 한다");
        }
    }
}
