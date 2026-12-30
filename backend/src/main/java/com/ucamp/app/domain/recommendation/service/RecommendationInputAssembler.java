package com.ucamp.app.domain.recommendation.service;

import com.ucamp.app.domain.health.entity.HealthProfile;
import com.ucamp.app.domain.health.dto.HealthProfileSnapshot;
import com.ucamp.app.domain.health.dto.MedicationEntry;
import com.ucamp.app.domain.health.entity.Drug;
import com.ucamp.app.domain.health.service.DrugService;
import com.ucamp.app.domain.health.service.HealthProfileService;
import com.ucamp.app.domain.recommendation.pipeline.RecommendationInput;
import com.ucamp.app.domain.survey.dto.SurveyResponseDetail;
import com.ucamp.app.domain.survey.dto.SurveyResponseDetail.AnswerValue;
import com.ucamp.app.domain.survey.entity.RespondentType;
import com.ucamp.app.domain.survey.entity.ResponseStatus;
import com.ucamp.app.domain.survey.entity.SurveyResponse;
import com.ucamp.app.domain.survey.repository.SurveyResponseRepository;
import com.ucamp.app.domain.survey.service.SurveyAnswerParser;
import com.ucamp.app.domain.survey.service.SurveyCodes;
import com.ucamp.app.domain.survey.service.SurveyQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;

// [학습] ========== 학습 11/49 · 3부 성분 고르기 ③ (입력을 모아 글로 바꾸고 LLM에 보내기) ==========
// [학습] [역할] 여러 테이블에 흩어진 정보를 RecommendationInput 하나로 조립한다. LLM과는 무관한 준비 작업이다.
// [학습] [입구가 두 개]
// [학습]   assemble(responseId)        : 설문 추천용. 설문 답이 우선, 빈 곳은 프로필로 채운다
// [학습]   assembleForMember(userId, …): 맞춤 질문용. 프로필이 중심이고 설문은 일부만 빌려 온다
// [학습] [읽는 법] 두 public 메서드의 builder 부분만 먼저 본다. 아래 private 메서드들은 "설문에서 값 하나 꺼내기" 도우미다.
// [학습] [다음] 학습 12 InputFormatter
/**
 * survey_responses 한 건 → 정규화 입력. 회원이면 설문에 없는 값을 프로필로 채운다.
 * 같은 값이 둘 다 있으면 설문 답이 우선 (제출 시 프로필도 같은 값으로 갱신되므로 보통 같다).
 */
