package com.ucamp.app.infra.llm;

// [학습] ========== 학습 16/49 · 3부 성분 고르기 ③ (입력을 모아 글로 바꾸고 LLM에 보내기) ==========
// [학습] [역할] LLM 호출 창구. 추천 코드는 OpenAI를 직접 모르고 이 인터페이스만 안다.
// [학습] [구현체] SpringAiLlmClient(실제 LLM), FakeLlmClient(테스트·로컬용 가짜)
// [학습] [덧씌우는 것] LoggingLlmClient(호출 기록), ResilientLlmClient(재시도·장애 차단)
// [학습] [지금은] "요청을 주면 응답이 온다"까지만 알면 충분하다. 자료의 20%, 36%, 26%는 FakeLlmClient로 잰 값이다.
// [학습] [다음] 학습 17 LlmRequest
// 모든 LLM 호출이 거치는 인터페이스. 서비스 코드는 HTTP를 직접 부르지 않는다
public interface LlmClient {

    // [학습] 요청 하나 → 응답 하나. 실패하면 예외를 던지고, RecommendationService(학습 02)의 execute()가 받아 처리한다.
    /**
     * @throws LlmCallException 타임아웃, HTTP 오류, 네트워크 오류
     */
    LlmResponse call(LlmRequest request);
}
