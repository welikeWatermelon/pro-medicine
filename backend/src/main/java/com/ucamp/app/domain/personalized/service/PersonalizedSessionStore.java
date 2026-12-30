package com.ucamp.app.domain.personalized.service;

import com.ucamp.app.domain.personalized.entity.AiQuestionSession;
import com.ucamp.app.domain.personalized.entity.AiQuestionTurn;
import com.ucamp.app.domain.personalized.planner.OptionKind;
import com.ucamp.app.domain.personalized.planner.Topic;
import com.ucamp.app.domain.personalized.question.GeneratedQuestion;
import com.ucamp.app.domain.personalized.repository.AiQuestionSessionRepository;
import com.ucamp.app.domain.personalized.repository.AiQuestionTurnRepository;
import com.ucamp.app.domain.recommendation.dto.RecommendationResponse;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationResult;
import com.ucamp.app.domain.recommendation.service.RecommendationStore;
import com.ucamp.app.domain.user.entity.User;
import com.ucamp.app.domain.user.service.UserConsentService;
import com.ucamp.app.global.exception.BusinessException;
import com.ucamp.app.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

// [학습] ========== 학습 47/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] 회차와 질문·답의 DB 저장. 대부분의 메서드가 "바꾸고 → 새 SessionState를 찍어 돌려준다"는 모양이다.
// [학습] ★ 질문이 요청마다 이어지는 비결이 여기 있다. 서버 메모리가 아니라 DB 두 테이블이 대화를 기억한다.
// [학습] [상태 흐름]
// [학습]   IN_PROGRESS ─(주제 없음·그만하기)→ READY ─(추천 저장)→ DONE
// [학습]   IN_PROGRESS, READY ─(닫기·새로 시작)→ ABANDONED,  IN_PROGRESS ─(질문 생성 실패)→ FAILED
// [학습] [읽는 법] start(), answer(), addTurn(), complete() 네 개와 맨 아래 state()만 보면 충분하다.
// [학습] [다음] 학습 48 PregnancyQuestion
/**
 * 맞춤 질문 회차 저장·조회. LLM 호출 중에는 DB 트랜잭션을 잡지 않도록 저장만 따로 둔다 (RecommendationStore와 같은 방식).
 * 회차를 바꾸는 메서드는 회차 행을 잠그고(PESSIMISTIC_WRITE) 상태를 다시 확인한다.
 */
@Service
@RequiredArgsConstructor
public class PersonalizedSessionStore {
    // [학습] 아직 끝나지 않은 상태들.
    private static final List<String> UNFINISHED = List.of(AiQuestionSession.IN_PROGRESS, AiQuestionSession.READY);

    // [학습] 회차 테이블(ai_question_sessions).
    private final AiQuestionSessionRepository sessionRepository;
    // [학습] 질문·답 테이블(ai_question_turns).
    private final AiQuestionTurnRepository turnRepository;
    private final UserConsentService userConsentService;
    // [학습] 선택지 목록 ↔ JSON 글자 변환기. 선택지는 JSON 컬럼에 저장한다.
    private final TurnCodec codec;
    // [학습] 추천 결과 저장. RecommendationStore(학습 32)
    private final RecommendationStore recommendationStore;
    private final ObjectMapper objectMapper;
    /** V1 대비 변화를 비교할 V1 추천의 최대 경과 일수 */
    public static final int BASELINE_DAYS = 30;

    // [학습] start()의 결과: 새 회차 상태 + 이번에 포기 처리된 이전 회차들.
    /** 새 회차 시작 결과. abandonedIds = 이번에 ABANDONED로 바꾼 이전 회차 */
    public record Started(SessionState state, List<Long> abandonedIds) {
    }

