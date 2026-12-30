package com.ucamp.app.domain.recommendation.pipeline;

import com.ucamp.app.global.exception.BusinessException;
import com.ucamp.app.global.exception.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

// [학습] ========== 학습 03/49 · 1부 큰 틀 (메서드 안쪽은 건너뛰고 "무엇을 어떤 순서로 부르나"만 보기) ==========
// [학습] [역할] "V4"라는 글자를 V4Pipeline 객체로 바꿔 주는 전화번호부.
// [학습] [왜 필요한가] if (version.equals("V4")) 같은 분기를 늘어놓지 않아도 설정만 바꿔 버전을 바꿀 수 있다.
// [학습] [다음] 학습 04 StructuredPipeline
// 버전 이름 → 파이프라인. 모든 버전이 빈으로 공존한다
@Component
public class PipelineRegistry {
    // [학습] 버전 이름 → 파이프라인 객체. 예: "V4" → V4Pipeline, "RULE_ONLY" → RuleOnlyPipeline
    private final Map<String, RecommendationPipeline> pipelines;

    // [학습] 스프링이 RecommendationPipeline을 구현한 빈을 전부 List로 넣어 준다. 그래서 새 버전 클래스를 만들면 자동으로 등록된다.
    // [학습] version()이 겹치면 앱이 시작될 때 바로 실패하게 해서 실수를 일찍 찾는다.
    public PipelineRegistry(List<RecommendationPipeline> pipelines) {
        this.pipelines = pipelines.stream()
                .collect(Collectors.toMap(RecommendationPipeline::version, Function.identity(), (a, b) -> {
                    throw new IllegalStateException("duplicate pipeline version " + a.version());
                }, TreeMap::new));
    }

    // [학습] 버전 이름으로 파이프라인을 찾는다. 없는 이름이면 예외.
    public RecommendationPipeline get(String version) {
        RecommendationPipeline p = pipelines.get(version);
        if (p == null) {
            throw new BusinessException(ErrorCode.RECOMMENDATION_UNKNOWN_PIPELINE);
        }
        return p;
    }
}
