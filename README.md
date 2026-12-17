# test02 — 화면 글자 인식 + 자동 번역 (v1.22)

화면을 캡처해 OCR(ML Kit, 기기 안 처리)로 글자를 읽고, 선택한 언어로 번역해 플로팅 창에 보여 줍니다.

## 번역 엔진

| 엔진 | 키/결제 | 비고 |
| --- | --- | --- |
| `자동` (기본) | 없음 | 로컬 ML Kit 모델이 있으면 로컬 → 없으면 Microsoft Edge 무료 → MyMemory |
| `Microsoft Edge (무료)` | 없음 | 마이크로소프트 Edge 번역 서버. 중국 본토에서도 접속되며 **여러 블록을 한 요청(JSON 배열)으로** 묶어 번역 |
| `로컬 ML Kit` | 없음 | 첫 사용 시 모델 다운로드(Google 서버, 중국에서는 막힐 수 있음), 이후 오프라인 |
| `AI 번역` | 무료 티어 키 | 제공자 프리셋(Groq·Google Gemini·OpenAI 호환 직접 입력). 제공자를 고르면 주소·모델이 자동 입력됩니다. 키가 비면 자동으로 Edge 무료로 폴백 |
| `MyMemory` | 없음 | 무료 공개 API(짧은 문장 위주) |
| `바이두` | APPID/키 | 바이두 번역 오픈플랫폼 |
| `Google (비공식)` | 없음 | 중국 본토에서는 차단될 수 있음 |
| `사용자 서버` | 없음 | MyMemory 형식(`?q=..&langpair=..|..`)을 받는 서버 |

### Microsoft Edge 무료 번역 메모

- 마이크로소프트는 2026-08경 예전 무료 토큰 발급(`GET https://edge.microsoft.com/translate/auth`)을
  내렸습니다(지금은 404). 현행 무토큰 엔드포인트를 씁니다:
  `POST https://edge.microsoft.com/translate/translatetext?from=zh-Hans&to=ko`
  본문 = `["첫 줄","둘째 줄"]`, 응답 = `[{"translations":[{"text":"..."}]}]`(입력과 같은 순서).
- `from`을 생략하면 자동 감지(`from=auto`는 400). 브라우저 User-Agent가 없으면 400.
- 한 요청이 너무 크면 서버가 500을 돌려주므로 30블록·2,000자로 나누고, 한 묶음이 통째로
  실패하면 반으로 쪼개 다시 보냅니다.

## v1.22 변경

- AI 제공자 프리셋 추가: **Groq (무료·초고속)** — 주소 `https://api.groq.com/openai/v1/chat/completions`,
  기본 모델 `openai/gpt-oss-20b`(사용자 Groq 계정에서 실제 호출 검증). Google Gemini·OpenAI 호환(직접 입력) 포함.
- 제공자를 고르면 주소·모델 입력칸이 자동으로 채워집니다(빈 값이나 이전 프리셋 기본값일 때만 갱신, 직접 입력값은 유지).
  제공자를 고르면 번역 엔진도 AI 로 맞춰 바로 사용할 수 있게 합니다.
- Qwen·gpt-oss 등 추론 모델 응답에 섞이는 추론 태그 블록을 `AiTranslation.parseResponse`에서 제거.
- 화면 공유(MediaProjection) 세션 유지: 한 번 허용하면 앱을 다시 열거나 설정을 저장/적용하거나 시작 버튼을 다시 눌러도
  OS 권한 창을 다시 띄우지 않고 기존 세션(VirtualDisplay/ImageReader)을 재사용합니다.
- 화면 공유가 끊긴 상태에서 플로팅 버튼·번역을 누르면 안내만 띄우지 않고 MainActivity 권한 요청 흐름으로 연결합니다.
- 새 순수 로직(CaptureSessionPolicy, AI 프리셋 자동 채움, 추론 태그 정리) JVM 단위 테스트 추가.

## v1.21 변경

- Microsoft Edge 무료(키 없음) 번역 엔진 추가, 블록 배치(1요청 다건) + 실패 시 분할 재시도.
- 기본 `자동` 엔진을 `로컬 → Edge 무료 → MyMemory` 사슬로 변경(중국에서 모델 다운로드 없이 즉시 번역).
- 무료 AI 번역(OpenAI 호환/Gemini) 설정 칸 추가. 키가 비어 있으면 무료 엔진으로 자동 폴백.
- 새 순수 로직(MiniJson, EdgeTranslation, AiTranslation)에 JVM 단위 테스트 26개 추가.