    // [학습] 새 회차를 만든다. 하다 만 회차가 있으면 포기로 바꾸고 처음부터 시작한다.
    /** 끝나지 않은 이전 회차는 ABANDONED (D17: 다시 시작하면 처음부터). 대상이면 임신 고정 질문(turn 0)을 넣는다 */
    @Transactional
    public Started start(Long userId, boolean askPregnancy) {
        User user = userConsentService.getUser(userId);
        List<AiQuestionSession> unfinished = sessionRepository.findByUser_IdAndStatusIn(userId, UNFINISHED);
        unfinished.forEach(AiQuestionSession::markAbandoned);
        AiQuestionSession session = sessionRepository.save(AiQuestionSession.start(user));
        // [학습] 임신 고정 질문을 0번 질문으로 넣는다. LLM이 만든 질문이 아니라 서버가 정해 둔 문장이다. PregnancyQuestion(학습 48)
        if (askPregnancy) {
            turnRepository.save(AiQuestionTurn.builder()
                    .session(session).turnNo(0).fixed(true).topic(PregnancyQuestion.TOPIC).depth(0)
                    .questionText(PregnancyQuestion.TEXT).answerType(Topic.SINGLE)
                    .optionsJson(codec.encodeOptions(PregnancyQuestion.OPTIONS))
                    .build());
        }
        return new Started(state(session), unfinished.stream().map(AiQuestionSession::getSessionId).toList());
    }

    // [학습] 현재 상태 읽기. 남의 회차면 "없음"으로 응답한다.
    @Transactional(readOnly = true)
    public SessionState get(Long userId, Long sessionId) {
        return state(owned(userId, sessionId));
    }

