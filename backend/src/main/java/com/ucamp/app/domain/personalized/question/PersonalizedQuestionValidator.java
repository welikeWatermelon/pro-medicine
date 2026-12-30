package com.ucamp.app.domain.personalized.question;

import com.ucamp.app.domain.personalized.planner.OptionKind;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import com.ucamp.app.domain.recommendation.pipeline.BannedWords;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

// [학습] ========== 학습 45/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] LLM이 만든 질문 검사. ④의 RecommendationOutputValidator와 같은 역할을 ②에서 한다.
// [학습] [검사하는 것] 형식, 질문 길이, 이전 질문과 중복, 선택지 개수·길이·중복, "잘 모르겠어요" 1개 필수, 금지어
// [학습] [눈여겨볼 점] 프롬프트에는 "50자 이내"라고 쓰고 여기서는 60자까지 허용한다.
// [학습] [다음] 학습 46 GeneratedQuestion
/**
 * 맞춤 질문 구조화 출력 검증 (설계 6-4). 실패 이유(message)는 재요청 메시지에 그대로 붙이고,
 * 종류(code)는 측정에서 "어떤 규칙이 얼마나 막았는지" 집계에 쓴다.
 */
@Component
public class PersonalizedQuestionValidator {
    // [학습] 여기부터 네 개는 선택지 개수와 글자 수의 한도.
    public static final int MIN_OPTIONS = 2;
    public static final int MAX_OPTIONS = 5;
    public static final int MAX_LABEL_LENGTH = 20;
    public static final int MAX_QUESTION_LENGTH = 60;
    // [학습] 질문과 선택지에 쓰면 안 되는 말.
    /** 약을 끊게 하거나 진단·처방처럼 들리는 말 */
    public static final List<String> BANNED_WORDS = BannedWords.BASE;

    // [학습] 어떤 규칙을 어겼는지의 종류 (측정용).
    /** 검증 실패 종류 */
    public enum Code {
        FORMAT, ANSWER_TYPE, OPTION_COUNT, DUPLICATE_LABEL, LABEL_LENGTH, UNKNOWN_COUNT, NONE_COUNT,
        QUESTION_LENGTH, REPEATED_QUESTION, BANNED_WORD
    }

    // [학습] 위반 하나: 종류(code) + LLM에게 돌려줄 설명(message).
    public record Violation(Code code, String message) {
    }

    // [학습] 검사 본체. 형식이 깨졌으면 바로 끝내고, 아니면 나머지 문제를 모두 모은다.
    /**
     * @param expectedAnswerType 서버가 요청한 SINGLE / MULTI
     * @param previousQuestions  이 회차에서 이미 낸 질문 문장
     */
    public List<Violation> validate(JsonNode output, String expectedAnswerType, Collection<String> previousQuestions) {
        List<Violation> v = new ArrayList<>();
        if (output == null || output.isNull() || output.isMissingNode() || !output.isObject()) {
            v.add(new Violation(Code.FORMAT, "정해진 JSON 형식(submit_question 스키마)으로 답하지 않았다"));
            return v;
        }
        JsonNode question = output.get("question");
        JsonNode answerType = output.get("answerType");
        JsonNode options = output.get("options");
        if (question == null || !question.isString() || answerType == null || !answerType.isString()
                || options == null || !options.isArray()) {
            v.add(new Violation(Code.FORMAT, "question(문자열), answerType(문자열), options(배열)가 모두 있어야 한다"));
            return v;
        }
        if (!expectedAnswerType.equals(answerType.asString())) {
            v.add(new Violation(Code.ANSWER_TYPE, "answerType은 " + expectedAnswerType + "이어야 한다 (받은 값: "
                    + answerType.asString() + ")"));
        }
        validateQuestion(question.asString(), previousQuestions, v);
        validateOptions(options, v);
        return v;
    }

