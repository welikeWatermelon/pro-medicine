package com.ucamp.app.domain.recommendation.pipeline;

import tools.jackson.databind.JsonNode;
import com.ucamp.app.domain.health.entity.IngredientCode;
import com.ucamp.app.domain.recommendation.cache.CachedLlmOutput;
import com.ucamp.app.domain.recommendation.rule.RuleEngine;
import com.ucamp.app.global.metrics.StageTimer;
import com.ucamp.app.infra.llm.LlmRequest;
import com.ucamp.app.infra.llm.LlmResponse;
import com.ucamp.app.infra.llm.log.LlmCallLog;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

// [학습] ========== 학습 04/49 · 1부 큰 틀 (메서드 안쪽은 건너뛰고 "무엇을 어떤 순서로 부르나"만 보기) ==========
// [학습] ★★★ 01 성분 추천에서 가장 중요한 파일. 그림의 ③ ④ ⑤ ⑥이 전부 여기서 순서대로 불린다.
// [학습] [핵심 생각] LLM은 "어떤 성분이 왜 필요한가"만 답하고, 형식 검사·용량·금기는 서버 코드가 한다.
// [학습] [읽는 법]
// [학습]   1) run()         : 전체 순서 (먼저 이것만)
// [학습]   2) callLlm()     : ③ LLM 호출 → ④ 검증 → 실패하면 1회 재요청
// [학습]   3) postProcess() : ⑤ 용량 → ⑥ 금기
// [학습]   4) 나머지는 위 세 메서드를 돕는 부품
// [학습] [왜 abstract인가] V4·V6·V7·V8은 흐름이 같고 켜는 기능만 다르다. 흐름은 여기 한 번만 쓰고, 다른 점은 Options로 받는다.
// [학습] [다음] 학습 05 V4Pipeline
/**
 * V1부터의 공통 흐름: 구조화 출력(JSON 스키마 강제) → 검증 → 실패 시 이유를 붙여 1회 재요청 → 후처리.
 * 버전별 차이는 Options(프롬프트 + 기능 목록)로만 둔다. 각 버전 클래스는 Options 하나만 정한다.
 * - 첫 호출 검증 실패: 그 로그 행 outcome = VALIDATION_FAIL, 재요청은 call_tag = RECOMMEND_REPAIR
 * - 재요청도 실패: 재요청 로그 행 outcome = PARSE_FAIL, 결과 parseSuccess = false (빈 결과)
 * - v4 프롬프트는 요약·성분 수 품질도 검사한다 (RecommendationQualityCheck, 재요청 뒤 남으면 고정 문구·그대로 저장)
 */
public abstract class StructuredPipeline implements RecommendationPipeline {

    // [학습] 프롬프트 묶음 정보. dir은 폴더 이름(prompts/v4), version은 "이 결과가 어떤 프롬프트로 나왔나"를 기록하는 이름표(v4.4).
    /** 프롬프트 폴더(src/main/resources/prompts/{dir})와 기록용 프롬프트 버전 */
    protected record Prompt(String dir, String version) {
        static final Prompt V4 = new Prompt("v4", "v4.4");
    }

    // [학습] 켜고 끌 수 있는 기능 스위치. V4는 DOSE_CALC, RULE_POST, BANNED_LIST 세 개를 켠다.
    // [학습] RESULT_CACHE, PROMPT_CACHE, MODEL_ROUTING은 비용 절약용이고 V4에서는 꺼져 있다. 처음 읽을 때는 관련된 if를 건너뛰어도 된다.
    /** 버전마다 켜는 기능 */
    protected enum Feature {
        /** 용량을 기준표로 계산 (V2~). 꺼져 있으면 LLM이 amount·unit을 채운다 (V1) */
        DOSE_CALC,
        /** 사후 규칙 검증 (V3~) */
        RULE_POST,
        /** 금지 성분 목록을 사용자 메시지 뒤에 넣음 (V4~) */
        BANNED_LIST,
        /** LLM 출력 결과 캐시 (V6) */
        RESULT_CACHE,
        /** prompt_cache_key로 고정 부분 캐싱 (V7~) */
        PROMPT_CACHE,
        /** 입력 복잡도로 모델 선택 (V8) */
        MODEL_ROUTING
    }

    // [학습] 버전 하나의 설정표: 버전 이름 + 쓸 프롬프트 + 켠 기능 목록.
    protected record Options(String version, Prompt prompt, Set<Feature> features) {
        // [학습] 기능을 쉼표로 나열해 넘길 수 있게 해 주는 편의 생성자. 받은 목록을 Set으로 바꾼다.
        protected Options(String version, Prompt prompt, Feature... features) {
            this(version, prompt, features.length == 0 ? EnumSet.noneOf(Feature.class) : EnumSet.copyOf(List.of(features)));
        }

