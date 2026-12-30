package com.ucamp.app.domain.health.entity;

import java.util.Arrays;
import java.util.Optional;

// [학습] ========== 학습 10/49 · 2부 데이터 모양 (단계 사이를 오가는 객체) ==========
// [학습] [역할] 이 서비스가 다루는 성분의 전체 목록(24개). 여기에 없는 성분은 추천할 수 없다.
// [학습] [왜 중요한가] 한 enum이 세 곳에서 쓰여서 서로 어긋나지 않는다.
// [학습]   1) 프롬프트의 성분 목록  2) LLM 출력 스키마의 enum  3) 서버 검증의 "허용된 코드인가"
// [학습] 예: VITAMIN_C("비타민 C", "mg") → 코드 이름 VITAMIN_C, 화면 이름 "비타민 C", 기준 단위 "mg"
// [학습] [다음] 학습 11 RecommendationInputAssembler
// 성분 코드. backend/docs/supplement-recommendation/reference/domain-rules.md 1번 표 그대로
public enum IngredientCode {
    VITAMIN_C("비타민 C", "mg"),
    VITAMIN_A("비타민 A (레티놀)", "mcg RAE"),
    BETA_CAROTENE("베타카로틴", "mg"),
    VITAMIN_B1("비타민 B1 (티아민)", "mg"),
    VITAMIN_B12("비타민 B12", "mcg"),
    VITAMIN_D("비타민 D", "mcg"),
    VITAMIN_K("비타민 K", "mcg"),
    FOLATE("엽산", "mcg DFE"),
    MAGNESIUM("마그네슘", "mg"),
    IRON("철분", "mg"),
    CALCIUM("칼슘", "mg"),
    ZINC("아연", "mg"),
    POTASSIUM("칼륨", "mg"),
    ST_JOHNS_WORT("세인트존스워트", "-"),
    // V2.5 성분 확장 (STEP 16). 유산균은 억 CFU로 저장 (100억 CFU = 100)
    OMEGA3("오메가3 (EPA·DHA)", "mg"),
    PROBIOTICS("프로바이오틱스 (유산균)", "억 CFU"),
    CURCUMIN("커큐민 (강황)", "mg"),
    COQ10("코엔자임 Q10", "mg"),
    COLLAGEN("콜라겐", "mg"),
    GLUCOSAMINE("글루코사민", "mg"),
    NIACIN("나이아신 (비타민 B3)", "mg NE"),
    MILK_THISTLE("밀크씨슬 (실리마린)", "mg"),
    LUTEIN("루테인", "mg"),
    VITAMIN_B6("비타민 B6", "mg");

    // [학습] 한글 이름.
    private final String nameKo;
    // [학습] 기준 단위. "-"는 단위가 없다는 뜻이다.
    private final String unit;

    IngredientCode(String nameKo, String unit) {
        this.nameKo = nameKo;
        this.unit = unit;
    }

    public String getNameKo() {
        return nameKo;
    }

    public String getUnit() {
        return unit;
    }

    // [학습] 글자 → enum. 없는 코드면 빈 Optional. LLM이 만들어 낸 가짜 성분을 잡아낼 때 쓴다.
    public static Optional<IngredientCode> find(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(v -> v.name().equals(code)).findFirst();
    }
}
