package com.ucamp.app.domain.recommendation.service;

import com.ucamp.app.domain.chat.entity.AiChatSession;
import com.ucamp.app.domain.personalized.entity.AiQuestionSession;
import com.ucamp.app.domain.recommendation.dto.RecommendationResponse;
import com.ucamp.app.domain.recommendation.entity.AiRecommendation;
import com.ucamp.app.domain.recommendation.entity.AiRecommendationItem;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationItem;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationResult;
import com.ucamp.app.domain.recommendation.repository.AiRecommendationItemRepository;
import com.ucamp.app.domain.recommendation.repository.AiRecommendationRepository;
import com.ucamp.app.domain.survey.entity.SurveyResponse;
import com.ucamp.app.domain.survey.service.SurveyQueryService;
import com.ucamp.app.global.exception.BusinessException;
import com.ucamp.app.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// [학습] ========== 학습 32/49 · 7부 비상 경로와 저장 ==========
// [학습] [역할] 추천 결과를 DB에 저장하고 읽는다. ai_recommendations(추천 1건) 아래에 ai_recommendation_items(성분 여러 개)가 달린다.
// [학습] [왜 서비스와 분리했나] LLM 호출은 오래 걸린다. 그동안 DB 트랜잭션을 잡고 있으면 커넥션이 모자라질 수 있어서, 저장만 짧게 따로 한다.
// [학습] [다음] 학습 33 RecommendationMapper
// 추천 결과 저장·조회. LLM 호출 중에는 DB 트랜잭션을 잡지 않도록 저장만 따로 둔다
@Service
@RequiredArgsConstructor
public class RecommendationStore {
    // [학습] 추천 1건 테이블.
    private final AiRecommendationRepository recommendationRepository;
    // [학습] 추천 성분 테이블.
    private final AiRecommendationItemRepository itemRepository;
    // [학습] 어떤 설문의 추천인지 연결하려고 설문 응답을 읽는다.
    private final SurveyQueryService surveyQueryService;
    // [학습] 엔티티 → 응답 변환. RecommendationMapper(학습 33)
    private final RecommendationMapper mapper;
    // [학습] "추천이 끝났다"는 사건을 알린다. 제품 순위 저장 같은 뒷일이 이걸 듣고 실행된다.
    private final ApplicationEventPublisher eventPublisher;

    // [학습] 설문 추천 저장.
    /** 동기 API: 결과를 바로 DONE으로 저장 */
    @Transactional
    public RecommendationResponse save(Long responseId, RecommendationResult result) {
        AiRecommendation rec = newRecommendation(responseId, AiRecommendation.DONE, result.summary(), result.model());
        List<AiRecommendationItem> items = saveItems(rec, result);
        publishDone(rec);
        return mapper.toResponse(rec, items);
    }

    // [학습] 맞춤 질문 추천 저장. 설문 번호 대신 회차(session)와 연결한다.
    /** V2 정밀 추천: 설문 응답 없이 맞춤 질문 회차로 DONE 저장 (response_id = null, session_id = 회차) */
    @Transactional
    public RecommendationResponse saveForSession(AiQuestionSession session, RecommendationResult result) {
        AiRecommendation rec = recommendationRepository.save(AiRecommendation.builder()
                .session(session)
                .user(session.getUser())
                .summary(result.summary())
                .modelName(truncate(result.model(), AiRecommendation.MODEL_NAME_LENGTH))
                .status(AiRecommendation.DONE)
                .build());
        List<AiRecommendationItem> items = saveItems(rec, result);
        publishDone(rec);
        return mapper.toResponse(rec, items);
    }

    // [학습] 증상 대화용. 먼저 PENDING(처리 중)으로 만들어 두고 나중에 complete()로 채운다. 01에서는 건너뛰어도 된다.
    /** V4 대화창 트랙 2: 대화 세션으로 PENDING 행 생성 (response_id·session_id = null, chat_session_id = 대화 세션) */
    @Transactional
    public RecommendationResponse createPendingForChat(AiChatSession chatSession) {
        AiRecommendation rec = recommendationRepository.save(AiRecommendation.builder()
                .chatSession(chatSession)
                .user(chatSession.getUser())
                .status(AiRecommendation.PENDING)
                .build());
        return mapper.toResponse(rec, List.of());
    }

