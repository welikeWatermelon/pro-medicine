package com.ucamp.app.domain.recommendation.pipeline;

import com.ucamp.app.domain.recommendation.rule.ConditionCodeResolver;
import com.ucamp.app.domain.recommendation.rule.Rule;
import com.ucamp.app.domain.recommendation.rule.RuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// [학습] ========== 학습 31/49 · 7부 비상 경로와 저장 ==========
// [학습] [역할] LLM을 쓸 수 없을 때의 비상 추천. 규칙 테이블만 보고 성분을 고른다. RecommendationService(학습 02)의 execute()가 부른다.
// [학습] [정상 경로와의 차이] ③④(LLM 호출과 검증)가 없다. ⑤ 용량과 ⑥ 금기는 똑같이 거친다.
// [학습] [한계] 규칙에 있는 성분만 추천하므로 결과가 적거나 비어 있을 수 있다.
// [학습] [다음] 학습 32 RecommendationStore
/**
 * 규칙 기반 폴백. LLM 없이 조건 코드에 걸리는 ADJUST 규칙과 R-05·R-06의 대상 성분만 추천한다.
 * R-23처럼 "확인"을 위한 ASK 규칙은 추천이 아니라 경고로만 쓴다. 규칙으로 설명할 수 없는 성분은 넣지 않는다.
 * 용량은 기준표로 계산하고 사후 규칙 검증을 적용한다. 결과는 fallback = true, model = RULE_ONLY.
 */
@Component
@RequiredArgsConstructor
public class RuleOnlyPipeline implements RecommendationPipeline {
    // [학습] 파이프라인 이름이자, 저장할 때 모델 이름 자리에 들어가는 표시.
    public static final String VERSION = "RULE_ONLY";
    // [학습] 사용자에게 "지금은 기본 안내입니다"라고 알리는 문구.
    public static final String NOTICE = "AI 맞춤 추천을 잠시 사용할 수 없어 기본 안내를 보여드려요";
    // [학습] 추천 근거로 쓸 수 있는 규칙 번호. R-05(비건 → 비타민 B12), R-06(햇빛 부족 → 비타민 D)
    /** ADJUST 외에 추천으로 쓰는 규칙 (measurement.md mustInclude 정의와 같다) */
    static final Set<String> RECOMMEND_RULE_IDS = Set.of("R-05", "R-06");

    private final RuleService ruleService;
    private final ConditionCodeResolver conditionCodeResolver;
    private final PostProcessSteps postProcessSteps;

    @Override
    public String version() {
        return VERSION;
    }

    // [학습] 규칙으로 성분 고르기 → 용량 → 금기 → 결과.
    @Override
    public RecommendationResult run(RecommendationInput input) {
        Set<String> conditions = conditionCodeResolver.resolve(input);
        // [학습] 고른 성분 → 근거가 된 규칙.
        Map<String, Rule> picked = new LinkedHashMap<>();
        for (Rule r : ruleService.engine().rules()) {
            // [학습] ADJUST 규칙(예: 흡연자는 비타민 C가 더 필요)이거나 위의 두 규칙일 때만 추천 근거로 본다.
            boolean recommendRule = Rule.ADJUST.equals(r.action()) || RECOMMEND_RULE_IDS.contains(r.ruleId());
            if (recommendRule && conditions.contains(r.conditionCode()) && (!r.guestExcluded() || input.isGuest())) {
                picked.putIfAbsent(r.targetIngredient(), r);
            }
        }
        List<RecommendationItem> items = new ArrayList<>();
        int order = 1;
        for (Rule r : picked.values()) {
            items.add(RecommendationItem.builder()
                    .ingredient(r.targetIngredient())
                    // [학습] LLM이 없으므로 규칙의 문구를 추천 이유로 쓴다.
                    .reason(r.messageKo())
                    .sortOrder(order++)
                    .build());
        }
        // [학습] 안쪽 applyDoses(⑤)가 먼저, 바깥 applyRules(⑥)가 나중에 실행된다. 정상 경로와 같은 순서다.
        List<RecommendationItem> checked = postProcessSteps.applyRules(VERSION, input,
                postProcessSteps.applyDoses(VERSION, input, items));
        return RecommendationResult.builder()
                .pipelineVersion(VERSION)
                .promptVersion("-")
                .model(VERSION)
                .parseSuccess(true)
                .items(checked)
                .summary(NOTICE)
                .llmCallLogIds(List.of())
                .fallback(true)
                .build();
    }
}
