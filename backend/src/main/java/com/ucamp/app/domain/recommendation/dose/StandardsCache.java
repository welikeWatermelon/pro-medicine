package com.ucamp.app.domain.recommendation.dose;

import com.ucamp.app.domain.recommendation.cache.Sha256;
import com.ucamp.app.domain.recommendation.repository.IngredientStandardRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

// [학습] ========== 학습 26/49 · 5부 용량 계산 ⑤ (여기부터 LLM은 관여하지 않는다) ==========
// [학습] [역할] 기준표를 앱 시작 때 한 번 읽어 메모리에 들고 있는다. 추천할 때마다 DB를 읽지 않아도 된다.
// [학습] [주의] DB의 기준표를 바꿔도 서버를 다시 켜거나 reload()를 불러야 반영된다.
// [학습] [다음] 학습 27 DoseCalculator
/**
 * ingredient_standards 메모리 캐시. 데이터가 작고(수십 행) 거의 바뀌지 않아 앱 시작 시 한 번 읽는다.
 * 변경 반영: 기준표 SQL을 바꾼 뒤 서버를 재시작하거나 reload()를 호출한다 (관리 API는 아직 없음).
 * dataVersion()은 행 내용의 해시라 결과 캐시 키(V6)에 넣으면 기준이 바뀔 때 캐시가 자동 무효화된다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StandardsCache {
    // [학습] 기준표 테이블을 읽는 리포지토리.
    private final IngredientStandardRepository repository;
    // [학습] 현재 들고 있는 기준표. volatile은 한 스레드가 바꾼 값을 다른 스레드가 바로 보게 하는 표시다.
    private volatile Snapshot snapshot;

    // [학습] 기준표 행들 + 그 내용의 해시(version)를 한 묶음으로 둔다. 통째로 바꿔 끼우므로 둘이 어긋나지 않는다.
    private record Snapshot(List<Standard> standards, String version) {
    }

    // [학습] 앱이 다 켜지면 스프링이 자동으로 부른다.
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        reload();
    }

    // [학습] DB에서 다시 읽어 snapshot을 새것으로 바꾼다.
    @Transactional(readOnly = true)
    public synchronized void reload() {
        List<Standard> standards = repository.findAll().stream().map(Standard::from).toList();
        snapshot = new Snapshot(standards, Sha256.shortHex(standards.toString()));
        log.info("ingredient_standards loaded: {} rows, version {}", standards.size(), snapshot.version());
    }

    // [학습] 기준표 행 전체.
    public List<Standard> standards() {
        return current().standards();
    }

    // [학습] 내용 해시. 기준표가 바뀌면 값도 바뀐다 (결과 캐시를 무효로 만들 때 사용).
    public String dataVersion() {
        return current().version();
    }

    // [학습] 아직 안 읽었으면 지금 읽는다.
    private Snapshot current() {
        Snapshot s = snapshot;
        if (s == null) {
            reload();
            s = snapshot;
        }
        return s;
    }
}