    // [학습] 위의 PENDING 추천을 완성한다 (증상 대화용).
    /** 결과 저장 후 DONE (V4 대화창 트랙 2에서 사용) */
    @Transactional
    public void complete(Long recommendationId, RecommendationResult result) {
        AiRecommendation rec = recommendationRepository.findById(recommendationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RECOMMENDATION_NOT_FOUND));
        saveItems(rec, result);
        rec.markDone(result.summary(), truncate(result.model(), AiRecommendation.MODEL_NAME_LENGTH));
        publishDone(rec);
    }

    // [학습] 위의 PENDING 추천을 실패로 표시한다 (증상 대화용).
    @Transactional
    public void fail(Long recommendationId, String errorCode) {
        recommendationRepository.findById(recommendationId).ifPresent(r -> r.markFailed(truncate(errorCode, AiRecommendation.ERROR_CODE_LENGTH)));
    }

    // [학습] 이 회원의 가장 최근 추천.
    @Transactional(readOnly = true)
    public Optional<RecommendationResponse> latestDoneForUser(Long userId) {
        return recommendationRepository.findLatestDoneByUserId(userId, PageRequest.of(0, 1)).stream()
                .findFirst().map(this::toResponse);
    }

    /** V2 모니터링 기준: since 이후 가장 최근 V1(설문 기반) 완료 추천 */
    @Transactional(readOnly = true)
    public Optional<RecommendationResponse> latestV1DoneForUserSince(Long userId, LocalDateTime since) {
        return recommendationRepository.findLatestDoneByUserIdSince(userId, since, PageRequest.of(0, 1)).stream()
                .findFirst().map(this::toResponse);
    }

    // [학습] 번호로 추천 조회.
    @Transactional(readOnly = true)
    public RecommendationResponse get(Long recommendationId) {
        return toResponse(recommendationRepository.findById(recommendationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RECOMMENDATION_NOT_FOUND)));
    }

    /** 이미 로드한 엔티티로 응답 DTO 조립 (이중 조회 방지용) */
    @Transactional(readOnly = true)
    public RecommendationResponse get(AiRecommendation rec) {
        return toResponse(rec);
    }

    // [학습] 성분들을 순서대로 읽어 응답으로 만든다.
    private RecommendationResponse toResponse(AiRecommendation rec) {
        return mapper.toResponse(rec,
                itemRepository.findByRecommendation_RecommendationIdOrderBySortOrderAscRecommendationItemIdAsc(
                        rec.getRecommendationId()));
    }

    // [학습] 설문 추천의 부모 행을 만들어 저장한다.
    private AiRecommendation newRecommendation(Long responseId, String status, String summary, String model) {
        SurveyResponse response = surveyQueryService.getResponse(responseId);
        return recommendationRepository.save(AiRecommendation.builder()
                .response(response)
                .user(response.getUser())
                .summary(summary)
                .modelName(truncate(model, AiRecommendation.MODEL_NAME_LENGTH))
                .status(status)
                .build());
    }

    // [학습] 회원 추천이 끝났다고 알린다. 비회원은 알리지 않는다.
    /**
     * V7.1: 회원 추천이 DONE이 되면 성분별 제품 순위 스냅샷 이벤트 발행. 세 저장 메서드(save·saveForSession·complete)가 모두
     * 트랜잭션 안에서 부르므로 리스너는 커밋 뒤에 돈다 (V2는 바깥 PersonalizedSessionStore.complete 커밋 뒤). 비회원은 발행하지 않는다
     */
    private void publishDone(AiRecommendation rec) {
        if (rec.userIdOrNull() != null) {
            eventPublisher.publishEvent(new RecommendationCompletedEvent(rec.getRecommendationId()));
        }
    }

    // [학습] ★ RecommendationItem(계산 결과)을 테이블 행으로 옮겨 적는다. 왼쪽이 테이블 칸, 오른쪽이 계산 결과라서 필드 대응표처럼 읽으면 된다.
    // [학습] 제외된 성분도 excluded=true로 함께 저장한다.
    private List<AiRecommendationItem> saveItems(AiRecommendation rec, RecommendationResult result) {
        List<AiRecommendationItem> items = new ArrayList<>();
        for (RecommendationItem item : result.itemsOrEmpty()) {
            items.add(AiRecommendationItem.builder()
                    .recommendation(rec)
                    .ingredientName(truncate(item.ingredient(), AiRecommendationItem.INGREDIENT_NAME_LENGTH))
                    .reason(item.reason())
                    .sortOrder(item.sortOrder())
                    .recommendedAmount(item.amount())
                    .currentIntake(item.currentIntake())
                    .intakeStatus(item.intakeStatus())
                    .unit(truncate(item.unit(), AiRecommendationItem.UNIT_LENGTH))
                    .doseNote(item.doseNote())
                    .excluded(item.excluded())
                    .appliedRuleIds(mapper.encodeRuleIds(item.appliedRuleIdsOrEmpty()))
                    .warnings(mapper.encodeWarnings(item.warningsOrEmpty()))
                    .build());
        }
        itemRepository.saveAll(items);
        return items;
    }

    // [학습] 글자가 컬럼 길이를 넘으면 잘라서 저장 오류를 막는다.
    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
