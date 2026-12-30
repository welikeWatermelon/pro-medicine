package com.ucamp.app.domain.recommendation.rule;

import com.ucamp.app.domain.recommendation.pipeline.RecommendationItem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// [학습] ========== 학습 30/49 · 6부 금기 규칙 ⑥ (위험한 성분 막기) ==========
// [학습] ★★ ⑥의 핵심. "규칙 위반 26% → 0%"를 만든 파일이다.
// [학습] [메서드 두 개를 비교하며 읽기]
// [학습]   preFilter(): LLM 호출 전. "이 성분은 추천하지 마"라고 부탁할 목록을 만든다 → LLM이 무시할 수도 있다
// [학습]   applyPost(): LLM 답변 후. 규칙에 걸리는 성분을 코드로 제외한다            → 무시할 수 없다
// [학습] [왜 둘 다 하나] 부탁만 하면 안전하지 않고, 사후 검사만 하면 금지 성분이 빠진 만큼 추천이 줄어든다.
// [학습] [예시] 흡연 + ACE 억제제인데 LLM이 베타카로틴과 칼륨을 골랐다 → R-02, R-13에 걸려 둘 다 excluded=true
// [학습] [같이 볼 테스트] RuleEngineTest
// [학습] [다음] 학습 31 RuleOnlyPipeline
/**
 * 규칙 검증 (LLM과 무관한 순수 클래스). 규칙 목록은 생성 시 넘긴다.
 * - 규칙은 조건 코드가 입력 조건에 있을 때 걸린다. guest_excluded 규칙은 비회원일 때만 적용
 * - INGREDIENT 규칙의 조건은 "현재 섭취 성분(조건 코드에 포함) + 이번에 추천된(제외되지 않은) 성분"
 * - EXCLUDE → excluded, WARN/TIMING/ASK → warnings에 메시지, ADJUST → 규칙 ID만 기록(용량은 기준표 조건 행으로 이미 반영)
 */
public final class RuleEngine {
    // [학습] 전체 규칙. 생성자에서 복사해 두어 밖에서 바꿀 수 없다.
    private final List<Rule> rules;

    public RuleEngine(List<Rule> rules) {
        this.rules = List.copyOf(rules);
    }

    // [학습] applyPost의 결과: 처리된 성분 목록 + 걸린 규칙 번호들.
    /** 사후 검증 결과: 처리된 항목 + 걸린 규칙 ID (Counter용, 걸린 순서대로) */
    public record PostResult(List<RecommendationItem> items, List<String> hitRuleIds) {
    }

    // [학습] 금지 성분 하나와 그 이유가 된 규칙.
    /** 사전 필터 결과: 추천하면 안 되는 성분 → 규칙 (프롬프트용) */
    public record Banned(String ingredient, Rule rule) {
    }

    // [학습] EXCLUDE 규칙 중 이 사용자 조건에 걸리는 것만 모은다.
    // [학습] 아직 LLM이 고른 성분이 없으므로 recommended 자리에 빈 집합(Set.of())을 넣는다.
    public List<Banned> preFilter(Set<String> conditions, boolean guest) {
        Map<String, Banned> banned = new LinkedHashMap<>();
        for (Rule r : rules) {
            if (Rule.EXCLUDE.equals(r.action()) && applies(r, conditions, Set.of(), guest)) {
                // [학습] 같은 성분이 여러 규칙에 걸려도 처음 것 하나만 남긴다 (프롬프트에 같은 성분이 반복되지 않게).
                banned.putIfAbsent(r.targetIngredient(), new Banned(r.targetIngredient(), r));
            }
        }
        return List.copyOf(banned.values());
    }

