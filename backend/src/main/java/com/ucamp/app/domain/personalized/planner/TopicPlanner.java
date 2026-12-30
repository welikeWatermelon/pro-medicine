package com.ucamp.app.domain.personalized.planner;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

// [학습] ========== 학습 41/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] ★★ ① 주제 정하기의 핵심. "다음에 무엇을 물을까"를 LLM이 아니라 이 코드가 정한다.
// [학습] [왜 서버가 정하나] LLM에게 맡기면 같은 것을 또 묻거나, 중요한 약 질문을 빠뜨리거나, 끝없이 물을 수 있다.
// [학습] [next()의 판단 순서]
// [학습]   1) 첫 질문이면              → 불편한 점
// [학습]   2) 이미 7개 물었으면        → 끝
// [학습]   3) 방금 답이 CONCERN이고 깊이가 남았으면 → 같은 주제를 한 단계 더
// [학습]   4) 이미 5개 물었으면        → 끝
// [학습]   5) 아직 안 물은 첫 번째 주제 → 없으면 끝
// [학습] [예시] 고혈압 약(에날라프릴)을 먹는 흡연자
// [학습]   1번 불편한 점 → "쉽게 피곤해요"
// [학습]   2번 복용 약(에날라프릴) → NORMAL 답이라 다음 주제로
// [학습]   3번 "쉽게 피곤해요" 1단계 → "거의 매일"(CONCERN)
// [학습]   4번 "쉽게 피곤해요" 2단계 → 최대 깊이라 다음 주제로
// [학습]   5번 고혈압 → 5개를 채웠고 깊이 1짜리 주제라 끝. 흡연은 묻지 않는다
// [학습] [같이 볼 테스트] TopicPlannerTest
// [학습] [다음] 학습 42 PersonalizedQuestionGenerator
/**
 * 서버 주제 계획 (설계 5장). LLM을 부르지 않는 순수 계산이라 같은 프로필·같은 답이면 항상 같은 다음 주제가 나온다.
 * 회차에 저장된 질문 기록(history)만으로 다시 계산하므로 상태를 따로 들고 있지 않는다.
 *
 * <pre>
 * 순서: CONCERN_OPEN → MED:* (규칙 있는 계열 먼저) → CONCERN:* (고른 순서) → CONDITION:* → LIFESTYLE:*
 * 고른 답에 CONCERN이 있고 깊이가 남았으면 같은 주제 depth+1, 아니면 다음 주제
 * 새 주제는 asked < 5, 같은 주제 깊이 질문은 asked < 7일 때만. 못 맞추면 끝(READY)
 * </pre>
 * 고정 질문(임신·수유)은 계획 밖이며 history에 넣지 않는다.
 */
public class TopicPlanner {
    // [학습] 새 주제를 시작할 수 있는 한도. 5개를 물었으면 새 주제는 꺼내지 않는다.
    public static final int BASE_QUESTIONS = 5;
    // [학습] 이어 묻기까지 포함한 최대 질문 수.
    public static final int MAX_QUESTIONS = 7;
    /** 불편한 점에서 이어서 물을 선택지 수 (MULTI 최대 선택 수와 같다) */
    public static final int MAX_CONCERN_TOPICS = 2;

    // [학습] 주제를 정하는 데 필요한 사용자 정보만 모은 작은 상자.
    // [학습] - medications     : 복용 약
    // [학습] - ruledDrugClasses: 규칙이 있는 약 계열 (먼저 묻는다)
    // [학습] - conditions      : 질환
    // [학습] - 나머지          : 생활습관 코드
    /** 주제 계획에 쓰는 프로필 값 (설문 value_code 그대로) */
    public record Profile(List<Medication> medications, Set<String> ruledDrugClasses, List<String> conditions,
                          String smoking, String drinking, String caffeine, String dietType, String sunExposure) {
        // [학습] record의 간단 생성자. 들어온 값이 null이면 빈 목록으로 바꿔 둔다.
        public Profile {
            medications = medications == null ? List.of() : medications;
            ruledDrugClasses = ruledDrugClasses == null ? Set.of() : ruledDrugClasses;
            conditions = conditions == null ? List.of() : conditions;
        }
    }

    // [학습] 주제 정하기용 약 정보. RecommendationInput.Medication과 이름이 같지만 다른 타입이다.
    /** drugClass가 없으면 약 마스터에 없는 약 (이름만) */
    public record Medication(String drugClass, String name) {
    }

    // [학습] 이미 물은 질문 하나: 주제 코드, 깊이, 고른 답들.
    /** 이미 낸 LLM 질문 하나와 고른 답 (selected는 사용자가 고른 순서) */
    public record AskedTurn(String topicCode, int depth, List<SelectedOption> selected) {
    }

    // [학습] 고른 답 하나: 글자와 상태 태그.
    public record SelectedOption(String label, OptionKind kind) {
    }

    // [학습] 결정 결과: 다음 주제와 깊이.
    /** 다음에 낼 질문의 주제와 깊이 */
    public record Next(Topic topic, int depth) {
    }

