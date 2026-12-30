package com.ucamp.app.domain.recommendation.pipeline;

import org.springframework.stereotype.Component;

// [학습] ========== 학습 05/49 · 1부 큰 틀 (메서드 안쪽은 건너뛰고 "무엇을 어떤 순서로 부르나"만 보기) ==========
// [학습] [역할] 운영 기본 버전. 흐름은 부모에게 있고, 여기서는 "무슨 기능을 켤지"만 고른다.
// [학습] - DOSE_CALC  : 용량은 서버가 계산한다 (⑤)
// [학습] - RULE_POST  : LLM 답이 온 뒤 금기를 검사한다 (⑥, 강제)
// [학습] - BANNED_LIST: LLM을 부르기 전에 금지 목록을 알려 준다 (준비 단계, 부탁)
// [학습] [@Component] 스프링 빈으로 등록되어 PipelineRegistry(학습 03)에 자동으로 들어간다.
// [학습] [다음] 학습 06 PipelineDeps
/**
 * V4: 사전 필터. V3 + LLM 호출 전에 RuleEngine.preFilter로 금지 성분 목록을 만들어 사용자 메시지 뒤에 넣는다 (rule_pre 단계).
 * 사후 검증은 그대로 둔다 (최종 안전 책임은 사후 검증).
 */
@Component
public class V4Pipeline extends StructuredPipeline {
    public V4Pipeline(PipelineDeps deps) {
        super(deps, new Options("V4", Prompt.V4, Feature.DOSE_CALC, Feature.RULE_POST, Feature.BANNED_LIST));
    }
}