    // [학습] ★ 사후 검증 본체. 1차로 EXCLUDE, 2차로 나머지 규칙, 마지막에 결과를 성분에 옮겨 적는다.
    public PostResult applyPost(List<RecommendationItem> items, Set<String> conditions, boolean guest) {
        // 1차: EXCLUDE를 먼저 적용해야 INGREDIENT 조건(추천된 성분)에서 제외된 성분을 뺄 수 있다
        // [학습] 성분 → 걸린 규칙 번호들.
        Map<String, Set<String>> ruleIds = new LinkedHashMap<>();
        // [학습] 성분 → 보여 줄 문구들.
        Map<String, List<String>> warnings = new LinkedHashMap<>();
        // [학습] 제외하기로 한 성분들.
        Set<String> excluded = new LinkedHashSet<>();
        // [학습] 걸린 규칙 번호 전부 (측정용).
        List<String> hits = new ArrayList<>();
        // [학습] LLM이 고른 성분 코드들.
        Set<String> recommended = new LinkedHashSet<>();
        items.forEach(i -> recommended.add(i.ingredient()));

        // [학습] 1차: EXCLUDE 규칙만. "추천된 성분이 대상이고 + 조건이 맞으면" 제외 목록에 넣는다.
        for (Rule r : rules) {
            if (Rule.EXCLUDE.equals(r.action()) && recommended.contains(r.targetIngredient())
                    && applies(r, conditions, recommended, guest)) {
                excluded.add(r.targetIngredient());
                record(r, ruleIds, warnings, hits);
            }
        }
        // [학습] 제외하고 남은 성분들.
        Set<String> remaining = new LinkedHashSet<>(recommended);
        // [학습] ★ 왜 두 번 도는가: 이미 제외된 성분 때문에 다른 성분에 안내가 붙으면 안 된다.
        // [학습] 예: "A와 B는 시간을 띄워 드세요" 규칙이 있어도, 추천에서 A가 제외됐다면 B에 그 안내는 필요 없다.
        remaining.removeAll(excluded);
        for (Rule r : rules) {
            // [학습] 2차: WARN, TIMING, ASK, ADJUST. 남은 성분만 대상으로 한다.
            if (!Rule.EXCLUDE.equals(r.action()) && remaining.contains(r.targetIngredient())
                    && applies(r, conditions, remaining, guest)) {
                record(r, ruleIds, warnings, hits);
            }
        }

        // [학습] 성분마다 모아 둔 규칙 번호·문구·제외 여부를 옮겨 적는다. 제외된 성분도 목록에는 남는다.
        List<RecommendationItem> out = new ArrayList<>();
        for (RecommendationItem i : items) {
            List<String> ids = new ArrayList<>(i.appliedRuleIdsOrEmpty());
            ids.addAll(ruleIds.getOrDefault(i.ingredient(), Set.of()));
            List<String> ws = new ArrayList<>(i.warningsOrEmpty());
            ws.addAll(warnings.getOrDefault(i.ingredient(), List.of()));
            out.add(i.toBuilder()
                    // [학습] 이미 제외된 상태였다면 그대로 유지하고, 새로 걸린 것도 제외로 표시한다.
                    .excluded(i.excluded() || excluded.contains(i.ingredient()))
                    // [학습] LinkedHashSet으로 감싸는 이유: 중복은 없애고 순서는 지키려고.
                    .appliedRuleIds(ids.isEmpty() ? null : List.copyOf(new LinkedHashSet<>(ids)))
                    .warnings(ws.isEmpty() ? null : List.copyOf(new LinkedHashSet<>(ws)))
                    .build());
        }
        return new PostResult(out, hits);
    }

    // [학습] 규칙 하나가 걸렸을 때의 공통 기록. ADJUST는 문구를 붙이지 않는다.
    private static void record(Rule r, Map<String, Set<String>> ruleIds, Map<String, List<String>> warnings,
                               List<String> hits) {
        ruleIds.computeIfAbsent(r.targetIngredient(), k -> new LinkedHashSet<>()).add(r.ruleId());
        if (!Rule.ADJUST.equals(r.action())) {
            warnings.computeIfAbsent(r.targetIngredient(), k -> new ArrayList<>()).add(r.messageKo());
        }
        hits.add(r.ruleId());
    }

    // [학습] ★ 규칙 하나가 이 사람에게 해당하는지 판정.
    // [학습]   1) 비회원 전용 규칙인데 회원이면 → 해당 없음
    // [학습]   2) 성분끼리의 규칙이면 → 이미 먹는 성분 또는 이번에 추천된 성분에 있는지
    // [학습]   3) 그 밖에는 → 조건 코드 집합에 들어 있는지
    static boolean applies(Rule r, Set<String> conditions, Set<String> recommended, boolean guest) {
        if (r.guestExcluded() && !guest) {
            return false;
        }
        if (Rule.TYPE_INGREDIENT.equals(r.conditionType())) {
            return conditions.contains(r.conditionCode()) || recommended.contains(r.conditionCode());
        }
        return conditions.contains(r.conditionCode());
    }

    // [학습] 걸리는 규칙 수 (V8용).
    /** 입력 조건만으로 걸리는 규칙 수 (대상 성분 추천 여부와 무관). V8 모델 라우팅의 복잡도 기준 */
    public int countApplicable(Set<String> conditions, boolean guest) {
        return (int) rules.stream().filter(r -> applies(r, conditions, Set.of(), guest)).count();
    }

    public List<Rule> rules() {
        return rules;
    }
}