    // [학습] ★ 다음 질문 정하기. 빈 값이면 질문 끝이라는 뜻이다. history는 지금까지 묻고 답한 기록.
    /** 다음 질문. 비어 있으면 끝 (READY) */
    public Optional<Next> next(Profile profile, List<AskedTurn> history) {
        // [학습] 지금까지 물은 개수.
        int asked = history.size();
        // [학습] 1) 첫 질문은 항상 불편한 점.
        if (asked == 0) {
            return Optional.of(new Next(Topic.CONCERN_OPEN, 1));
        }
        // [학습] 2) 최대 개수에 닿았으면 끝.
        if (asked >= MAX_QUESTIONS) {
            return Optional.empty();
        }
        // [학습] 이 사람에게 물을 수 있는 주제 전체 (우선순위 순서).
        Map<String, Topic> topics = topics(profile, history);
        // [학습] 가장 최근 질문.
        AskedTurn last = history.get(asked - 1);
        Topic current = topics.get(last.topicCode());
        // [학습] 그 답 중에 CONCERN이 하나라도 있는지.
        boolean concern = last.selected().stream().anyMatch(s -> s.kind() == OptionKind.CONCERN);
        // [학습] 3) 이어 묻기. 예: 깊이 1 → 2. 이 검사가 4)보다 앞에 있어서, 5개를 넘겨도 이어 묻기는 할 수 있다.
        if (current != null && concern && last.depth() < current.maxDepth()) {
            return Optional.of(new Next(current, last.depth() + 1));
        }
        // [학습] 4) 새 주제는 5개까지만.
        if (asked >= BASE_QUESTIONS) {
            return Optional.empty();
        }
        // [학습] 5) 이미 시작한 주제 코드들. 이것을 빼고 첫 번째를 고른다.
        Set<String> started = new HashSet<>();
        history.forEach(t -> started.add(t.topicCode()));
        return topics.values().stream()
                .filter(t -> !started.contains(t.code()))
                .findFirst()
                .map(t -> new Next(t, 1));
    }

    // [학습] 주제 전체 목록. 추천 입력을 만들 때 주제의 한글 이름을 찾는 데도 쓴다.
    /** 이 프로필·답 기준의 전체 주제 목록 (순서대로, 같은 코드는 한 번만) */
    public List<Topic> plan(Profile profile, List<AskedTurn> history) {
        return List.copyOf(topics(profile, history).values());
    }

    // [학습] ★ 우선순위가 정해지는 곳. 추가하는 순서가 곧 묻는 순서다: 불편한 점 → 약 → 고른 고민 → 질환 → 생활습관
    // [학습] LinkedHashMap은 넣은 순서를 기억한다.
    private static Map<String, Topic> topics(Profile profile, List<AskedTurn> history) {
        Map<String, Topic> topics = new LinkedHashMap<>();
        add(topics, Topic.CONCERN_OPEN);
        medications(profile).forEach(t -> add(topics, t));
        concerns(history).forEach(t -> add(topics, t));
        profile.conditions().forEach(c -> add(topics, Topic.condition(c)));
        lifestyles(profile).forEach(t -> add(topics, t));
        return topics;
    }

    // [학습] 같은 코드가 이미 있으면 무시한다 (주제 중복 방지).
    private static void add(Map<String, Topic> topics, Topic topic) {
        topics.putIfAbsent(topic.code(), topic);
    }

    // [학습] 약 주제 만들기. 규칙이 있는 계열(ruled)을 앞에, 나머지(others)를 뒤에 둔다.
    // 규칙(recommendation_rules)이 있는 계열을 먼저, 그 안에서는 프로필 순서 그대로
    private static List<Topic> medications(Profile profile) {
        List<Topic> ruled = new ArrayList<>();
        List<Topic> others = new ArrayList<>();
        for (Medication m : profile.medications()) {
            // [학습] 계열도 이름도 없는 약은 물을 수가 없으니 건너뛴다.
            if (m.drugClass() == null && (m.name() == null || m.name().isBlank())) {
                continue;
            }
            Topic t = Topic.medication(m.drugClass(), m.name());
            (m.drugClass() != null && profile.ruledDrugClasses().contains(m.drugClass()) ? ruled : others).add(t);
        }
        ruled.addAll(others);
        return ruled;
    }

    // [학습] 첫 질문에서 고른 불편한 점마다 주제 하나씩. "없어요", "모르겠어요"는 빼고 최대 두 개.
    // 불편한 점(CONCERN_OPEN)에서 고른 선택지마다 주제 하나 (NONE·UNKNOWN 제외, 고른 순서, 최대 2개)
    private static List<Topic> concerns(List<AskedTurn> history) {
        return history.stream()
                .filter(t -> Topic.CONCERN_OPEN.code().equals(t.topicCode()))
                .findFirst()
                .map(t -> t.selected().stream()
                        .filter(s -> !s.kind().isExclusive())
                        .limit(MAX_CONCERN_TOPICS)
                        .map(s -> Topic.concern(s.label()))
                        .toList())
                .orElse(List.of());
    }

    // [학습] 생활습관 중 눈여겨볼 것만 주제로 만든다. 비흡연자에게는 흡연을 묻지 않는다.
    private static List<Topic> lifestyles(Profile p) {
        List<Topic> topics = new ArrayList<>();
        if (p.smoking() != null && !"NONE".equals(p.smoking())) {
            topics.add(Topic.lifestyle("SMOKING"));
        }
        if ("HIGH".equals(p.drinking())) {
            topics.add(Topic.lifestyle("DRINKING"));
        }
        if ("HIGH".equals(p.caffeine())) {
            topics.add(Topic.lifestyle("CAFFEINE"));
        }
        if ("VEGAN".equals(p.dietType()) || "VEGETARIAN".equals(p.dietType())) {
            topics.add(Topic.lifestyle("DIET"));
        }
        if ("LOW".equals(p.sunExposure())) {
            topics.add(Topic.lifestyle("SUN"));
        }
        return topics;
    }
}