        // [학습] 이 기능이 켜져 있는지.
        boolean has(Feature feature) {
            return features.contains(feature);
        }

        // [학습] 용량을 LLM이 쓰게 할지. 서버 계산(DOSE_CALC)이 꺼져 있을 때만 true다(옛 V1 방식). V4에서는 항상 false.
        // [학습] 이 값이 false라서 LLM에게 주는 스키마에 용량 칸이 아예 없다.
        boolean llmDose() {
            return !has(Feature.DOSE_CALC);
        }
    }

    // [학습] 파이프라인이 쓰는 도구 묶음 (LLM 클라이언트, 검증기, 규칙 서비스 등). PipelineDeps(학습 06)
    protected final PipelineDeps deps;
    // [학습] 이 버전의 설정표. 자식 클래스가 생성자에서 정해 준다.
    private final Options options;

    // [학습] 자식 클래스(V4Pipeline 등)가 super(...)로 부르는 생성자.
    protected StructuredPipeline(PipelineDeps deps, Options options) {
        this.deps = deps;
        this.options = options;
    }

    // [학습] 버전 이름. PipelineRegistry(학습 03)가 이 값으로 파이프라인을 등록한다.
    @Override
    public String version() {
        return options.version();
    }

    // [학습] LLM 단계까지만 끝난 중간 결과. 아직 용량도 금기 처리도 없다.
    // [학습] - parseSuccess : 형식 검증을 통과했나
    // [학습] - items        : LLM이 고른 성분들
    // [학습] - summary      : 전체 요약 문장
    // [학습] - model        : 답한 모델 이름
    // [학습] - logIds       : LLM 호출 기록 번호 (재요청했으면 2개)
    // [학습] - failureReason: 실패했을 때의 이유 코드
    /** LLM 단계 결과: 후처리 전 항목, 요약, 모델, 호출 로그 ID */
    private record LlmPart(boolean parseSuccess, List<RecommendationItem> items, String summary, String model,
                           List<Long> logIds, String failureReason) {
    }

    // [학습] ★ 전체 흐름. V4 기준으로 캐시 코드를 빼면 딱 세 줄이다.
    // [학습]   part  = callLlm(input, model)            // ③ ④
    // [학습]   items = postProcess(input, part.items()) // ⑤ ⑥
    // [학습]   return 결과
    @Override
    public RecommendationResult run(RecommendationInput input) {
        String model = chooseModel(input);
        // [학습] (V4에서는 건너뛰는 부분) 캐시 기능이 꺼져 있으면 cacheKey는 null이고, 아래 캐시 관련 줄은 아무 일도 하지 않는다.
        String cacheKey = options.has(Feature.RESULT_CACHE)
                ? deps.getCacheKeyFactory().key(input, version(), promptVersion(input), model) : null;

        Optional<LlmPart> cached = cacheKey == null ? Optional.empty() : fromCache(cacheKey);
        // [학습] 캐시에 없으면 LLM을 부른다. V4는 항상 여기서 callLlm()이 실행된다.
        LlmPart part = cached.orElseGet(() -> callLlm(input, model));
        if (cacheKey != null && cached.isEmpty() && part.parseSuccess()) {
            deps.getResultCacheService().put(cacheKey, toCache(part));
        }
        // [학습] 재요청까지 했는데도 형식이 틀렸다. 성분이 빈 실패 결과를 돌려주고 ⑤ ⑥은 하지 않는다. 깨진 답을 고쳐 쓰지 않는다.
        if (!part.parseSuccess()) {
            return RecommendationResult.parseFailure(version(), promptVersion(input), part.model(),
                    part.logIds(), part.failureReason());
        }
        // [학습] 성공. items(postProcess(...)) 부분에서 ⑤ 용량 계산과 ⑥ 금기 규칙이 적용된다.
        return RecommendationResult.builder()
                .pipelineVersion(version()).promptVersion(promptVersion(input)).model(part.model())
                .llmCallLogIds(part.logIds()).cacheHit(cached.isPresent())
                .parseSuccess(true).items(postProcess(input, part.items())).summary(part.summary())
                .build();
    }

