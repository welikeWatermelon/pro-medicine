package com.ucamp.app.domain.recommendation.pipeline;

import com.ucamp.app.infra.llm.LlmMessage;
import com.ucamp.app.infra.llm.LlmRequest;

import java.util.List;

// [학습] ========== 학습 15/49 · 3부 성분 고르기 ③ (입력을 모아 글로 바꾸고 LLM에 보내기) ==========
// [학습] [역할] 추천용 LLM 요청의 공통 칸을 채우는 도우미.
// [학습] [다음] 학습 16 LlmClient
// 추천 파이프라인의 LLM 요청 공통 부분 (V0와 구조화 파이프라인이 함께 쓴다)
final class PipelineRequests {
    private PipelineRequests() {
    }

    // [학습] build()까지 하지 않고 빌더를 돌려준다. 부르는 쪽(StructuredPipeline.call)이 출력 스키마를 더 붙인 뒤 완성한다.
    static LlmRequest.LlmRequestBuilder recommend(RecommendationInput input, String pipelineVersion,
                                                  String promptVersion, String model, String system, String user,
                                                  int maxTokens, String callTag) {
        return LlmRequest.builder()
                // [학습] 여기부터 maxTokens까지가 LLM에 실제로 영향을 주는 값.
                .model(model)
                .system(system)
                .messages(List.of(LlmMessage.user(user)))
                .maxTokens(maxTokens)
                // [학습] 여기부터 아래는 "누가, 어디서, 어떤 버전으로 불렀나"를 남기는 기록용 값. LLM에게는 보내지 않는다.
                .callTag(callTag)
                .pipelineVersion(pipelineVersion)
                .promptVersion(promptVersion)
                .responseId(input.responseId())
                .evalRunId(input.evalRunId())
                .sessionId(input.sessionId())
                .userId(input.userId())
                .feature(input.feature() != null ? input.feature() : "recommendation");
    }
}