    // [학습] ★ 답 저장. 진행 중인지, 마지막 질문에 대한 답이 맞는지, 고른 번호가 올바른지 확인한 뒤 저장한다.
    /** 마지막 질문에 대한 답 저장 (설계 4-3 검증). 고정 질문이면 임신 답을 회차에 저장한다 */
    @Transactional
    public SessionState answer(Long userId, Long sessionId, Long turnId, List<Integer> selected) {
        AiQuestionSession session = lockOwned(userId, sessionId);
        if (!session.isInProgress()) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_STATE);
        }
        AiQuestionTurn turn = turnRepository.findFirstBySession_SessionIdOrderByTurnNoDesc(sessionId)
                .filter(t -> t.getTurnId().equals(turnId) && !t.isAnswered())
                .orElseThrow(() -> new BusinessException(ErrorCode.PERSONALIZED_INVALID_ANSWER));
        List<TurnOption> options = codec.decodeOptions(turn.getOptionsJson());
        validate(turn.getAnswerType(), options, selected);
        turn.answer(codec.encodeSelected(selected));
        // [학습] 임신 질문의 답은 회차에 따로 적어 둔다. 금기 규칙과 용량 계산의 조건으로 쓰기 때문이다.
        if (turn.isFixed()) {
            session.answerPregnancy(options.get(selected.get(0)).code());
        }
        return state(session);
    }

    // [학습] ★ LLM이 만든 질문을 저장한다. 만드는 사이에 회차가 끝났으면 버린다.
    /** 생성한 LLM 질문 추가. 그사이 회차가 끝났으면(그만하기 등) 버리고 empty */
    @Transactional
    public Optional<SessionState> addTurn(Long sessionId, Topic topic, int depth, GeneratedQuestion q) {
        AiQuestionSession session = sessionRepository.findForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PERSONALIZED_SESSION_NOT_FOUND));
        if (!session.isInProgress()) {
            return Optional.empty();
        }
        int turnNo = turnRepository.findFirstBySession_SessionIdOrderByTurnNoDesc(sessionId)
                .map(t -> t.getTurnNo() + 1).orElse(1);
        turnRepository.save(AiQuestionTurn.builder()
                .session(session).turnNo(Math.max(1, turnNo)).fixed(false).topic(topic.code()).depth(depth)
                .questionText(truncate(q.question(), AiQuestionTurn.QUESTION_LENGTH)).answerType(q.answerType())
                .optionsJson(codec.encodeOptions(q.options().stream()
                        .map(o -> TurnOption.of(o.label(), o.kind())).toList()))
                .llmCallLogId(q.callLogId())
                .build());
        session.countQuestion();
        return Optional.of(state(session));
    }

    // [학습] 질문 끝 → READY.
    /** 더 물을 주제가 없음 → READY. 이미 READY가 아니고 진행 중일 때만 */
    @Transactional
    public SessionState markReady(Long sessionId) {
        AiQuestionSession session = sessionRepository.findForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PERSONALIZED_SESSION_NOT_FOUND));
        if (session.isInProgress()) {
            session.markReady(false);
        }
        return state(session);
    }

    // [학습] 사용자가 중간에 멈추고 결과를 볼 때. 답하지 않은 질문은 지운다.
    /**
     * 여기까지 답하고 결과 보기 (설계 4-4, D8): 답하지 않은 마지막 질문은 버리고 READY.
     * 임신 고정 질문 대상자는 그 질문에 답하고, LLM 질문도 1개 이상 답했을 때만 (아니면 PQ003).
     * 버린 LLM 질문은 question_count에서도 뺀다 (question_count = 저장된 LLM 질문 수). 이미 READY면 그대로 돌려준다
     */
    @Transactional
    public SessionState stop(Long userId, Long sessionId) {
        AiQuestionSession session = lockOwned(userId, sessionId);
        if (session.isReady()) {
            return state(session);
        }
        if (!session.isInProgress() || !canStop(state(session))) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_STATE);
        }
        discardPending(session);
        session.markReady(true);
        return state(session);
    }

    // [학습] 추천 없이 닫기.
    /**
     * ✕ 닫기: 추천 없이 끝낸다 → ABANDONED, stopped_by_user = true. 답하지 않은 마지막 질문은 버린다.
     * 이미 ABANDONED면 그대로, DONE·FAILED면 PQ003
     */
    @Transactional
    public SessionState close(Long userId, Long sessionId) {
        AiQuestionSession session = lockOwned(userId, sessionId);
        if (session.isAbandoned()) {
            return state(session);
        }
        if (!session.isInProgress() && !session.isReady()) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_STATE);
        }
        discardPending(session);
        session.close();
        return state(session);
    }

    // [학습] 중간에 멈출 수 있는지: 임신 질문에 답했고(대상일 때), LLM 질문에 하나 이상 답했어야 한다.
    /** 결과 보기 조건: 임신 고정 질문이 있으면 답했고, 답한 LLM 질문이 1개 이상 */
    public static boolean canStop(SessionState state) {
        boolean pregnancyAnswered = state.turns().stream().filter(SessionState.TurnState::fixed)
                .allMatch(SessionState.TurnState::answered);
        return pregnancyAnswered && !state.answeredLlmTurns().isEmpty();
    }

    // [학습] 답하지 않은 마지막 질문 지우기.
    private void discardPending(AiQuestionSession session) {
        turnRepository.findFirstBySession_SessionIdOrderByTurnNoDesc(session.getSessionId())
                .filter(t -> !t.isAnswered())
                .ifPresent(t -> {
                    if (!t.isFixed()) {
                        session.uncountQuestion();
                    }
                    turnRepository.delete(t);
                });
        turnRepository.flush();
    }

    // [학습] complete()의 결과 묶음. diff는 설문 추천과 얼마나 달라졌는지(측정용)이다.
    /**
     * 정밀 추천 저장 결과. alreadyDone = 다른 요청이 먼저 끝내서 이번 결과는 버리고 저장된 결과를 돌려줌.
     * diff = V1 대비 변화 (비교할 V1 추천이 없으면 null)
     */
    public record Completed(RecommendationResponse response, boolean alreadyDone, boolean stoppedByUser,
                            int questionCount, RecommendationDiff diff) {
    }

    // [학습] ★ 추천 결과를 저장하고 회차를 DONE으로 바꾼다. 두 번 요청되면 새로 저장하지 않고 먼저 저장된 결과를 준다.
    /**
     * 정밀 추천 결과 저장 → 회차 DONE (설계 4-5). READY일 때만. 같은 회차가 이미 DONE이면 저장된 결과를 그대로 돌려준다.
     * 같은 회원의 30일 이내 가장 최근 V1 추천이 있으면 비교해서 diff_json에 남긴다 (모니터링, 추가 LLM 호출 없음)
     */
    @Transactional
    public Completed complete(Long userId, Long sessionId, RecommendationResult result) {
        AiQuestionSession session = lockOwned(userId, sessionId);
        if (session.isDone() && session.getRecommendationId() != null) {
            return new Completed(recommendationStore.get(session.getRecommendationId()), true,
                    session.isStoppedByUser(), session.getQuestionCount(), null);
        }
        if (!session.isReady()) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_STATE);
        }
        RecommendationResponse saved = recommendationStore.saveForSession(session, result);
        Optional<RecommendationResponse> baseline = recommendationStore.latestV1DoneForUserSince(userId,
                LocalDateTime.now().minusDays(BASELINE_DAYS));
        RecommendationDiff diff = baseline.map(b -> RecommendationDiff.of(b, saved)).orElse(null);
        session.markDone(saved.recommendationId(), baseline.map(RecommendationResponse::recommendationId).orElse(null),
                diff == null ? null : objectMapper.writeValueAsString(diff));
        return new Completed(saved, false, session.isStoppedByUser(), session.getQuestionCount(), diff);
    }

    // [학습] 질문 생성 실패 표시.
    @Transactional
    public void markFailed(Long sessionId, String errorCode) {
        sessionRepository.findForUpdate(sessionId).ifPresent(s -> {
            if (s.isInProgress()) {
                s.markFailed(errorCode);
            }
        });
    }

    // ---------- 내부 ----------

    // [학습] 내 회차인지 확인하며 읽기.
    private AiQuestionSession owned(Long userId, Long sessionId) {
        return sessionRepository.findBySessionIdAndUser_Id(sessionId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PERSONALIZED_SESSION_NOT_FOUND));
    }

    // [학습] 읽으면서 그 행을 잠근다. 같은 회차에 요청이 동시에 와도 하나씩 처리된다.
    private AiQuestionSession lockOwned(Long userId, Long sessionId) {
        AiQuestionSession session = sessionRepository.findForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PERSONALIZED_SESSION_NOT_FOUND));
        if (!session.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.PERSONALIZED_SESSION_NOT_FOUND);
        }
        return session;
    }

    // [학습] 고른 답 검사. 화면을 거치지 않고 이상한 번호를 보내도 여기서 막힌다.
    // SINGLE 1개, MULTI 1~2개, 범위 안, 중복 없음, NONE/UNKNOWN은 혼자만
    private static void validate(String answerType, List<TurnOption> options, List<Integer> selected) {
        int max = Topic.MULTI.equals(answerType) ? 2 : 1;
        if (selected == null || selected.isEmpty() || selected.size() > max) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_ANSWER);
        }
        Set<Integer> seen = new HashSet<>();
        for (Integer i : selected) {
            if (i == null || i < 0 || i >= options.size() || !seen.add(i)) {
                throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_ANSWER);
            }
        }
        boolean exclusive = selected.stream().map(options::get).map(TurnOption::kind).anyMatch(OptionKind::isExclusive);
        if (exclusive && selected.size() > 1) {
            throw new BusinessException(ErrorCode.PERSONALIZED_INVALID_ANSWER);
        }
    }

    // [학습] ★ SessionState가 만들어지는 곳. 엔티티와 질문 행들을 읽어 스냅샷 record로 옮겨 담는다.
    private SessionState state(AiQuestionSession s) {
        List<SessionState.TurnState> turns = turnRepository.findBySession_SessionIdOrderByTurnNoAsc(s.getSessionId())
                .stream()
                .map(t -> new SessionState.TurnState(t.getTurnId(), t.getTurnNo(), t.isFixed(), t.getTopic(),
                        t.getDepth(), t.getQuestionText(), t.getAnswerType(), codec.decodeOptions(t.getOptionsJson()),
                        codec.decodeSelected(t.getSelectedJson())))
                .toList();
        return new SessionState(s.getSessionId(), s.getUser().getId(), s.getStatus(), s.getPregnancy(),
                s.getQuestionCount(), s.isStoppedByUser(), s.getRecommendationId(), turns);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