@Component
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RecommendationInputAssembler {
    // [학습] 제출된 설문 응답을 읽는다.
    private final SurveyQueryService surveyQueryService;
    // [학습] 약·영양제처럼 글자로 저장된 답을 객체 목록으로 푼다.
    private final SurveyAnswerParser surveyAnswerParser;
    // [학습] 회원의 건강 프로필(흡연, 식단, 질환, 약 등)을 읽는다.
    private final HealthProfileService healthProfileService;
    // [학습] 약 번호로 약 이름과 계열(drugClass)을 찾는다.
    private final DrugService drugService;
    // [학습] 프로필에 성별·출생 연도가 없을 때 대신 찾아 주는 보조 도구.
    private final MemberDemographicsFallback demographicsFallback;
    // [학습] 예전에 낸 설문 응답을 찾는다.
    private final SurveyResponseRepository surveyResponseRepository;

    // [학습] 설문 추천용 조립. RecommendationService(학습 02)의 runPipeline()이 부른다.
    public RecommendationInput assemble(Long responseId) {
        SurveyResponseDetail detail = surveyQueryService.getResponseDetail(responseId);
        // [학습] 응답 종류가 MEMBER이고 회원 번호도 있어야 회원으로 본다.
        boolean member = detail.respondentType() == RespondentType.MEMBER && detail.userId() != null;
        // [학습] 비회원은 프로필이 없으므로 빈 프로필을 쓴다. 그러면 아래 코드가 null 걱정 없이 똑같이 동작한다.
        HealthProfileSnapshot profile = member ? healthProfileService.getSnapshot(detail.userId())
                : HealthProfileSnapshot.empty();

        // [학습] code(설문, 질문, 프로필, 프로필 키): 설문 답이 있으면 그 값, 없으면 프로필 값.
        String gender = code(detail, SurveyCodes.GENDER, profile, HealthProfile.KEY_GENDER);
        Integer bYear = birthYear(detail, profile);
        if (member) {
            if (gender == null) gender = demographicsFallback.resolveGenderCode(detail.userId());
            if (bYear == null) bYear = demographicsFallback.resolveBirthYear(detail.userId());
        }

        RecommendationInput.RecommendationInputBuilder b = RecommendationInput.builder()
                .respondentType(member ? RecommendationInput.MEMBER : RecommendationInput.GUEST)
                .gender(gender)
                .birthYear(bYear)
                .smoking(code(detail, SurveyCodes.SMOKING, profile, HealthProfile.KEY_SMOKING))
                .drinking(code(detail, SurveyCodes.DRINKING, profile, HealthProfile.KEY_DRINKING))
                .caffeine(code(detail, SurveyCodes.CAFFEINE, profile, HealthProfile.KEY_CAFFEINE))
                .dietType(code(detail, SurveyCodes.DIET, profile, HealthProfile.KEY_DIET_TYPE))
                .sunExposure(code(detail, SurveyCodes.SUN, profile, HealthProfile.KEY_SUN_EXPOSURE))
                .height((BigDecimal) profile.value(HealthProfile.KEY_HEIGHT))
                .weight((BigDecimal) profile.value(HealthProfile.KEY_WEIGHT))
                .sleep(code(detail, SurveyCodes.SLEEP, null, null))
                .fatigue(code(detail, SurveyCodes.FATIGUE, null, null))
                .goals(codes(detail, SurveyCodes.GOAL))
                .currentIntake(intake(detail))
                .responseId(responseId)
                .userId(detail.userId());

        if (member) {
            // [학습] 회원만: 임신·질환·약을 채운다.
            b.pregnancy(code(detail, SurveyCodes.PREGNANCY, null, null))
                    .conditions(conditions(detail, profile))
                    .medications(medications(detail, profile));
        } else {
            // [학습] 비회원에게는 질환·약·임신을 묻지 않으므로 빈 목록으로 둔다. 대신 비회원 전용 금기 규칙(GUEST)이 더 보수적으로 막는다.
            b.conditions(List.of()).medications(List.of());
        }
        return b.build();
    }

    // [학습] 맞춤 질문용 조립. PersonalizedSessionService(학습 36)와 PersonalizedRecommendationService(학습 49)가 부른다. 그쪽의 profile 변수에 담기는 값이 이것이다.
    // [학습] pregnancy는 프로필에 없고 이번 회차의 고정 질문에서 받은 답이라 매개변수로 받는다 (아직 모르면 null).
    /**
     * V2 정밀 추천·맞춤 질문용: 설문 없이 회원 프로필 스냅샷 + 회차의 임신 답으로 조립한다 (설계 7-1).
     * 프로필에 없는 값(수면, 피로, 목표, 현재 섭취 영양제)은 비워 둔다. 맞춤 답변(personalizedAnswers)이 이 역할을 한다.
     */
    public RecommendationInput assembleForMember(Long userId, String pregnancy) {
        HealthProfileSnapshot profile = healthProfileService.getSnapshot(userId);
        // [학습] 비회원으로 냈던 설문이 이 계정에 연결돼 있으면 가져온다. 수면·피로·목표를 여기서 빌린다.
        SurveyResponse linkedGuest = surveyResponseRepository
                .findFirstByUser_IdAndRespondentTypeOrderBySubmittedAtDesc(userId, RespondentType.GUEST)
                .orElse(null);
        SurveyResponseDetail guestV1 = linkedGuest == null ? null
                : surveyQueryService.getResponseDetail(linkedGuest.getResponseId());
        // [학습] 회원이 낸 설문 중 "먹고 있는 영양제"에 답한 가장 최근 것. 현재 섭취량을 여기서 가져온다.
        SurveyResponse latestMemberIntake = surveyResponseRepository.findLatestWithAnswer(
                userId, RespondentType.MEMBER, ResponseStatus.SUBMITTED,
                SurveyCodes.SUPPLEMENTS, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
        SurveyResponseDetail memberIntake = latestMemberIntake == null ? null
                : surveyQueryService.getResponseDetail(latestMemberIntake.getResponseId());
        // [학습] 프로필 값이 먼저이고, 없으면 보조 값을 찾는다.
        String gender = profileCode(profile, HealthProfile.KEY_GENDER);
        if (gender == null) gender = demographicsFallback.resolveGenderCode(userId);
        Integer bYear = profile.value(HealthProfile.KEY_BIRTH_YEAR) == null ? null
                : ((BigDecimal) profile.value(HealthProfile.KEY_BIRTH_YEAR)).intValue();
        if (bYear == null) bYear = demographicsFallback.resolveBirthYear(userId);
        return RecommendationInput.builder()
                .respondentType(RecommendationInput.MEMBER)
                .gender(gender)
                .birthYear(bYear)
                .smoking(profileCode(profile, HealthProfile.KEY_SMOKING))
                .drinking(profileCode(profile, HealthProfile.KEY_DRINKING))
                .caffeine(profileCode(profile, HealthProfile.KEY_CAFFEINE))
                .dietType(profileCode(profile, HealthProfile.KEY_DIET_TYPE))
                .sunExposure(profileCode(profile, HealthProfile.KEY_SUN_EXPOSURE))
                .height((BigDecimal) profile.value(HealthProfile.KEY_HEIGHT))
                .weight((BigDecimal) profile.value(HealthProfile.KEY_WEIGHT))
                .pregnancy(pregnancy)
                .conditions(profile.conditions())
                .medications(profileMedications(profile))
                .sleep(guestV1 == null ? null : code(guestV1, SurveyCodes.SLEEP, null, null))
                .fatigue(guestV1 == null ? null : code(guestV1, SurveyCodes.FATIGUE, null, null))
                .goals(guestV1 == null ? List.of() : codes(guestV1, SurveyCodes.GOAL))
                // [학습] 우선순위: 회원 설문의 섭취량 → 비회원 때 설문 → 없음(빈 목록)
                .currentIntake(memberIntake != null ? intake(memberIntake)
                        : guestV1 == null ? List.of() : intake(guestV1))
                .userId(userId)
                .build();
    }

    // [학습] 프로필에서 값 하나를 글자로 꺼낸다. 없으면 null
    private static String profileCode(HealthProfileSnapshot profile, String key) {
        Object v = profile.value(key);
        return v == null ? null : v.toString();
    }

    // [학습] 프로필의 약 목록을 Medication으로 바꾼다. 약 마스터에 있으면 정식 이름, 없으면 사용자가 적은 이름을 쓴다.
    private static List<RecommendationInput.Medication> profileMedications(HealthProfileSnapshot profile) {
        return profile.medications().stream()
                .map(m -> new RecommendationInput.Medication(m.drugId(), m.drugClass(),
                        m.drugId() != null ? m.drugName() : m.unmatchedName()))
                .toList();
    }

    // [학습] 선택형 답 하나를 꺼낸다. 설문 답 → 프로필 값 → null 순서.
    private static String code(SurveyResponseDetail detail, String questionCode, HealthProfileSnapshot profile,
                               String profileKey) {
        AnswerValue a = detail.answer(questionCode);
        if (a != null && a.firstCode() != null) {
            return a.firstCode();
        }
        if (profile == null || profileKey == null) {
            return null;
        }
        Object v = profile.value(profileKey);
        return v == null ? null : v.toString();
    }

    // [학습] 출생 연도는 숫자라서 따로 처리한다. 순서는 위와 같다.
    private static Integer birthYear(SurveyResponseDetail detail, HealthProfileSnapshot profile) {
        AnswerValue a = detail.answer(SurveyCodes.BIRTH);
        if (a != null && a.valueNumber() != null) {
            return a.valueNumber().intValue();
        }
        Object v = profile.value(HealthProfile.KEY_BIRTH_YEAR);
        return v == null ? null : ((BigDecimal) v).intValue();
    }

    // [학습] 여러 개 고르는 답(예: 원하는 효과)을 목록으로 꺼낸다.
    private static List<String> codes(SurveyResponseDetail detail, String questionCode) {
        AnswerValue a = detail.answer(questionCode);
        return a == null ? List.of() : List.copyOf(a.valueCodes());
    }

    // [학습] 질환 목록. 설문에서 "없음"(NONE)을 골랐으면 그 항목은 걸러 내서 빈 목록이 된다.
    // [학습] 설문에 이 질문의 답이 아예 없을 때만 프로필을 본다. "없음이라고 답함"과 "답한 적 없음"을 구분하는 것이다.
    private static List<String> conditions(SurveyResponseDetail detail, HealthProfileSnapshot profile) {
        AnswerValue a = detail.answer(SurveyCodes.CONDITIONS);
        if (a != null) {
            return a.valueCodes().stream().filter(c -> !SurveyCodes.NONE.equals(c)).toList();
        }
        return profile.conditions();
    }

    // [학습] 설문의 약 답을 푼다. 약 번호로 약 마스터를 찾아 계열(drugClass)을 붙이는 것이 핵심이다. 계열이 있어야 금기 규칙이 걸린다.
    private List<RecommendationInput.Medication> medications(SurveyResponseDetail detail, HealthProfileSnapshot profile) {
        AnswerValue a = detail.answer(SurveyCodes.MEDICATIONS);
        if (a == null || a.valueText() == null) {
            return profileMedications(profile);
        }
        List<MedicationEntry> entries = surveyAnswerParser.parseMedications(a.valueText());
        Map<String, Drug> drugs = drugService.findByIds(entries.stream()
                .map(MedicationEntry::drugId).filter(Objects::nonNull).toList());
        return entries.stream()
                .map(e -> {
                    Drug d = e.drugId() == null ? null : drugs.get(e.drugId());
                    return d == null
                            ? new RecommendationInput.Medication(null, null, e.name())
                            : new RecommendationInput.Medication(d.getDrugId(), d.getDrugClass(), d.getName());
                })
                .toList();
    }

    // [학습] "먹고 있는 영양제" 답을 (성분, 양, 단위) 목록으로 푼다.
    private List<RecommendationInput.Intake> intake(SurveyResponseDetail detail) {
        AnswerValue a = detail.answer(SurveyCodes.SUPPLEMENTS);
        if (a == null || a.valueText() == null) {
            return List.of();
        }
        return surveyAnswerParser.parseSupplements(a.valueText()).stream()
                .map(s -> new RecommendationInput.Intake(s.ingredient(), s.amount(), s.unit()))
                .toList();
    }
}