    // [학습] 기록용 이름표 만들기. 같은 프롬프트라도 어디서 온 요청인지 구분한다.
    // [학습]   설문 → "v4.4", 맞춤 질문 → "v4.4-p", 증상 대화 → "v4.4-c"
    /**
     * 기록용 프롬프트 버전. V2 정밀 추천(맞춤 질문 답 포함)은 뒤에 -p, V4 대화창 트랙 2는 -c를 붙여 구분한다 (예: v4.3-p, v4.3-c).
     * 결과 캐시 키에도 들어가므로 같은 입력이어도 V1·V2·V4 결과가 섞이지 않는다
     */
    private String promptVersion(RecommendationInput input) {
        if (input.isChat()) {
            return options.prompt().version() + "-c";
        }
        return input.isPersonalized() ? options.prompt().version() + "-p" : options.prompt().version();
    }

    // [학습] 사용할 LLM 모델 이름. V4는 항상 설정(llm.model)의 모델 하나를 쓴다.
    private String chooseModel(RecommendationInput input) {
        return options.has(Feature.MODEL_ROUTING)
                ? deps.getModelRouter().route(input) : deps.getLlmProperties().getModel();
    }

    // [학습] ★ ⑤ → ⑥. LLM이 고른 목록을 서버가 마무리하는 곳. 여기서부터 LLM은 관여하지 않는다.
    // [학습] result를 계속 덮어쓰므로 앞 단계의 결과가 다음 단계의 입력이 된다.
    private List<RecommendationItem> postProcess(RecommendationInput input, List<RecommendationItem> items) {
        List<RecommendationItem> result = items;
        // [학습] ⑤ 각 성분에 하루 용량을 채운다. DoseCalculator(학습 27)
        if (options.has(Feature.DOSE_CALC)) {
            result = deps.getPostProcessSteps().applyDoses(version(), input, result);
        }
        // [학습] ⑥ 금기 성분에 excluded=true를 표시하고 경고 문구를 붙인다. RuleEngine(학습 30)
        if (options.has(Feature.RULE_POST)) {
            result = deps.getPostProcessSteps().applyRules(version(), input, result);
        }
        return result;
    }

    // ---------- LLM 호출 ----------

