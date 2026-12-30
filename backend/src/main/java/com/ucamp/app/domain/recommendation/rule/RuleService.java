package com.ucamp.app.domain.recommendation.rule;

import com.ucamp.app.domain.recommendation.cache.Sha256;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationItem;
import com.ucamp.app.domain.recommendation.repository.RecommendationRuleRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

// [학습] ========== 학습 29/49 · 6부 금기 규칙 ⑥ (위험한 성분 막기) ==========
// [학습] [역할] 규칙 엔진의 창구. DB 규칙을 메모리에 올려 두고, 조건 코드를 만들어 RuleEngine에 넘긴다.
// [학습] [비슷한 구조] 용량 쪽의 DoseService + StandardsCache가 하는 일을 규칙 쪽에서는 이 클래스 하나가 한다.
// [학습] [다음] 학습 30 RuleEngine
/**
 * 규칙 테이블 메모리 캐시 + RuleEngine 호출 + 규칙 적중 Counter(recommendation.rule.hit {rule_id, phase}).
 * 로그에는 질환·약 원문 대신 규칙 ID만 남긴다. 규칙 변경은 재시작 또는 reload()로 반영한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RuleService {
    // [학습] 규칙이 걸린 횟수를 세는 측정 이름.
    public static final String HIT_METRIC = "recommendation.rule.hit";

    // [학습] 규칙 테이블을 읽는 리포지토리.
    private final RecommendationRuleRepository repository;
    // [학습] 사용자 정보 → 조건 코드.
    private final ConditionCodeResolver conditionCodeResolver;
    // [학습] 횟수 측정 도구.
    private final MeterRegistry meterRegistry;
    // [학습] 지금 쓰는 규칙 엔진과 규칙 내용의 해시.
    private volatile Snapshot snapshot;

    private record Snapshot(RuleEngine engine, String version) {
    }

    // [학습] 앱이 켜지면 규칙을 미리 읽는다.
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        reload();
    }

    // [학습] active=true인 규칙만 번호 순서로 읽어 새 RuleEngine을 만든다.
    @Transactional(readOnly = true)
    public synchronized void reload() {
        List<Rule> rules = repository.findByActiveTrueOrderByRuleIdAsc().stream().map(Rule::from).toList();
        snapshot = new Snapshot(new RuleEngine(rules), Sha256.shortHex(rules.toString()));
        log.info("recommendation_rules loaded: {} rules, version {}", rules.size(), snapshot.version());
    }

    // [학습] LLM을 부르기 "전": 금지 성분 목록 만들기. 결과는 프롬프트에 들어간다.
    public List<RuleEngine.Banned> preFilter(RecommendationInput input) {
        List<RuleEngine.Banned> banned = engine().preFilter(conditionCodeResolver.resolve(input), input.isGuest());
        banned.forEach(b -> count(b.rule().ruleId(), "pre"));
        return banned;
    }

    // [학습] LLM이 답한 "후": 성분 목록에 규칙 적용. PostProcessSteps(학습 22)가 부른다.
    public List<RecommendationItem> applyPost(RecommendationInput input, List<RecommendationItem> items) {
        RuleEngine.PostResult result = engine().applyPost(items, conditionCodeResolver.resolve(input), input.isGuest());
        result.hitRuleIds().forEach(id -> count(id, "post"));
        return result.items();
    }

    // [학습] 걸리는 규칙 수. V8의 모델 고르기에 쓴다.
    public int countApplicable(RecommendationInput input) {
        return engine().countApplicable(conditionCodeResolver.resolve(input), input.isGuest());
    }

    // [학습] 규칙 엔진 자체를 꺼낸다. 비상 경로와 질문 흐름에서 규칙 목록을 볼 때 쓴다.
    public RuleEngine engine() {
        return current().engine();
    }

    // [학습] 규칙 내용의 해시 (결과 캐시 무효화용).
    public String dataVersion() {
        return current().version();
    }

    // [학습] 규칙 번호와 시점(pre: 호출 전, post: 호출 후)별로 횟수를 센다.
    private void count(String ruleId, String phase) {
        meterRegistry.counter(HIT_METRIC, "rule_id", ruleId, "phase", phase).increment();
    }

    // [학습] 아직 안 읽었으면 지금 읽는다.
    private Snapshot current() {
        Snapshot s = snapshot;
        if (s == null) {
            reload();
            s = snapshot;
        }
        return s;
    }
}
