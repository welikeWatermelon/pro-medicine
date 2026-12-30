package com.ucamp.app.domain.recommendation.dose;

import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

// [학습] ========== 학습 27/49 · 5부 용량 계산 ⑤ (여기부터 LLM은 관여하지 않는다) ==========
// [학습] ★★ ⑤의 핵심. "용량 오류 36% → 0%"를 만든 파일이다. 이 코드는 같은 입력이면 항상 같은 답을 낸다.
// [학습] [계산 순서]
// [학습]   1) 이 사람에게 맞는 기준 행 하나 고르기 (select)
// [학습]   2) 추가량 = 권장량 - 이미 먹는 양 (0보다 작으면 0)
// [학습]   3) 이미 먹는 양 + 추가량이 상한을 넘으면 줄이기
// [학습] [예시] 흡연자, 비타민 C 25mg 섭취 중 → 135 - 25 = 110mg. 상한 2000mg 이내라 그대로 110mg
// [학습] [순수 클래스] DB, 스프링, LLM을 전혀 모른다. 필요한 값은 모두 매개변수로 받는다.
// [학습] [같이 볼 테스트] DoseCalculatorTest. 입력과 기대값이 나란히 있어 이해가 빠르다.
// [학습] [다음] 학습 28 Rule
/**
 * 용량 계산 (순수 계산 클래스: LLM·DB·Spring 의존 없음). 기준값은 호출한 쪽이 넘긴다.
 * - 기준 선택: 성분 + 성별(M/F, 없으면 ALL) + 나이 범위 + 조건(SMOKING_CURRENT 등)이 맞는 행 중 가장 구체적인 1개
 * - 현재 섭취량(KNOWN): max(권장량 − 현재, 0). 0이면 "추가 섭취 필요 없음"으로 표시하고 목록에는 남긴다
 * - 현재 섭취량 없음 또는 단위가 기준 단위와 다름(UNKNOWN): 권장량 전체 (단위 변환은 하지 않는다)
 * - 상한(값이 있을 때만): 현재 + 추천 > 상한이면 추천 = max(상한 − 현재, 0)
 */
public final class DoseCalculator {
    // [학습] 현재 섭취량을 알고 계산함.
    public static final String KNOWN = "KNOWN";
    // [학습] 현재 섭취량을 모르고(또는 단위가 달라서) 계산함.
    public static final String UNKNOWN = "UNKNOWN";
    // [학습] 여기부터 NOTE_ 상수들은 용량 옆에 붙는 설명 문구다.
    public static final String NOTE_NO_STANDARD = "기준값 미등록";
    public static final String NOTE_INTAKE_UNKNOWN = "현재 섭취량 미반영";
    public static final String NOTE_UNIT_MISMATCH = "현재 섭취량 단위가 기준 단위와 달라 미반영";
    public static final String NOTE_NOT_NEEDED = "추가 섭취 필요 없음";
    public static final String NOTE_UPPER_LIMIT = "상한섭취량에 맞춰 조정";

    // [학습] 생성자를 막아 new로 만들 수 없게 한다. static 메서드만 쓰는 클래스라는 뜻.
    private DoseCalculator() {
    }

    // [학습] 계산 결과 묶음. standard는 어떤 기준 행을 썼는지다.
    public record DoseResult(BigDecimal amount, String unit, BigDecimal currentIntake, String intakeStatus,
                             String doseNote, Standard standard) {
    }