    // [학습] ★ ③ 성분 고르기 + ④ 출력 검증. 위에서부터 이렇게 나뉜다.
    // [학습]   (가) 프롬프트 만들기 → (나) 첫 호출과 검증 → (다) 틀렸으면 이유를 붙여 재요청 → (라) 그래도 틀리면 실패
    // [학습] 검증 때문에 다시 묻는 것은 한 번뿐이다. 무한히 되묻지 않는 것이 중요하다 (시간과 비용).
    /**
     * 형식 오류(강한 오류)와 품질 오류(약한 오류, v4 프롬프트만: RecommendationQualityCheck)를 함께 모아 1회 재요청한다.
     * 재요청 뒤에 약한 오류만 남으면 실패로 보지 않는다 (요약은 고정 문구, 성분 0개는 그대로).
     * 재요청이 형식 오류면 약한 오류만 있던 첫 응답을 같은 방식으로 고쳐 쓴다
     */
    private LlmPart callLlm(RecommendationInput input, String model) {
        // [학습] (가) system 프롬프트: LLM의 역할과 규칙. 모든 사용자에게 똑같다. 원문은 resources/prompts/v4/system.txt (꼭 열어 볼 것).
        // [학습] {{ingredients}} 자리에 쓸 수 있는 성분 코드 목록이 들어간다.
        String system = deps.getPromptTemplates().render(options.prompt().dir() + "/system.txt",
                Map.of("ingredients", ingredientList()));
        // [학습] 준비 단계: 이 사용자에게 금지된 성분을 LLM을 부르기 전에 규칙으로 찾는다.
        // [학습] 예: 흡연자 → 베타카로틴, ACE 억제제 복용 → 칼륨
        List<RuleEngine.Banned> banned = options.has(Feature.BANNED_LIST)
                ? deps.getStageTimer().record(StageTimer.RULE_PRE, version(), () -> deps.getRuleService().preFilter(input))
                : List.of();
        // [학습] 위 목록에서 성분 코드만 뽑은 것. 뒤의 품질 검사에서 "요약에 금지 성분을 언급했나"를 볼 때 쓴다.
        List<String> bannedCodes = banned.stream().map(RuleEngine.Banned::ingredient).toList();
        // [학습] user 메시지: 이 사용자의 정보 + 금지 목록. 사람마다 달라지는 부분이다.
        String user = userMessage(input, banned);

        // [학습] LLM을 부를 때마다 기록 번호를 모은다.
        List<Long> logIds = new ArrayList<>();
        // [학습] (나) 첫 번째 LLM 호출.
        LlmResponse first = call(input, system, user, model, LlmRequest.TAG_RECOMMEND);
        logIds.add(first.callLogId());
        // [학습] 강한 오류(형식): 모르는 성분 코드, 중복 등. 비어 있으면 통과. RecommendationOutputValidator(학습 19)
        List<String> errors = validate(first);
        // [학습] 약한 오류(품질): 요약이 너무 길다 등. 형식이 맞을 때만 검사하고, 형식이 틀렸으면 null로 둔다. RecommendationQualityCheck(학습 20)
        RecommendationQualityCheck.Result firstQuality = errors.isEmpty() ? quality(first, bannedCodes) : null;
        // [학습] 둘 다 통과하면 바로 끝.
        if (errors.isEmpty() && firstQuality.ok()) {
            return parsed(first, logIds, firstQuality);
        }
        // [학습] 첫 호출 기록에 "검증 실패"라고 남긴다. 나중에 형식 실패율을 셀 때 쓴다.
        deps.getLlmCallLogService().markOutcome(first.callLogId(), LlmCallLog.VALIDATION_FAIL);
        // [학습] (다) 재요청 준비. 틀린 이유를 전부 모은다.
        List<String> repairErrors = new ArrayList<>(errors);
        if (firstQuality != null) {
            repairErrors.addAll(firstQuality.all());
        }
        // [학습] 원래 메시지 뒤에 "이전 응답이 아래 이유로 검증에 실패했다" + 이유 목록을 붙인다.
        // [학습] 무엇이 틀렸는지 알려 줘야 고칠 가능성이 크다. 원문은 prompts/common/repair.txt
        String repairUser = user + "\n\n" + deps.getPromptTemplates().render("common/repair.txt",
                Map.of("errors", PromptTemplates.bulletList(repairErrors)));
        // [학습] 두 번째이자 마지막 호출.
        LlmResponse repair = call(input, system, repairUser, model, LlmRequest.TAG_RECOMMEND_REPAIR);
        logIds.add(repair.callLogId());
        // [학습] 형식만 맞으면 받아들인다. 요약에 품질 오류가 남아 있으면 parsed()가 요약만 고정 문구로 바꾼다.
        if (validate(repair).isEmpty()) {
            return parsed(repair, logIds, quality(repair, bannedCodes));
        }
        // [학습] 재요청도 형식이 틀렸다.
        deps.getLlmCallLogService().markOutcome(repair.callLogId(), LlmCallLog.PARSE_FAIL);
        // [학습] 첫 답은 형식이 맞았고 품질만 아쉬웠던 경우다. 망가진 두 번째 답 대신 첫 답을 살려 쓴다.
        if (firstQuality != null) {
            return parsed(first, logIds, firstQuality);
        }
        // [학습] (라) 두 번 다 형식이 틀렸다. 실패로 끝낸다.
        return new LlmPart(false, List.of(), null, repair.model(), logIds, "VALIDATION_FAIL_AFTER_REPAIR");
    }

    // [학습] 품질 검사 호출. v4 프롬프트를 쓰는 버전만 검사한다 (그 기준이 v4 프롬프트에만 적혀 있어서).
    // 요약·성분 수 같은 품질 기준은 v4 프롬프트(V4·V6·V7·V8)에만 적혀 있어서 그 버전만 검사한다
    private RecommendationQualityCheck.Result quality(LlmResponse response, List<String> bannedCodes) {
        if (!Prompt.V4.equals(options.prompt())) {
            return new RecommendationQualityCheck.Result(List.of(), List.of());
        }
        return RecommendationQualityCheck.check(response.output(), bannedCodes);
    }

    // [학습] user 메시지 조립: 사용자 정보(InputFormatter(학습 12)가 만든 글) + (있으면) 추천 금지 목록.
    /** 사용자 입력. 금지 목록은 사용자마다 달라서 고정 부분(시스템 프롬프트) 뒤인 여기에 붙인다 (프롬프트 캐싱) */
    private String userMessage(RecommendationInput input, List<RuleEngine.Banned> banned) {
        String user = deps.getPromptTemplates().render(options.prompt().dir() + "/user.txt",
                Map.of("input", deps.getInputFormatter().format(input)));
        if (banned.isEmpty()) {
            return user;
        }
        // [학습] "- POTASSIUM: 혈압약(ACE 억제제) 복용 중 칼륨 보충은 전문가와 상담하세요"처럼 성분과 이유를 한 줄씩 만든다.
        String list = PromptTemplates.bulletList(banned.stream()
                .map(b -> b.ingredient() + ": " + b.rule().messageKo()).toList());
        return user + "\n\n" + deps.getPromptTemplates().render("v4/banned.txt", Map.of("banned", list));
    }

