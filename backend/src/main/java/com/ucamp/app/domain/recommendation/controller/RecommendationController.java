package com.ucamp.app.domain.recommendation.controller;

import com.ucamp.app.domain.recommendation.dto.CreateRecommendationRequest;
import com.ucamp.app.domain.recommendation.dto.RecommendationResponse;
import com.ucamp.app.domain.recommendation.service.RecommendationAccess;
import com.ucamp.app.domain.recommendation.service.RecommendationService;
import com.ucamp.app.global.auth.CurrentUserId;
import com.ucamp.app.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// [학습] ========== 학습 01/49 · 1부 큰 틀 (메서드 안쪽은 건너뛰고 "무엇을 어떤 순서로 부르나"만 보기) ==========
// [학습] [전체 학습 지도] 파일마다 맨 위에 번호가 있다. 번호 순서대로 읽는다. IDE에서 "학습 02/"처럼 검색하면 바로 이동한다.
// [학습]   1부 큰 틀          : 요청이 들어와 결과가 나갈 때까지의 순서
// [학습]   2부 데이터 모양    : 단계 사이를 오가는 객체 (입력, 성분 한 개, 결과)
// [학습]   3부 성분 고르기 ③  : 입력을 글로 바꿔 LLM에 보내는 부분
// [학습]   4부 출력 검증 ④    : LLM 답을 믿지 않고 검사하는 부분
// [학습]   5부 용량 계산 ⑤    : 기준표로 숫자를 계산하는 부분
// [학습]   6부 금기 규칙 ⑥    : 위험한 성분을 빼거나 경고하는 부분
// [학습]   7부 비상 경로와 저장
// [학습]   8부 질문 흐름 ①②  : 추천 전에 맞춤 질문을 주고받는 부분
// [학습] 지금은 건너뛰어도 되는 것: cache/(결과 재사용), QuestionPrefetcher·QuestionHedge(질문 속도 개선), LlmGuard(호출 제한), StageTimer·MeterRegistry(측정).
// [학습] [이 파일] 설문(V1) 추천의 HTTP 입구. 컨트롤러는 요청을 받아 서비스에 넘기고 응답으로 감싸기만 한다.
// [학습] 맞춤 질문(V2)의 입구는 따로 있다: PersonalizedSessionController(학습 35)
// [학습] [다음] 학습 02 RecommendationService
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/recommendations")
public class RecommendationController {
    // [학습] 추천 생성·조회를 실제로 하는 서비스.
    private final RecommendationService recommendationService;
    // [학습] "이 추천이 정말 이 사람 것인가"를 확인하는 소유권 검사기.
    private final RecommendationAccess recommendationAccess;

    // [학습] POST /api/v1/recommendations : 추천 만들기.
    // [학습] - userId     : 로그인한 회원 번호. 비회원이면 null
    // [학습] - request    : responseId(제출한 설문 응답 번호)가 들어 있다. 답 전체가 아니라 번호만 받고, 내용은 서버가 DB에서 읽는다
    // [학습] - guestToken : 비회원이 "내 설문"임을 증명하는 토큰 (X-Guest-Token 헤더)
    // [학습] - httpRequest: 비회원 호출 제한에 쓸 IP를 알아내는 용도
    // sync 모드: LLM 응답까지 기다렸다가 200. queue 모드: 접수 즉시 202 + recommendationId (GET으로 상태 조회)
    @PostMapping
    public ResponseEntity<ApiResponse<RecommendationResponse>> create(
            @CurrentUserId Long userId,
            @RequestBody CreateRecommendationRequest request,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest) {
        RecommendationResponse response = recommendationService.create(userId, request.responseId(),
                guestToken, httpRequest);
        // [학습] DONE이면 200, 아직 처리 중이면 202. 지금 create()는 LLM 응답을 기다렸다가 DONE으로 저장하므로 보통 200이다.
        HttpStatus status = response.isDone() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(ApiResponse.success(response));
    }

    // [학습] GET /api/v1/recommendations/{id} : 저장된 추천 다시 보기. LLM을 부르지 않고 DB만 읽는다.
    @GetMapping("/{recommendationId}")
    public ResponseEntity<ApiResponse<RecommendationResponse>> get(
            @CurrentUserId Long userId,
            @PathVariable Long recommendationId,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken) {
        recommendationAccess.requireOwned(userId, recommendationId, guestToken);
        return ResponseEntity.ok(ApiResponse.success(recommendationService.get(recommendationId)));
    }
}