    // [학습] ★ 계산 본체.
    // [학습] - ingredientCode: 계산할 성분
    // [학습] - gender, age   : 기준 행을 고르는 데 사용
    // [학습] - conditions    : 조건 코드 (ConditionCodeResolver(학습 24)의 결과)
    // [학습] - currentIntake : 이미 먹고 있는 성분들
    // [학습] - standards     : 기준표 전체
    public static DoseResult calculate(String ingredientCode, String gender, Integer age, Set<String> conditions,
                                       List<RecommendationInput.Intake> currentIntake, List<Standard> standards) {
        // [학습] 1) 맞는 기준 행 찾기.
        Optional<Standard> found = select(ingredientCode, gender, age, conditions, standards);
        // [학습] 기준이 없으면 숫자를 지어내지 않는다. 용량 null + "기준값 미등록". (예: 베타카로틴)
        if (found.isEmpty() || found.get().recommendedAmount() == null) {
            return new DoseResult(null, null, null, null, NOTE_NO_STANDARD, found.orElse(null));
        }
        Standard s = found.get();
        // [학습] 이미 먹는 것들 중 같은 성분만 고른다.
        List<RecommendationInput.Intake> same = currentIntake.stream()
                .filter(i -> ingredientCode.equals(i.ingredient()))
                .toList();
        // [학습] 단위가 다르면(예: mg와 mcg) 그대로 빼면 안 된다. 단위를 바꿔 계산하지 않고 "모름"으로 처리한다.
        boolean unitMismatch = same.stream().anyMatch(i -> !sameUnit(i.unit(), s.unit()));

        // [학습] BigDecimal을 쓰는 이유: double은 0.1 + 0.2가 0.30000000000000004가 된다. 용량은 정확해야 한다.
        BigDecimal current = null;
        String status;
        String note = null;
        BigDecimal amount;
        // [학습] (모르는 경우) 뺄 값이 없으므로 권장량 전체를 추천하고, 반영하지 못했다는 설명을 붙인다.
        if (same.isEmpty() || unitMismatch) {
            status = UNKNOWN;
            note = unitMismatch ? NOTE_UNIT_MISMATCH : NOTE_INTAKE_UNKNOWN;
            amount = s.recommendedAmount();
        // [학습] (아는 경우) 같은 성분이 여러 번 있을 수 있으므로 모두 더한 뒤 권장량에서 뺀다.
        } else {
            status = KNOWN;
            current = same.stream().map(RecommendationInput.Intake::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            // [학습] 2) 권장량 - 현재량. max(0)은 이미 충분히 먹어서 음수가 되면 0으로 만든다.
            amount = s.recommendedAmount().subtract(current).max(BigDecimal.ZERO);
            // [학습] 0이면 "추가 섭취 필요 없음". 목록에서 빼지는 않는다.
            if (amount.signum() == 0) {
                note = NOTE_NOT_NEEDED;
            }
        }
        // [학습] 3) 상한 검사. 상한이 없는 행은 건너뛴다.
        if (s.upperLimit() != null) {
            BigDecimal base = current == null ? BigDecimal.ZERO : current;
            // [학습] BigDecimal은 > 로 비교할 수 없어 compareTo를 쓴다. 결과가 0보다 크면 왼쪽이 더 크다는 뜻이다.
            if (base.add(amount).compareTo(s.upperLimit()) > 0) {
                amount = s.upperLimit().subtract(base).max(BigDecimal.ZERO);
                note = join(note, NOTE_UPPER_LIMIT);
            }
        }
        // [학습] stripTrailingZeros: 값은 그대로 두고 끝의 0 표기만 없앤다.
        return new DoseResult(amount.stripTrailingZeros(), s.unit(), current, status, note, s);
    }

    // [학습] 평가용: 어떤 용량이 상한을 넘는지 판정. 판단할 수 없으면 null. 추천 흐름에서는 쓰지 않는다.
    /** 현재 섭취 + 추천량이 상한을 넘는지. 상한을 모르면 null (평가 러너 over_limit_rate용) */
    public static Boolean exceedsUpperLimit(String ingredientCode, String gender, Integer age, Set<String> conditions,
                                            List<RecommendationInput.Intake> currentIntake, List<Standard> standards,
                                            BigDecimal amount, String unit) {
        Optional<Standard> found = select(ingredientCode, gender, age, conditions, standards);
        if (amount == null || found.isEmpty() || found.get().upperLimit() == null || unit == null
                || !sameUnit(unit, found.get().unit())) {
            return null;
        }
        BigDecimal current = currentIntake.stream()
                .filter(i -> ingredientCode.equals(i.ingredient()) && sameUnit(i.unit(), found.get().unit()))
                .map(RecommendationInput.Intake::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return current.add(amount).compareTo(found.get().upperLimit()) > 0;
    }

    // [학습] ★ 기준 행 고르기. filter 네 개로 "해당되는 행"만 남기고, max로 그중 "가장 구체적인 행" 하나를 고른다.
    static Optional<Standard> select(String ingredientCode, String gender, Integer age, Set<String> conditions,
                                     List<Standard> standards) {
        return standards.stream()
                // [학습] 같은 성분인 행만.
                .filter(s -> s.ingredientCode().equals(ingredientCode))
                // [학습] 성별 무관이거나 내 성별인 행만.
                .filter(s -> Standard.ALL.equals(s.gender()) || Objects.equals(s.gender(), gender))
                // [학습] 나이를 모르면 나이 제한이 없는 행만, 알면 범위 안의 행만.
                .filter(s -> age == null ? s.ageMin() <= 0 && s.ageMax() == null
                        : age >= s.ageMin() && (s.ageMax() == null || age <= s.ageMax()))
                // [학습] 조건 없는 행이거나, 그 조건이 나에게 있는 행만. 비흡연자에게는 흡연자 행이 여기서 빠진다.
                .filter(s -> s.conditionCode() == null || conditions.contains(s.conditionCode()))
                // [학습] 구체적인 순서: 조건이 있는 행 > 성별이 정해진 행 > 나이 범위가 좁은 행.
                // [학습] 흡연자는 100mg 행과 135mg 행이 둘 다 남지만, 조건이 있는 135mg 행이 이긴다.
                .max(Comparator
                        .comparingInt((Standard s) -> s.conditionCode() != null ? 1 : 0)
                        .thenComparingInt(s -> Standard.ALL.equals(s.gender()) ? 0 : 1)
                        .thenComparingInt(s -> s.ageMax() == null ? Integer.MIN_VALUE : -(s.ageMax() - s.ageMin())));
    }

    // [학습] 대소문자와 앞뒤 공백을 무시하고 단위가 같은지 본다.
    static boolean sameUnit(String a, String b) {
        return a != null && b != null && a.strip().equalsIgnoreCase(b.strip());
    }

    // [학습] 설명 문구가 이미 있으면 쉼표로 잇는다.
    private static String join(String a, String b) {
        return a == null ? b : a + ", " + b;
    }
}