    // [학습] LLM을 한 번 부른다. 요청 객체를 만들고 → 출력 스키마를 붙이고 → 시간을 재며 호출한다.
    // [학습] tag는 기록용 구분: 첫 호출 RECOMMEND, 재요청 RECOMMEND_REPAIR
    private LlmResponse call(RecommendationInput input, String system, String user, String model, String tag) {
        LlmRequest request = PipelineRequests.recommend(input, version(), promptVersion(input), model,
                        system, user, deps.getLlmProperties().getMaxTokens(), tag)
                // [학습] ★ "이 모양의 JSON으로만 답하라"는 틀을 API에 넘긴다. RecommendationOutputSchema(학습 14)
                .outputSchema(RecommendationOutputSchema.schema(options.llmDose()))
                .promptCache(options.has(Feature.PROMPT_CACHE))
                .build();
        return deps.getStageTimer().record(StageTimer.LLM, version(), () -> deps.getLlmClient().call(request));
    }

    // [학습] ④ 형식 검증. 틀린 이유 문장들을 돌려주고, 빈 목록이면 통과라는 뜻이다.
    private List<String> validate(LlmResponse response) {
        return deps.getStageTimer().record(StageTimer.PARSE, version(),
                () -> deps.getValidator().validate(response.output(), options.llmDose()));
    }

    // [학습] 검증을 통과한 JSON을 자바 객체로 바꾼다. 요약에 문제가 남아 있으면 안전한 고정 문구로 바꿔 넣는다.
    // 재요청 뒤에도 요약에 약한 오류가 남으면 서버가 자르지 않고 고정 문구로 바꾼다
    private LlmPart parsed(LlmResponse response, List<Long> logIds, RecommendationQualityCheck.Result quality) {
        JsonNode output = response.output();
        String summary = quality.summaryErrors().isEmpty()
                ? output.path("summary").asString(null) : RecommendationQualityCheck.FALLBACK_SUMMARY;
        return new LlmPart(true, toItems(output), summary, response.model(), logIds, null);
    }

    // [학습] JSON의 recommendations 배열 → RecommendationItem 목록. priority 순서로 정렬한다.
    // [학습] V4에서 이때 채워지는 값은 성분 코드, 이유, 순서뿐이다. 용량은 아직 null이다.
    private List<RecommendationItem> toItems(JsonNode output) {
        List<RecommendationItem> items = new ArrayList<>();
        for (JsonNode r : output.get("recommendations")) {
            BigDecimal amount = null;
            String unit = null;
            if (options.llmDose() && r.hasNonNull("amount")) {
                amount = r.get("amount").decimalValue();
                unit = r.path("unit").asString(null);
            }
            items.add(RecommendationItem.builder()
                    .ingredient(r.get("ingredient").asString())
                    .reason(r.get("reason").asString())
                    .sortOrder(r.get("priority").asInt())
                    .amount(amount)
                    .unit(unit)
                    .build());
        }
        items.sort(Comparator.comparingInt(RecommendationItem::sortOrder));
        return items;
    }

    // [학습] 프롬프트에 넣을 성분 목록 글. IngredientCode enum에서 만들기 때문에 enum에 성분을 추가하면 프롬프트도 자동으로 바뀐다.
    private static String ingredientList() {
        return PromptTemplates.bulletList(Arrays.stream(IngredientCode.values())
                .map(c -> c.name() + ": " + c.getNameKo() + ", " + c.getUnit()).toList());
    }

    // ---------- 결과 캐시 (V6) ----------

    // [학습] 여기부터 아래는 결과 캐시(V6)용이다. V4에서는 쓰이지 않으므로 지금은 읽지 않아도 된다.
    private Optional<LlmPart> fromCache(String cacheKey) {
        Optional<CachedLlmOutput> cached = deps.getStageTimer().record(StageTimer.CACHE, version(),
                () -> deps.getResultCacheService().get(cacheKey));
        return cached.map(StructuredPipeline::fromCache);
    }

    private static LlmPart fromCache(CachedLlmOutput cached) {
        List<RecommendationItem> items = cached.items().stream()
                .map(i -> RecommendationItem.builder().ingredient(i.ingredient()).reason(i.reason())
                        .sortOrder(i.priority()).build())
                .sorted(Comparator.comparingInt(RecommendationItem::sortOrder))
                .toList();
        return new LlmPart(true, items, cached.summary(), cached.model(), List.of(), null);
    }

    private static CachedLlmOutput toCache(LlmPart part) {
        return new CachedLlmOutput(part.items().stream()
                .map(i -> new CachedLlmOutput.Item(i.ingredient(), i.reason(), i.sortOrder())).toList(),
                part.summary(), part.model());
    }
}
