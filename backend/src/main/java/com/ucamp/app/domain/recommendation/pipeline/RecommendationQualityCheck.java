package com.ucamp.app.domain.recommendation.pipeline;

import com.ucamp.app.domain.health.entity.IngredientCode;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// [학습] ========== 학습 20/49 · 4부 출력 검증 ④ (LLM 답을 믿지 않고 검사하기) ==========
// [학습] [역할] 형식은 맞지만 내용이 아쉬운 "약한 오류" 검사. 주로 요약(summary) 문장을 본다.
// [학습] [강한 오류와의 차이]
// [학습]   강한 오류(형식)가 재요청 뒤에도 남음 → 결과 실패
// [학습]   약한 오류(품질)가 재요청 뒤에도 남음 → 요약만 고정 문구로 바꾸고 성공 처리
// [학습] [왜 나눴나] 요약이 조금 길다고 추천 전체를 버리면 사용자가 손해이기 때문이다.
// [학습] [다음] 학습 21 BannedWords
/**
 * 추천 출력의 "약한 오류" 검사 (v4.2 프롬프트부터, V4·V6·V7·V8). 형식 오류(RecommendationOutputValidator)와 달리
 * 1회 재요청 뒤에도 남으면 실패로 보지 않는다: 요약 문제는 고정 문구로 바꾸고, 성분 0개는 그대로 저장한다.
 * - 요약: 100자 이내, 2문장 이내, 진료·처방·검사 지시 금지, 제외·금지 성분 언급 금지
 * - 성분: 1개 이상 (안전은 서버 규칙이 검증하므로 불확실하다는 이유로 비우지 않는다)
 */
public final class RecommendationQualityCheck {
    // [학습] 요약 최대 글자 수. 바로 아래는 최대 문장 수.
    public static final int SUMMARY_MAX_LENGTH = 100;
    public static final int SUMMARY_MAX_SENTENCES = 2;
    // [학습] 문제 있는 요약 대신 보여 줄 안전한 문장.
    /** 요약을 쓸 수 없을 때 대신 쓰는 문구 */
    public static final String FALLBACK_SUMMARY = "입력하신 정보를 바탕으로 고른 성분이에요.";
    // [학습] 요약에 쓰면 안 되는 말. BannedWords(학습 21)
    /** 요약에 쓸 수 없는 금지어 (BannedWords.BASE + 진료·처방·검사 지시) */
    static final List<String> BANNED_WORDS = BannedWords.QUALITY_CHECK;
    // [학습] 문장 끝을 찾는 정규식. 마침표류 뒤에 공백이나 글의 끝이 와야 문장 끝으로 본다. 그래서 "2.4mg"의 점은 세지 않는다.
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?。](?=\\s|$)");

    private RecommendationQualityCheck() {
    }

    // [학습] 검사 결과. 요약 문제(summaryErrors)와 성분 문제(itemErrors)를 나눠 담는다. 요약 문제만 고정 문구로 고칠 수 있기 때문이다.
    /** 검사 결과. summaryErrors가 남으면 요약을 고정 문구로 바꾼다 */
    public record Result(List<String> summaryErrors, List<String> itemErrors) {
        // [학습] 둘 다 비어 있으면 통과.
        public boolean ok() {
            return summaryErrors.isEmpty() && itemErrors.isEmpty();
        }

        // [학습] 두 목록을 합친다. 재요청 메시지에 붙일 때 쓴다.
        public List<String> all() {
            List<String> all = new ArrayList<>(summaryErrors);
            all.addAll(itemErrors);
            return all;
        }
    }

    // [학습] 검사 본체. banned는 이 사용자에게 금지된 성분 코드다.
    /** output은 형식 검증을 통과한 것. banned = 이번 사용자의 사전 금지 성분 코드 */
    public static Result check(JsonNode output, Collection<String> banned) {
        List<String> summaryErrors = new ArrayList<>();
        String summary = output.path("summary").asString("");
        // [학습] 이모지 같은 글자도 1글자로 세려고 length() 대신 codePointCount를 쓴다.
        int length = summary.codePointCount(0, summary.length());
        if (length > SUMMARY_MAX_LENGTH) {
            summaryErrors.add("summary는 " + SUMMARY_MAX_LENGTH + "자 이내로 쓴다 (지금 " + length + "자)");
        }
        // [학습] 문장 수 검사.
        int sentences = sentences(summary);
        if (sentences > SUMMARY_MAX_SENTENCES) {
            summaryErrors.add("summary는 " + SUMMARY_MAX_SENTENCES + "문장 이내로 쓴다 (지금 " + sentences
                    + "문장). 성분별 설명은 각 성분의 reason에 쓴다");
        }
        // [학습] "진료", "처방" 같은 말 검사. 요약이 진료·처방 지시처럼 들리지 않게 한다.
        bannedWord(summary).ifPresent(w -> summaryErrors.add("summary에 진료·처방·검사 지시나 금지 표현(\"" + w
                + "\")을 쓰지 않는다"));
        // [학습] 제외될 성분이 요약에 나오면, 요약에는 "칼륨을 추천해요"라고 쓰여 있는데 목록에는 없는 모순이 생긴다. 그것을 막는다.
        mentionedBanned(summary, banned).ifPresent(name -> summaryErrors.add("summary에 제외·금지 성분(" + name
                + ")을 언급하지 않는다"));

        List<String> itemErrors = new ArrayList<>();
        // [학습] 성분이 0개면 다시 묻는다. LLM이 지나치게 조심해서 아무것도 고르지 않는 경우를 줄인다.
        if (output.path("recommendations").isEmpty()) {
            itemErrors.add("recommendations에 성분을 1개 이상 고른다. 금기·용량·상한은 서버가 따로 검증하므로 정보가"
                    + " 불확실하다는 이유로 비우지 않는다");
        }
        return new Result(summaryErrors, itemErrors);
    }

    // [학습] 문장 수 세기. 마지막 문장에 마침표가 없어도 한 문장으로 센다.
    static int sentences(String text) {
        String t = text.strip();
        if (t.isEmpty()) {
            return 0;
        }
        Matcher m = SENTENCE_END.matcher(t);
        int count = 0;
        int lastEnd = 0;
        while (m.find()) {
            count++;
            lastEnd = m.end();
        }
        // 마지막 문장에 마침표가 없어도 한 문장으로 센다
        return t.substring(lastEnd).isBlank() ? count : count + 1;
    }

    // [학습] 글에 들어 있는 첫 번째 금지어.
    private static Optional<String> bannedWord(String text) {
        return BANNED_WORDS.stream().filter(text::contains).findFirst();
    }

    // [학습] 금지 성분의 한글 이름이 요약에 나오는지. 띄어쓰기를 무시하고 비교한다.
    // "비타민 A (레티놀)"은 "비타민A"로도 찾는다 (공백·괄호 설명 무시)
    private static Optional<String> mentionedBanned(String summary, Collection<String> banned) {
        String compact = summary.replaceAll("\\s", "");
        return banned.stream().map(IngredientCode::find).flatMap(Optional::stream)
                .map(IngredientCode::getNameKo)
                .filter(name -> compact.contains(name.replaceAll("\\s*\\(.*\\)", "").replaceAll("\\s", "")))
                .findFirst();
    }
}
