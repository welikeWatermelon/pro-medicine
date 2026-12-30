package com.ucamp.app.domain.personalized.question;

import com.ucamp.app.domain.personalized.planner.OptionKind;
import com.ucamp.app.domain.personalized.question.PersonalizedQuestionValidator.Violation;
import com.ucamp.app.infra.llm.LlmUsage;
import tools.jackson.databind.JsonNode;

import java.util.List;

// [학습] ========== 학습 46/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] ②의 결과물. 검증을 통과해서 저장할 수 있는 질문 하나.
// [학습] - question  : 질문 문장
// [학습] - answerType: SINGLE 또는 MULTI
// [학습] - options   : 선택지들
// [학습] - callLogId : 이 질문을 만든 LLM 호출 기록 번호
// [학습] - attempts  : 시도 기록 (측정용, 무시해도 된다)
// [학습] [다음] 학습 47 PersonalizedSessionStore
/**
 * 검증을 통과한 맞춤 질문.
 *
 * @param callLogId 통과한 호출의 llm_call_logs 행 (ai_question_turns.llm_call_log_id)
 * @param attempts  첫 호출과 재요청의 원본·검증 결과 (측정용 기록. 운영 흐름은 쓰지 않는다)
 */
public record GeneratedQuestion(String question, String answerType, List<Option> options, Long callLogId,
                                List<Attempt> attempts) {

    // [학습] 선택지 하나: 글자 + 상태 태그.
    public record Option(String label, OptionKind kind) {
    }

    // [학습] LLM 호출 한 번의 기록 (측정용).
    /** LLM 호출 한 번. output은 검증 전 원본 (파싱 실패면 null) */
    public record Attempt(String callTag, JsonNode output, List<Violation> violations, Long callLogId, String model,
                          long latencyMs, LlmUsage usage) {
    }

    // [학습] 재요청으로 고친 질문인지.
    public boolean repaired() {
        return attempts.size() > 1;
    }
}