    // [학습] 질문 문장 검사: 길이 → 중복 → 금지어.
    private static void validateQuestion(String text, Collection<String> previous, List<Violation> v) {
        String q = text.strip();
        if (q.isEmpty() || q.length() > MAX_QUESTION_LENGTH) {
            v.add(new Violation(Code.QUESTION_LENGTH, "질문은 1~" + MAX_QUESTION_LENGTH + "자여야 한다 (지금 " + q.length() + "자)"));
        }
        if (isRepeated(q, previous)) {
            v.add(new Violation(Code.REPEATED_QUESTION, "이전 질문과 같은 문장이다. 다른 내용을 물어라"));
        }
        bannedWord(q).ifPresent(w -> v.add(new Violation(Code.BANNED_WORD, "질문에 쓰면 안 되는 말 '" + w + "'이 있다")));
    }

    // [학습] 선택지 검사: 개수 → 하나씩(형식, 길이, 중복, 금지어) → 태그 개수.
    private static void validateOptions(JsonNode options, List<Violation> v) {
        int count = options.size();
        if (count < MIN_OPTIONS || count > MAX_OPTIONS) {
            v.add(new Violation(Code.OPTION_COUNT, "선택지는 " + MIN_OPTIONS + "~" + MAX_OPTIONS + "개여야 한다 (지금 " + count + "개)"));
        }
        Set<String> labels = new HashSet<>();
        int unknown = 0;
        int none = 0;
        int index = 0;
        for (JsonNode o : options) {
            index++;
            String at = "options[" + index + "]";
            JsonNode label = o.get("label");
            JsonNode kind = o.get("kind");
            if (label == null || !label.isString() || kind == null || !kind.isString() || kindOf(kind.asString()) == null) {
                v.add(new Violation(Code.FORMAT, at + "에 label(문자열)과 kind(NONE/UNKNOWN/NORMAL/CONCERN)가 있어야 한다"));
                continue;
            }
            String l = label.asString().strip();
            if (l.isEmpty() || l.length() > MAX_LABEL_LENGTH) {
                v.add(new Violation(Code.LABEL_LENGTH, at + ".label은 1~" + MAX_LABEL_LENGTH + "자여야 한다 (지금 " + l.length() + "자)"));
            }
            if (!labels.add(normalize(l))) {
                v.add(new Violation(Code.DUPLICATE_LABEL, at + ".label '" + l + "'이 다른 선택지와 같다"));
            }
            bannedWord(l).ifPresent(w -> v.add(new Violation(Code.BANNED_WORD, at + ".label에 쓰면 안 되는 말 '" + w + "'이 있다")));
            OptionKind k = kindOf(kind.asString());
            if (k == OptionKind.UNKNOWN) {
                unknown++;
            } else if (k == OptionKind.NONE) {
                none++;
            }
        }
        // [학습] "잘 모르겠어요"가 꼭 하나 있어야 한다. 모르는 사람이 억지로 아무거나 고르지 않게 하려는 것이다.
        if (unknown != 1) {
            v.add(new Violation(Code.UNKNOWN_COUNT, "kind가 UNKNOWN인 선택지(\"잘 모르겠어요\")가 정확히 1개여야 한다 (지금 " + unknown + "개)"));
        }
        // [학습] "없어요"는 없어도 되지만 두 개일 수는 없다.
        if (none > 1) {
            v.add(new Violation(Code.NONE_COUNT, "kind가 NONE인 선택지(\"없어요\")는 1개 이하여야 한다 (지금 " + none + "개)"));
        }
    }

    // [학습] 띄어쓰기만 다른 문장도 같은 질문으로 본다. 뜻이 비슷한 다른 문장까지는 잡지 못한다.
    /** 이전 질문과 같은 문장인지 (공백 무시). 미리 만든 질문을 쓰기 직전에 다시 확인할 때 쓴다 */
    public static boolean isRepeated(String question, Collection<String> previousQuestions) {
        String normalized = normalize(question.strip());
        return previousQuestions.stream().anyMatch(p -> normalize(p).equals(normalized));
    }

    // [학습] 글에 들어 있는 첫 금지어.
    public static Optional<String> bannedWord(String text) {
        return BANNED_WORDS.stream().filter(text::contains).findFirst();
    }

    // [학습] 글자 → enum. 없는 태그면 예외 대신 null
    private static OptionKind kindOf(String value) {
        try {
            return OptionKind.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // [학습] 비교하기 좋게 공백을 모두 없앤다.
    private static String normalize(String s) {
        return s.replaceAll("\\s+", "").strip();
    }
}
