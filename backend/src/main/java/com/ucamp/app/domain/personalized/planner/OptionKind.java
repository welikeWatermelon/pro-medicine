package com.ucamp.app.domain.personalized.planner;

// [학습] ========== 학습 39/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] 그림의 "상태 태그". LLM이 선택지마다 붙이고, 서버가 고른 답의 태그를 보고 다음 행동을 정한다.
// [학습] ★ 중요한 설계: LLM은 "이 답은 더 확인이 필요해 보인다"까지만 표시하고, 실제로 더 물을지는 서버(TopicPlanner)가 정한다.
// [학습] [예시] "얼마나 자주 피곤한가요?"
// [학습]   "거의 매일"       → CONCERN : 깊이가 남았으면 같은 주제를 더 묻는다
// [학습]   "가끔"            → NORMAL  : 다음 주제로 넘어간다
// [학습]   "잘 모르겠어요"   → UNKNOWN : 다음 주제로 넘어간다
// [학습]   "없어요"          → NONE    : 해당 없음, 다음 주제로 넘어간다
// [학습] [다음] 학습 40 Topic
/**
 * LLM이 선택지마다 붙이는 성격 (설계 D5). 서버는 고른 선택지의 kind로 깊이·주제 전환을 정한다. 화면에는 보내지 않는다.
 * NONE: 해당 없음 / UNKNOWN: 모름 / NORMAL: 특별한 주의가 필요 없는 답 / CONCERN: 더 확인할 필요가 있는 답
 */
public enum OptionKind {
    NONE, UNKNOWN, NORMAL, CONCERN;

    // [학습] 다른 선택지와 같이 고를 수 없는지. "없어요"와 "피곤해요"를 함께 고르면 모순이기 때문이다.
    /** "없어요"·"잘 모르겠어요"처럼 다른 선택지와 함께 고를 수 없는 선택지 */
    public boolean isExclusive() {
        return this == NONE || this == UNKNOWN;
    }
}
