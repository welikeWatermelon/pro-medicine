package com.ucamp.app.domain.personalized.service;

import com.ucamp.app.domain.personalized.planner.TopicPlanner;

import java.util.List;
import java.util.Objects;

// [학습] ========== 학습 37/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] 맞춤 질문 한 회차의 현재 모습을 찍은 사진(스냅샷). 답이 추가되면 고치지 않고 새로 찍는다.
// [학습] [왜 엔티티를 안 쓰나] LLM 호출은 트랜잭션 밖에서 한다. DB와 연결된 엔티티를 밖으로 들고 나가지 않으려고 값만 복사한다.
// [학습] [필드]
// [학습] - sessionId       : 회차 번호
// [학습] - userId          : 회원 번호
// [학습] - status          : IN_PROGRESS(진행 중), READY(질문 끝), DONE(추천 완료), ABANDONED(그만둠), FAILED(실패)
// [학습] - pregnancy       : 임신 고정 질문의 답. 묻지 않았거나 아직 답하지 않았으면 null
// [학습] - questionCount   : 지금까지 낸 LLM 질문 수 (고정 질문 제외)
// [학습] - stoppedByUser   : 사용자가 중간에 멈췄는지
// [학습] - recommendationId: 추천까지 끝났으면 그 번호
// [학습] - turns           : ★ 질문과 답의 목록 (순서대로)
// [학습] [다음] 학습 38 TurnOption
/**
 * 트랜잭션 밖(LLM 호출 중)에서 쓰는 회차 스냅샷. 엔티티를 트랜잭션 밖으로 넘기지 않기 위함.
 */
public record SessionState(Long sessionId, Long userId, String status, String pregnancy, int questionCount,
                           boolean stoppedByUser, Long recommendationId, List<TurnState> turns) {

    // [학습] 질문 하나와 그 답.
    // [학습] - turnId    : 질문의 DB 번호. 화면이 답을 보낼 때 이 번호를 함께 보낸다
    // [학습] - turnNo    : 몇 번째 질문인지. 고정 질문은 0
    // [학습] - fixed     : 서버가 정해 둔 고정 질문인지 (임신 질문)
    // [학습] - topic     : 주제 코드. 예: "CONCERN:쉽게 피곤해요"
    // [학습] - depth     : 같은 주제로 몇 번째 묻는 것인지
    // [학습] - question  : 질문 문장
    // [학습] - answerType: SINGLE(하나) 또는 MULTI(최대 두 개)
    // [학습] - options   : 선택지들. TurnOption(학습 38)
    // [학습] - selected  : 고른 선택지 번호들. ★ 아직 답하지 않았으면 null
    /** selected = 고른 index (답하기 전 null) */
    public record TurnState(Long turnId, int turnNo, boolean fixed, String topic, int depth, String question,
                            String answerType, List<TurnOption> options, List<Integer> selected) {
        // [학습] 답했는지. selected가 null이 아니면 답한 것이다.
        public boolean answered() {
            return selected != null;
        }

        // [학습] 고른 번호(예: [0, 2])를 실제 선택지 객체로 바꾼다.
        public List<TurnOption> selectedOptions() {
            return selected == null ? List.of() : selected.stream().map(options::get).toList();
        }
    }

    // [학습] 아직 답하지 않은 마지막 질문. 없으면 null. 화면에 보여 줄 질문이 바로 이것이다.
    /** 지금 답을 기다리는 질문 (진행 중이고 마지막 질문에 아직 답하지 않았을 때) */
    public TurnState pendingTurn() {
        if (turns.isEmpty()) {
            return null;
        }
        TurnState last = turns.get(turns.size() - 1);
        return last.answered() ? null : last;
    }

    // [학습] 답이 끝난 LLM 질문만. 임신 고정 질문은 뺀다.
    /** 답한 LLM 질문 (고정 질문 제외) */
    public List<TurnState> answeredLlmTurns() {
        return turns.stream().filter(t -> !t.fixed() && t.answered()).toList();
    }

    // [학습] TopicPlanner가 이해하는 모양으로 바꾼 기록. 문장은 버리고 주제·깊이·고른 답만 남긴다.
    /** 주제 계획용 기록 */
    public List<TopicPlanner.AskedTurn> plannerHistory() {
        return answeredLlmTurns().stream()
                .map(t -> new TopicPlanner.AskedTurn(t.topic(), t.depth(), t.selectedOptions().stream()
                        .map(o -> new TopicPlanner.SelectedOption(o.label(), o.kind())).toList()))
                .toList();
    }

    // [학습] 상태 비교 도우미. 예: state.is("READY")
    public boolean is(String s) {
        return Objects.equals(status, s);
    }
}
