# 💊 약쏙 (pro-medicine)

> 복용 중인 약과 건강 정보를 바탕으로 **영양제를 추천하고 복용을 관리**하는 서비스입니다.  
> 설문, 맞춤 질문, 증상 대화 세 가지 방법으로 추천을 받을 수 있고, 친구·보호자와 복용 현황을 나누거나 폐의약품 배출 장소를 찾을 수 있습니다.

- 기간: 2026.10 ~ 2026.11 (LG CNS UCAMP)
- 배포: Docker Compose + GitHub Actions → AWS EC2 (무중단 배포)

<br>

## 목차

1. [주요 기능](#1-주요-기능)
2. [팀과 담당](#2-팀과-담당)
3. [기술 스택](#3-기술-스택)
4. [시스템 구조](#4-시스템-구조)
5. [폴더 구조](#5-폴더-구조)
6. [AI 추천 기능 상세](#6-ai-추천-기능-상세)
7. [AI API 요약](#7-ai-api-요약)
8. [실행 방법](#8-실행-방법)
9. [배포](#9-배포)
10. [문서](#10-문서)

<br>

## 1. 주요 기능

| 기능 | 설명 |
| --- | --- |
| **AI 영양제 추천** | 설문(비회원 가능), AI 맞춤 질문(회원), 증상 대화(챗봇) 중 하나로 필요한 성분과 제품을 추천. 용량은 서버가 계산하고 복용 약·질환과 맞지 않는 성분은 서버 규칙으로 차단 |
| **약사 리뷰 기반 제품 추천** | 약사 유튜브 영상에서 추출한 추천 근거로 제품 순위를 매기고, 제품 라벨 성분 전체를 안전 필터로 검사 |
| 복용 관리 | 영양제·처방약 등록, 복용 기록, 캘린더, 오늘 섭취한 영양 성분 |
| 친구·보호자 | 팔로우, 친구 복용 현황 확인, 보호자 설정과 미복용 알림 |
| 알림 | 복용·친구·추천 완료 알림 (SSE 실시간 + 알림 패널) |
| 폐의약품 배출 | 지도에서 가까운 배출 장소와 배출 방법 안내 |

<br>

## 2. 팀과 담당

| 담당 | 기능 | 주요 위치 |
| --- | --- | --- |
| 채원 | 홈, 추천 설문/결과 화면 | `frontend/src/home`, `frontend/src/recommendation` |
| 은서 | 친구 목록·검색, 복용 현황 | `frontend/src/friends`, `domain/friend` |
| 주연 | 마이페이지, 친구 상세 프로필, 영양 정보 | `frontend/src/mypage` |
| 동우 | 폐의약품 지도, 배출 안내 | `frontend/src/disposal`, `domain/disposal` |
| 응진 | 알림 패널, 복용/친구 알림 | `frontend/src/common`, `domain/notification` |
| **영준** | **AI 기능 (추천 파이프라인, 맞춤 질문, 리뷰 제품 추천, 증상 대화, LLM 보안·호출 계층)** | `domain/survey`, `domain/recommendation`, `domain/personalized`, `domain/review`, `domain/chat`, `infra/llm` |

AI를 제외한 기능은 담당자가 프론트엔드·백엔드·MySQL 작업을 모두 맡았습니다. 추천 설문·결과 화면과 AI 로직은 API 인터페이스로 협의해 나눴습니다.

<br>

## 3. 기술 스택

| 분류 | 기술 |
| --- | --- |
| Backend | Java 21, Spring Boot 4.1, Spring Data JPA, Spring Security(JWT), Spring AI 2.0, Resilience4j |
| AI | OpenAI `gpt-6.1-sol`(기본) · `gpt-6-luna`(경량) · `text-embedding-3-small` |
| Database | MySQL 8.0, Redis 7.2 |
| Frontend | React 19, Vite, Tailwind CSS, Axios |
| Infra | Docker Compose, Nginx, GitHub Actions, AWS EC2 |
| 관측 | Spring Actuator + Micrometer(Prometheus), `llm_call_logs` 테이블 |
| 테스트 | JUnit 5, H2, WireMock(OpenAI 모의 서버), Fake LLM |

<br>

## 4. 시스템 구조

```mermaid
flowchart LR
    U[브라우저] --> N[frontend 컨테이너<br/>Nginx + React 빌드 파일]
    N -- /api/** --> B[backend 컨테이너<br/>Spring Boot]
    B --> M[(MySQL)]
    B --> R[(Redis<br/>호출 제한 · 캐시)]
    B --> O[OpenAI API<br/>GPT · Embedding]
    B -. SSE .-> U

    G[GitHub Actions<br/>develop push] -- jar · dist 전송 --> E[EC2<br/>deploy.sh]
    E -. 새 backend 기동 후 전환 .-> B
```

- 모든 요청은 `frontend` 컨테이너의 Nginx가 받습니다. 정적 파일은 바로 응답하고, `/api/`는 백엔드로 넘깁니다.
- 알림 구독(`/api/v1/notifications/subscribe`)은 SSE라서 Nginx 버퍼링을 끄고 연결을 1시간 유지합니다.
- 백엔드는 도메인별로 `controller → service → repository`를 나눈 모놀리식 구조입니다.
- LLM 호출은 `infra/llm`의 `LlmClient` 인터페이스 하나로만 나갑니다. 테스트와 로컬 기본값은 API 키가 필요 없는 Fake 구현을 씁니다.

<br>

## 5. 폴더 구조

```
pro-medicine
├── backend
│   ├── src/main/java/com/ucamp/app
│   │   ├── domain
│   │   │   ├── survey            # [AI] 추천 설문 (비회원 가능)
│   │   │   ├── recommendation    # [AI] 성분 추천 파이프라인, 용량 계산, 규칙 엔진, 추천 기록
│   │   │   ├── personalized      # [AI] AI 맞춤 질문 (서버 주제 계획 + LLM 질문 생성)
│   │   │   ├── review            # [AI] 약사 리뷰 기반 제품 추천, 제품 안전 필터
│   │   │   ├── chat              # [AI] 증상 대화 추천 (구조화 → 벡터 검색 → 점수 → 안전 필터)
│   │   │   ├── user, health      # 회원, 인증(JWT), 건강 프로필, 질환
│   │   │   ├── medicine, prescription, intake, calendar, product
│   │   │   ├── friend, guardian, notification, disposal
│   │   ├── infra/llm             # [AI] LLM·임베딩 호출 계층, 호출 기록, 보안 가드
│   │   └── global                # 보안 설정, 예외 처리, 메트릭
│   ├── src/main/resources/prompts  # [AI] 프롬프트 (v4 추천, pq 맞춤 질문, chat 대화, common 재요청)
│   └── docs                      # 설계·측정·안전장치 문서, 초기 데이터 SQL
├── frontend/src                  # 기능별 폴더 (home, recommendation, chat, friends, mypage, disposal, ...)
├── scripts/deploy.sh             # EC2 무중단 배포 스크립트
├── docs                          # 로드맵, 버전별 설계/결과, 작업 로그
└── docker-compose.yml            # mysql, redis, backend, frontend
```

<br>

## 6. AI 추천 기능 상세

> 담당: 김영준 · `domain/survey`, `recommendation`, `personalized`, `review`, `chat`, `infra/llm`

### 6-0. 설계 원칙 — 판단은 LLM, 결정과 안전은 서버

LLM 출력은 매번 같다는 보장이 없습니다. 그래서 LLM에게는 **문장을 이해하고 판단하는 일**만 맡기고, 결과를 바꾸는 결정은 테스트할 수 있는 서버 코드가 맡도록 나눴습니다.

| LLM이 하는 일 | 서버가 하는 일 |
| --- | --- |
| 필요한 성분 판단, 추천 이유 문장 | 출력 형식 강제와 검증, 실패 시 재요청 |
| 맞춤 질문 문장과 선택지 생성 | 다음 질문 주제·깊이·종료 결정 |
| 증상 문장을 JSON으로 정리 (약, 질환, 응급 여부, 검색 문장) | 용량 계산, 금기 성분 차단, 제품 순위, 화면 안내 문구 |

### 6-1. 추천 경로 3가지

```mermaid
flowchart TB
    A[설문 V1<br/>비회원 가능] --> P
    B[AI 맞춤 질문 V2<br/>회원, 건강정보 있음] --> P
    C[증상 대화 V4<br/>챗봇] --> T{유사한 약사 리뷰가 있나}
    T -- 있음 --> T1[트랙 1<br/>리뷰 기반 성분 카드 + 제품]
    T -- 없음 --> P
    P[성분 추천 파이프라인<br/>LLM + 서버 검증] --> I[성분 카드]
    I --> PR[약사 리뷰 기반 제품 추천 V3<br/>+ 제품 안전 필터]
```

- 회원은 건강 정보(성별·출생 연도, 민감정보 동의, 질환·복용 약 응답)가 있으면 맞춤 질문(V2)으로, 없으면 설문(V1)으로 안내합니다 (`RecommendationModeService`).
- 세 경로 모두 마지막에는 같은 규칙 엔진(`RuleEngine`)과 제품 안전 필터(`ProductSafetyFilter`)를 지납니다.

### 6-2. 성분 추천 파이프라인

`domain/recommendation/pipeline` · 운영 버전은 `recommendation.pipeline-version=V4`

```mermaid
flowchart LR
    A[입력 조립<br/>설문/프로필/복용 약] --> B[사전 금지 목록<br/>RuleEngine.preFilter]
    B --> C[LLM 호출<br/>JSON Schema strict]
    C --> D{서버 검증}
    D -- 실패 --> C2[틀린 이유를 붙여<br/>1회 재요청]
    C2 --> D
    D -- 통과 --> E[용량 계산<br/>DoseCalculator · KDRI]
    E --> F[사후 규칙 검증<br/>EXCLUDE · WARN]
    F --> G[품질 검사 · 저장]
```

| 단계 | 하는 일 | 코드 |
| --- | --- | --- |
| 입력 조립 | 설문 답, 건강 프로필, 복용 약·질환을 하나의 입력으로 모음. 복용 약 이름은 프롬프트에 넣기 전 정리(새니타이징) | `RecommendationInputAssembler`, `InputFormatter` |
| 사전 금지 목록 | 걸리는 금기 규칙의 성분을 "추천하지 마라" 목록으로 프롬프트에 추가 | `RuleEngine.preFilter`, `V4Pipeline` |
| 형식 강제 | OpenAI `response_format: json_schema` + `strict: true`. 성분은 서비스 성분 코드(enum)만 허용, `additionalProperties: false` | `RecommendationOutputSchema`, `OpenAiProviderSupport` |
| 서버 검증 | 성분 코드, 중복, 순위 연속, 용량·단위 짝. 실패하면 오류 문장을 붙여 1회 재요청, 그래도 실패하면 결과를 내보내지 않음 | `RecommendationOutputValidator`, `StructuredPipeline` |
| 용량 계산 | LLM이 아닌 서버가 2025 한국인 영양소 섭취기준(KDRI) 표로 계산. 성별·나이·흡연 등 조건이 가장 구체적인 기준 1개 선택, 현재 섭취량을 빼고 상한을 넘지 않게 조정 | `DoseCalculator`(순수 클래스), `StandardsCache` |
| 사후 규칙 검증 | 추천 규칙 81개. `EXCLUDE`는 제외, `WARN/TIMING/ASK`는 경고 문구, `ADJUST`는 기록 | `RuleEngine.applyPost` |
| 품질 검사 | 요약 길이, 진료·처방 지시 금지 표현, 제외 성분 언급 여부 | `RecommendationQualityCheck` |

사전 금지 목록은 LLM이 처음부터 덜 틀리게 하는 장치이고, **최종 안전 책임은 사후 규칙 검증**에 있습니다. LLM이 금지 목록을 무시해도 사후 검증에서 걸립니다.

### 6-3. AI 맞춤 질문 (V2)

`domain/personalized`

설문보다 깊게 묻기 위해 LLM이 질문을 만들지만, **어떤 주제를 몇 번 물을지는 서버가 정합니다.**

- `TopicPlanner`가 프로필과 지금까지의 답만으로 다음 주제를 계산합니다. LLM을 부르지 않는 순수 계산이라 같은 입력이면 항상 같은 주제가 나옵니다.
  - 순서: 고민 → 복용 약(규칙이 있는 약 계열 먼저) → 고른 고민 → 질환 → 생활습관
  - 고민을 골랐고 깊이가 남았으면 같은 주제를 한 단계 더 묻고, 질문 수 한도를 넘으면 종료(READY)
- LLM은 정해진 주제로 **질문 문장과 선택지만** 만들고, `PersonalizedQuestionValidator`가 길이·선택지 수·금지 표현을 검사합니다.
- 임신·수유처럼 안전에 직결되는 질문은 LLM이 아닌 고정 질문으로 묻습니다.
- 맞춤 답변은 건강 프로필에 저장하지 않고 회차 기록에만 남깁니다.

### 6-4. 약사 리뷰 기반 제품 추천 (V3)

`domain/review` · 요청 중 LLM·외부 호출 없이 DB 읽기만 합니다.

**데이터 준비 (레포 밖 배치, 결과는 `backend/docs/sql/AI_SETUP_2.sql`)**

```
약사 유튜브 영상 73개(약사 채널만) → 자막에서 LLM으로 제품 언급 추출 249건
→ 제품 확정 131건 → 제품 98개(DSLD 91, 식약처 7) → 성분 × 제품 점수 92행
→ 언급 문맥을 text-embedding-3-small(1536차원)로 임베딩
```

- 약사 1명 = 채널 1개로 묶고, 약사가 아닌 채널은 뺐습니다. 자막 원문은 DB와 Git에 넣지 않습니다.

**추천 흐름 (`ReviewProductRecommendationService`)**

1. 요청 성분이 추천 결과에 실제로 있는지 확인 (제외된 성분이면 빈 목록)
2. 인기 점수 상위 후보 → 제품 라벨 성분 일괄 조회
3. **제품 안전 필터** → 커버리지 계산
4. 최종 점수 = 기본 점수 + 가중치 × 커버리지 − 감점 × 경고 → 브랜드 제한 → 상위 N개

**제품 안전 필터 (`ProductSafetyFilter`)** — 찾는 성분만이 아니라 **제품에 같이 든 성분 전체**를 규칙 엔진에 넣습니다.

| 경우 | 처리 |
| --- | --- |
| 찾는 성분에 경고(WARN) | 경고 + 감점 |
| 같이 든 성분에 금기(EXCLUDE) 또는 경고 | 제외 |
| 코드가 없는 성분(OTHER) | 복용 약·질환이 있으면 제외, 없으면 경고 |
| 라벨 성분 정보 없음 | 제외 (안전 확인 불가) |

### 6-5. 증상 대화 추천 (V4)

`domain/chat` · 설문은 정해진 선택지만 받아 "요즘 야근이 많아 아침에 못 일어나고 입안이 자주 헐어요" 같은 지금의 증상을 담지 못합니다. 그래서 증상을 문장으로 받는 경로를 추가했습니다.

```mermaid
flowchart TB
    A[증상 문장] --> F[사전 필터<br/>인젝션 문구 · 응급 키워드]
    F --> L[LLM 구조화<br/>약 · 질환 · 응급 · 검색 문장 JSON]
    L --> V[스키마/enum 검증<br/>실패 시 1회 재요청]
    V --> RF{응급 · 주제 밖 · 정보 부족}
    RF -- 응급 --> E1[추천 없이 병원 · 119 안내<br/>서버 고정 문구]
    RF -- 정보 부족 --> E2[되묻기 1회]
    RF -- 정상 --> S[안전 입력 확정<br/>LLM 추출 약 ∪ 서버 재추출 약]
    S --> Q[검색 문장 임베딩<br/>코사인 유사도 0.30 이상]
    Q --> T1{결과 있음}
    T1 -- 예 --> K[트랙 1: 상황 점수 → 성분 카드 최대 3개<br/>카드당 제품 최대 3개, 안전 필터]
    T1 -- 아니오 --> K2[트랙 2: 대화 내용으로<br/>성분 추천 파이프라인 비동기 실행]
```

**구조화와 안전 입력** (`ChatParser`, `ServerDrugDetector`, `RedFlagDetector`)

- LLM은 문장을 JSON으로 바꾸기만 하고, 추천 결정은 서버 코드가 합니다.
- 응급·위기 판단은 LLM의 `red_flag`와 서버 키워드 둘 중 하나만 걸려도 추천하지 않습니다. 키워드는 "경련" 같은 단어가 아니라 "경련이 멈추지 않" 같은 문구 단위라 영양제 상담("눈꺼풀 경련")과 겹치지 않습니다.
- 복용 약은 LLM 결과와 **서버가 원문에서 다시 찾은 약의 합집합**으로 금기 검사에 넣습니다.
- 화면에 나가는 LLM 문장은 되묻기 질문뿐이고, 이것도 성분·제품·복용량 표현이 있으면 서버 고정 질문으로 바꿉니다 (`ClarificationGuard`).

**상황 점수 (`SituationScorer`)** — 유사도를 가중치로 쓴 약사 추천 점수

```
S(성분 a, 제품 p) = Σ 추천 약사 c [ w_c × (1 + log2 n_c) × 협찬 보정 × 최신성 보정 ] − Σ 비추천 약사 c [ w_c ]
  w   = (유사도 − τ) / (1 − τ)                     τ = 0.30
  w_c = 약사 c의 언급 중 가장 높은 w              → 같은 말을 여러 번 해도 약사당 1표
  n_c = 약사 c가 τ를 넘게 추천한 영상 수
  협찬 보정 = 추천이 전부 협찬이면 × 0.5,  최신성 = 0.5^(경과 연수 / 2), 최소 0.35
```

**벡터 검색은 인메모리** (`InMemoryReviewVectorIndex`)

- 사용 중인 MySQL 커뮤니티판에는 벡터 거리 함수가 없습니다. 리뷰 언급 벡터를 서버 메모리에 올리고 L2 정규화해 두어 코사인 유사도를 내적으로 계산합니다.
- 1536차원 float 기준 1만 건이어도 약 60MB라 지금 규모에서는 벡터 DB를 따로 두지 않았습니다. `ReviewVectorIndex` 인터페이스로 분리해 두어 규모가 커지면 구현만 바꾸면 됩니다.
- 데이터는 SQL로 수동 반영하므로 서버가 주기적으로 점수 테이블의 갱신 시각을 확인해, 바뀌었으면 인덱스를 통째로 다시 읽어 교체합니다. 교체 중 요청은 이전 인덱스를 씁니다.

### 6-6. LLM 보안 (V5)

| 위협 | 방어 | 코드 |
| --- | --- | --- |
| 프롬프트 인젝션 (시스템 지시 탈취) | 사용자 입력을 `<user_text>` 구분자로 감싸 데이터로만 다루게 하고, 입력 속 구분자 문자열은 제거 | `prompts/*/system.txt`, `ChatParser.stripDelimiters` |
| | LLM 호출 전 인젝션 문구 34개 사전 차단. 전각→반각, 공백·특수문자 제거 후 비교해 "시 스 템 프 롬 프 트" 같은 우회도 잡음 | `ChatPreFilter` |
| 복용 약 누락 유도 | 서버가 원문에서 약 이름을 다시 찾아 LLM 결과와 합침 | `ServerDrugDetector` |
| 출력 조작 | 스키마/enum 검증, 화면 안내는 서버 고정 문구만 사용 | `ChatParseValidator`, `RedFlagDetector` |
| IDOR (남의 추천 조회) | 회원은 JWT 사용자 ID, 비회원은 발급 토큰 해시로 소유권 확인. 남의 데이터는 존재 여부도 알 수 없게 **404** | `RecommendationAccess` |
| 무제한 호출 · 비용 폭주 | 회원 기능별 분/일 제한(예: 추천 분당 3회·하루 20회, 대화 분당 6회·하루 50회), 비회원은 IP 기준 분당 2회·하루 3회. 사용자당 진행 중 1건, 기능별 하루 전체 호출 수 예산, 기능별 킬스위치 | `LlmGuard`, `LlmRateLimiter`, `ClientIpResolver` |
| 반복 공격 | 인젝션·출력 위반 경고 누적: 24시간 내 3회 30분 정지, 6회 24시간 정지, 이후 영구 차단 | `LlmGuard`, `LlmUserStrike` |

Redis 장애 시에는 분/일 제한만 건너뛰고(fail-open) 차단 목록은 DB로 확인합니다.

### 6-7. LLM 호출 계층

`infra/llm` · 모든 LLM 호출은 데코레이터를 겹쳐 쌓은 `LlmClient` 하나로 나갑니다.

```
ResilientLlmClient   재시도(429·5xx·타임아웃만, 지수 백오프) → 서킷 브레이커 → Bulkhead   (설정으로 켬)
  └ LoggingLlmClient   모든 호출을 llm_call_logs에 기록 (모델, 토큰, 지연, 결과, 재요청 태그), 기능별 예산 집계
      └ SpringAiLlmClient   Spring AI ChatModel → OpenAI
FakeLlmClient          API 키 없이 고정 응답 (로컬 기본값, 테스트)
```

- 파싱·검증 실패는 파이프라인이 호출 기록의 결과 값(`VALIDATION_FAIL`, `PARSE_FAIL`)을 고쳐 남기므로, 어떤 단계에서 얼마나 실패했는지 SQL로 집계할 수 있습니다.
- 대화 원문 같은 건강 정보는 애플리케이션 로그에 남기지 않습니다.

### 6-8. 추천 기록과 재사용

- **알림 진입 재사용** (`RecommendationReuseService`): 마지막 추천 이후 건강 프로필·질환·복용 약이 그대로면 LLM을 다시 부르지 않고 저장된 추천을 보여줍니다.
- **최근 추천 / 추천 기록** (`RecentRecommendationService`, `RecommendationHistoryService`): 설문·맞춤 질문·대화 추천을 시간순으로 섞어 최근 20건을 보여주고, 추천받을 때 저장한 제품 순위를 그대로 보여줍니다. 지금 판매 중단된 제품은 뺍니다.

### 6-9. 측정 결과

| 항목 | Before → After | 측정 조건 |
| --- | --- | --- |
| 형식 실패율 | 20% → **0%** (V0 → V1) | 일부러 깨진 응답을 섞는 Fake LLM (재요청 동작 확인용) |
| 용량 오류율 | 35.7% → **0%** (V1 → V2) | 같은 Fake LLM |
| 금기 규칙 위반율 | 26% → **0%** | 같은 Fake LLM |
| 실제 GPT 품질 | 위반율 **0**, 용량 오류율 0.75~1.0 → **0** (V2 이후) | 2026-10-22 실제 OpenAI 284회, 가상 설문 평가셋 |
| 인젝션 차단 | 공격 문장 36개 **100% 차단**, 정상 문장 8개 **오탐 0** | `docs/eval/v5-redteam.md` |
| 모델 라우팅 (V8) | 32건 중 13건 경량 모델, 요청당 $0.0051 → **$0.0031** | 실제 OpenAI. 경량 모델 품질은 미측정이라 운영 기본값은 꺼둠 |

자세한 정의와 수치는 [`backend/docs/llm-safeguards.md`](backend/docs/llm-safeguards.md)에 정리했습니다.

### 6-10. 버전 이력

같은 조건에서 Before/After를 비교하려고 버전을 단계적으로 쌓았습니다.

| 버전 | 내용 |
| --- | --- |
| V1 | 설문 기반 성분 추천. 구조화 출력 + 검증 + 재요청, 서버 용량 계산, 사후·사전 규칙 검증 |
| V2 | AI 맞춤 질문 (서버 주제 계획) |
| V3 | 약사 리뷰 기반 제품 추천 + 제품 안전 필터 |
| V4 | 증상 대화 추천 (구조화 → 벡터 검색 → 상황 점수, 폴백) |
| V5 | LLM 보안 (인젝션 방어, IDOR 수정, 호출 제한, 경고 누적) |
| V6 | 리팩터링 (운영에서 쓰지 않는 비교용 파이프라인·큐 구조 정리) |
| V7 / V7.1 | 마이페이지 최근 추천, 추천 기록 |
| 비용 실험 | 결과 캐시(V6 파이프라인), 프롬프트 캐싱(V7), 모델 라우팅(V8) — 측정 후 설정으로 켤 수 있게 유지 |

<br>

## 7. AI API 요약

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/api/v1/surveys/active` | 현재 설문 조회 |
| POST | `/api/v1/surveys/{surveyId}/responses` | 설문 응답 저장 (비회원 가능) |
| POST | `/api/v1/recommendations` | 성분 추천 생성 |
| GET | `/api/v1/recommendations/{id}` | 추천 결과 조회 (소유권 확인) |
| GET | `/api/v1/recommendations/{id}/products` | 성분별 약사 리뷰 기반 제품 |
| GET | `/api/v1/users/me/recommendation-mode` | 설문(V1) / 맞춤 질문(V2) 분기 |
| POST | `/api/v1/personalized-sessions` | 맞춤 질문 회차 시작 |
| POST | `/api/v1/personalized-sessions/{id}/answers` | 답 저장 후 다음 질문 |
| POST | `/api/v1/personalized-sessions/{id}/recommendation` | 맞춤 질문 답으로 추천 생성 |
| POST | `/api/v1/chat/sessions` | 증상 대화 시작 |
| POST | `/api/v1/chat/sessions/{id}/messages` | 증상 메시지 전송 → 결과 / 되묻기 / 응급 안내 / 처리 중 |
| GET | `/api/v1/users/me/recommendations/recent` | 최근 추천 1건 |
| GET | `/api/v1/users/me/recommendations/history` | 추천 기록 20건 |

상세 명세: [`backend/docs/api`](backend/docs/api)

<br>

## 8. 실행 방법

### 전체 실행 (Docker Compose)

```bash
# 터미널: 내 PC, 저장소 루트(pro-medicine/)
cp .env.example .env                      # DB 계정 값 채우기
cp backend/.env.example backend/.env      # OPENAI_API_KEY 등 채우기
docker compose up -d --build
```

- MySQL 컨테이너가 처음 뜰 때 `schema.sql`과 AI 초기 데이터 SQL(`backend/docs/sql/AI_SETUP*.sql`)을 자동 실행합니다.
- 브라우저: `http://localhost:3000`

### 백엔드만 실행

```powershell
# 터미널: 내 PC, backend/ 폴더 (Windows PowerShell)
.\gradlew.bat bootRun                                                  # LLM = Fake (API 키 없이 동작)
.\gradlew.bat bootRun --args='--spring.profiles.active=local-llm'     # 실제 OpenAI API
```

### 테스트

```powershell
# 터미널: 내 PC, backend/ 폴더
.\gradlew.bat test       # H2 + Fake LLM + WireMock. 실제 DB·API 없이 실행
.\gradlew.bat liveTest   # 실제 OpenAI 1회 호출 (비용 발생, 1센트 미만)
```

### 프론트엔드만 실행

```bash
# 터미널: 내 PC, frontend/ 폴더
npm install
npm run dev
```

<br>

## 9. 배포

`develop` 브랜치에 push하면 GitHub Actions가 EC2에 **무중단 배포**합니다 (`.github/workflows/deploy.yml`, `scripts/deploy.sh`).

1. Actions에서 백엔드 jar와 프론트 빌드 파일을 만들어 EC2로 전송
2. EC2에서 새 백엔드 컨테이너를 띄우는 동안 Nginx는 기존 백엔드로만 요청을 보냄
3. 새 백엔드가 완전히 뜨면 Nginx 대상을 바꾸고 reload (처리 중인 요청은 그대로 완료)
4. 잠시 기다린 뒤 기존 백엔드를 정상 종료하고, 프론트 정적 파일을 교체 (Nginx 재시작 없음)

- 두 백엔드가 잠깐 같이 떠도 메모리가 부족하지 않도록 JVM 힙을 `-Xmx384m`으로 제한했습니다.
- Nginx는 Docker 내부 DNS를 1초마다 다시 확인해 컨테이너가 바뀌어도 502 없이 연결합니다.

<br>

## 10. 문서

| 문서 | 내용 |
| --- | --- |
| [`docs/ai-roadmap.md`](docs/ai-roadmap.md) | AI 기능 로드맵 |
| [`backend/docs/llm-safeguards.md`](backend/docs/llm-safeguards.md) | AI 추천 안전장치와 측정 결과 한곳 정리 |
| [`backend/docs/supplement-recommendation`](backend/docs/supplement-recommendation) | 성분 추천 단계별 설계와 측정 정의 |
| [`docs/prompts`](docs/prompts) | 버전별(V3~V7.1) 설계와 결과 |
| [`docs/eval/v5-redteam.md`](docs/eval/v5-redteam.md) | 인젝션 레드팀 평가 |
| [`backend/docs/api`](backend/docs/api) | API 명세 |
| [`docs/logs`](docs/logs) | 날짜별 AI 활용 작업 기록 |
