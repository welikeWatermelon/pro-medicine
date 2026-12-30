package com.ucamp.app.domain.personalized.controller;

import com.ucamp.app.domain.personalized.dto.AnswerRequest;
import com.ucamp.app.domain.personalized.dto.PersonalizedSessionResponse;
import com.ucamp.app.domain.personalized.service.PersonalizedRecommendationService;
import com.ucamp.app.domain.personalized.service.PersonalizedSessionService;
import com.ucamp.app.domain.recommendation.dto.RecommendationResponse;
import com.ucamp.app.global.auth.CurrentUserId;
import com.ucamp.app.global.common.ApiResponse;
import com.ucamp.app.global.exception.BusinessException;
import com.ucamp.app.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// [학습] ========== 학습 35/49 · 8부 질문 흐름 ①② (추천 전에 맞춤 질문 주고받기) ==========
// [학습] [역할] 맞춤 질문(V2)의 HTTP 입구. 회원 전용이다.
// [학습] [화면에서 부르는 순서]
// [학습]   1) POST /personalized-sessions                     → 첫 질문을 받는다
// [학습]   2) POST /personalized-sessions/{id}/answers        → 답을 보내고 다음 질문을 받는다 (답할 때마다 새 요청)
// [학습]   3) 응답의 status가 READY가 되면 질문 끝
// [학습]   4) POST /personalized-sessions/{id}/recommendation → 성분 추천을 받는다 (여기서 ③~⑥ 실행)
// [학습] [용어] 회차(session) = 질문을 시작해서 끝낼 때까지의 한 번. 턴(turn) = 질문 하나와 그 답.
// [학습] [다음] 학습 36 PersonalizedSessionService
// V2 회원 맞춤 질문 회차. 모든 API는 회원 전용 (X-User-Id 없으면 401). TODO: 로그인 연동 시 @CurrentUserId만 교체
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/personalized-sessions")
public class PersonalizedSessionController {
    // [학습] 질문을 주고받는 서비스. PersonalizedSessionService(학습 36)
    private final PersonalizedSessionService sessionService;
    // [학습] 답을 모아 추천으로 넘기는 서비스. PersonalizedRecommendationService(학습 49)
    private final PersonalizedRecommendationService recommendationService;

    // [학습] 새 회차 시작.
    // 회차 시작: 임신 고정 질문 또는 첫 LLM 질문
    @PostMapping
    public ResponseEntity<ApiResponse<PersonalizedSessionResponse>> start(@CurrentUserId Long userId) {
        return ResponseEntity.ok(ApiResponse.success(sessionService.start(member(userId))));
    }

    // [학습] 답 제출. request.turnId는 어떤 질문인지, request.selected는 고른 선택지 번호들(0부터).
    // 답변 → 다음 질문 또는 READY
    @PostMapping("/{sessionId}/answers")
    public ResponseEntity<ApiResponse<PersonalizedSessionResponse>> answer(@CurrentUserId Long userId,
                                                                           @PathVariable Long sessionId,
                                                                           @RequestBody AnswerRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                sessionService.answer(member(userId), sessionId, request.turnId(), request.selected())));
    }

    // [학습] "여기까지 답하고 결과 보기".
    // 여기까지 답하고 결과 보기: 지금까지 답으로 정밀 추천을 받을 수 있게 READY (조건 미충족이면 PQ003)
    @PostMapping("/{sessionId}/stop")
    public ResponseEntity<ApiResponse<PersonalizedSessionResponse>> stop(@CurrentUserId Long userId,
                                                                         @PathVariable Long sessionId) {
        return ResponseEntity.ok(ApiResponse.success(sessionService.stop(member(userId), sessionId)));
    }

    // [학습] 추천 없이 닫기.
    // ✕ 닫기: 추천 없이 끝냄 (ABANDONED)
    @PostMapping("/{sessionId}/close")
    public ResponseEntity<ApiResponse<PersonalizedSessionResponse>> close(@CurrentUserId Long userId,
                                                                          @PathVariable Long sessionId) {
        return ResponseEntity.ok(ApiResponse.success(sessionService.close(member(userId), sessionId)));
    }

    // [학습] 질문이 끝난 회차로 성분 추천 만들기.
    // 정밀 추천: READY일 때만. 응답은 V1 추천과 같은 형식. 같은 회차로 다시 부르면 저장된 결과
    @PostMapping("/{sessionId}/recommendation")
    public ResponseEntity<ApiResponse<RecommendationResponse>> recommend(@CurrentUserId Long userId,
                                                                        @PathVariable Long sessionId) {
        return ResponseEntity.ok(ApiResponse.success(recommendationService.recommend(member(userId), sessionId)));
    }

    // [학습] 로그인하지 않았으면 예외, 로그인했으면 그 번호를 그대로 돌려준다.
    static Long member(Long userId) {
        if (userId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return userId;
    }
}
