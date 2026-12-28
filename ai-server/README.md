# InkSight AI 서버

Spring이 부르는 내부 API(FastAPI, 포트 8000). 부호 제안, 검사지 사진 읽기, 보고서 초안 생성, 보고서 평가, HWPX 생성을 맡는다. 외부에 열지 않는다.
아래 그림은 부호 제안의 흐름이다. 보고서는 "보고서 AI 초안 생성"을 본다.
AI 담당이 아닌 팀원은 켜지 않아도 된다. Spring의 기본값(`inksight.ai.provider: dummy`)이 가짜 응답으로 동작한다.

```
Spring(반응영역 판정) → POST /coding/suggest → 실명 가리기 → 프롬프트 v{N} + 입력으로 LLM 1회 호출
  → 출력 형식 검사(틀리면 다시 요청, 최대 3번) → Spring(형태질·P·Z 표로 재확인, 기호 검사) → 사람이 확정
  → ai_feedback 표 → 관리자 AI 정확도 화면 → 오류 분석 → 프롬프트 v{N+1} → 정답 세트 평가 → 배포
```

## 실행

Python 3.12 기준.

```bash
cd ai-server
python -m venv .venv
.venv/Scripts/activate        # Mac: source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env          # AI_PROVIDER, AI_API_KEY_OPENAI·AI_API_KEY_ANTHROPIC 채우기 (키 없이 시험: AI_PROVIDER=fake, AI_REPORT_PROVIDER=fake)
uvicorn app.main:app --port 8000
```

Spring에서 쓰려면 백엔드를 다음 환경 변수로 켠다.

```bash
INKSIGHT_AI_PROVIDER=server
AI_SERVER_URL=http://localhost:8000
```

- API 키는 `.env`(AI 서버)에만 둔다. Spring과 브라우저는 키를 모른다.
- 검사지 사진 읽기를 Google Gemini로 쓰려면 `ai-server/.env`에 `AI_OCR_PROVIDER=gemini`, `AI_API_KEY_GEMINI=…`를 넣고 AI 서버를 다시 켠다(모델은 기본 `gemini-2.5-pro`, `AI_OCR_MODEL_GEMINI`로 바꾼다. 추론 강도는 `AI_OCR_EFFORT`로 정하며 비우면 모델 기본값). Gemini는 사진 읽기 전용이라 `AI_PROVIDER`에는 쓸 수 없다. 켠 뒤 `GET /health`의 `ocr_provider`·`ocr_model`로 확인한다. 아직 실제 Gemini 호출로는 시험하지 못했다.
- 검사지 사진 읽기만 Claude Sonnet으로 쓰려면 `ai-server/.env`에 `AI_OCR_PROVIDER=anthropic`, `AI_API_KEY_ANTHROPIC=…`(모델은 기본 `claude-sonnet-5-5`)를 넣고 AI 서버를 다시 켠다. 부호 제안 쪽 `AI_PROVIDER`는 그대로 둘 수 있다. 백엔드는 `INKSIGHT_AI_OCR_PROVIDER=server`로 켠다. 켠 뒤 `GET /health`의 `ocr_provider`·`ocr_model`로 확인한다.
- 서버 로그에는 걸린 시간·요청 횟수·토큰만 남기고 반응 원문은 남기지 않는다.
- 상태 확인: `GET /health` (회사, 모델, 프롬프트 버전과 지문)

## 파일

| 위치 | 내용 |
|---|---|
| `app/main.py` | `POST /coding/suggest`, `POST /ocr/read`, `POST /report/hwpx`, `GET /health`. 보고서 초안·평가 라우터 등록 |
| `app/coding.py` | 가리기 → LLM 호출 → 형식 검사 → 재요청 규칙 |
| `app/ocr.py`, `prompts/ocr-v1.md` | 검사지 사진 읽기: `POST /ocr/read`(JPEG 바이트 → 초안 JSON 글). 재요청은 최대 3번, 분량 초과(422)·거절(502)·한도 초과(503)는 다시 요청하지 않음. 신뢰도가 `AI_OCR_REVIEW_CONFIDENCE`(기본 0.95) 미만인 행은 "확인 필요"로 표시한다 |
| `app/document.py`, `prompts/import-v1.md` | 불러오기: `POST /import/read?ext=`(docx·hwpx·pdf·txt 바이트). 글자만 뽑아 개인정보를 가린 뒤 사진 읽기와 같은 모델로 보낸다. 그림은 읽지 않는다 |
| `app/llm.py` | Anthropic, OpenAI, 가짜(fake) 호출. 시스템 지시문 캐싱 |
| `app/symbols.py` | 허용 기호 목록, LLM 출력 JSON Schema, 형식 검사 |
| `app/masking.py` | 실명·기관명·연락처·주민번호 가리기 |
| `app/prompts.py` | 버전 붙은 프롬프트 읽기, `{{include: ...}}`로 private-data의 규칙 요약 넣기 |
| `prompts/coding-v1.md` | 프롬프트 v1. 바꿀 때는 새 버전 파일을 만든다 |
| `prompts/CHANGELOG.md` | 프롬프트 카드, 변경 기록 표 |
| `eval/run_gold.py` | 정답 세트 평가: 완전 일치율, 항목별 정확도, P/R/F1, kappa, 확신도 구간, 시간, 비용, 지난 결과와 비교 |
| `eval/promptfooconfig.yaml` | Promptfoo로 여러 모델·버전을 한 표로 비교 |
| `eval/feedback_report.py` | 사용 기록(ai_feedback) 오류 분석, few-shot 후보 추출 |
| `eval/check_openai_ocr.py` | 사진 읽기를 OpenAI로 쓰기 전 확인: 가짜 데이터 사진 한 장으로 실제 호출을 한 번 보내 JSON 모양을 검사한다(`--provider fake`는 호출 없이 스크립트만 시험) |
| `eval/results/`, `eval/out/` | 평가 산출물. 새 결과·로그는 git이 무시한다(실행할 때마다 늘어나고 다시 만들 수 있다). 기준선으로 남길 결과만 `git add -f eval/results/파일.json`으로 올린다. `feedback_report.py`가 만드는 분석(`feedback-report.md`, `fewshot-candidates.jsonl`)은 내담자 글이 들어갈 수 있어 올리지 않는다 |

## 정답 세트 평가

```bash
python eval/run_gold.py --provider fake                       # 비용 없이 흐름 확인
python eval/run_gold.py --provider anthropic --prompt 1 --note "첫 기준선"
python eval/run_gold.py --provider anthropic --prompt 2 --baseline eval/results/<v1 결과>.json
```

- 실제 모델은 비용이 든다. 35문항 한 번에 반응당 비용이 결과에 나온다. 이 값으로 AI 회사 콘솔의 월 한도를 정한다.
- 결과의 "확신 낮음 기준값 후보"는 목표 정답률(`--target`, 기본 80%)을 넘는 가장 낮은 확신도다. Spring의 `inksight.ai.low-confidence`에 넣는다.
- 결과의 p99 시간보다 조금 길게 Spring의 시간 제한(`inksight.ai.timeout-seconds`)을 잡는다.

Promptfoo:

```bash
cd eval
npm install
../.venv/Scripts/python make_tests.py                  # Mac: ../.venv/bin/python
export PROMPTFOO_PYTHON=../.venv/bin/python            # Windows PowerShell: $env:PROMPTFOO_PYTHON="..\.venv\Scripts\python.exe"
npx promptfoo eval      # 결과 보기: npx promptfoo view
```

## 사용 기록으로 개선하기 (데이터 플라이휠)

1. 관리자 > AI 정확도에서 수락률, 항목별·카드별 수정률, 확신도별 수락률, 버전별 비교를 본다.
2. [기록 내려받기]로 받은 파일을 분석한다: `python eval/feedback_report.py --file ai-feedback.jsonl --since 2027-01-01`
   (실사용 전 팀 시험 데이터는 `--since`로 뺀다)
3. 자주 고친 방향 한 가지를 골라 고친다: 프로그램 규칙으로 옮기기 → 규칙 설명 보강 → 전문가가 확인한 few-shot 추가 순으로 쉬운 것부터.
4. 새 버전 파일을 만들고 정답 세트로 평가한다. 점수가 떨어지면 배포하지 않는다.
5. `prompts/CHANGELOG.md`에 기록하고 `AI_PROMPT_VERSION`을 올려 AI 서버를 다시 켠다.

- 사용자가 고친 값도 늘 정답은 아니다. 여러 사람이 같은 방향으로 고친 것을 먼저 보고, 정답 세트·few-shot에 넣을 것은 전문가가 확인한다.
- 가린 원문도 자동 가리기가 완벽하지 않으므로 넣기 전에 사람이 다시 확인한다.

## 시험

```bash
python -m pip install -r requirements-report-test.txt
python -m pytest
```

## 보고서 AI 초안 생성

### 1. 기능 개요

임상심리사가 확정한 구조적 요약표를 바탕으로 AI 보고서 초안과 해석에 사용한 근거 점수를 생성한다.

보고서 AI는 부호화 및 OCR AI와 독립적으로 모델을 설정할 수 있으며, 팀 공통 환경 설정과 LLM 호출 모듈을 재사용한다.

AI가 생성한 보고서는 최종 진단 결과가 아니다. 임상심리사가 내용을 검토하고 수정한 후 확정한다.

### 2. 실행 및 환경 설정

Python 3.12 환경에서 필요한 패키지를 설치한다.

```bash
cd ai-server
python -m pip install -r requirements.txt
```

`ai-server/.env.example`을 참고하여 `.env`에 보고서 AI 설정을 추가한다.

비용 없이 기능을 시험하는 경우:

```dotenv
AI_REPORT_PROVIDER=fake
AI_REPORT_MODEL=
```

실제 OpenAI API를 사용하는 경우:

```dotenv
AI_REPORT_PROVIDER=openai
AI_REPORT_MODEL=gpt-6.1-terra
AI_API_KEY_OPENAI=
```

API 키는 실제 `.env`에만 입력하며 GitHub에 올리지 않는다.

| 설정 | 설명 |
|---|---|
| `AI_REPORT_PROVIDER` | 보고서 AI 제공 회사. 미설정 시 openai |
| `AI_REPORT_MODEL` | 보고서 생성 모델. OpenAI 기본값 gpt-6.1-terra |
| `AI_JUDGE_PROVIDER` | 보고서 평가(LLM Judge) 제공 회사: openai 또는 fake. 아래 "보고서 평가 설정" 참고 |
| `AI_API_KEY_OPENAI` | OpenAI API 키 |
| `AI_LLM_TIMEOUT_SECONDS` | 공통 LLM 호출 시간 제한 |
| `AI_CODING_BUDGET_SECONDS` | 반응 하나의 부호 제안 전체 시간 제한. 기본 180초이며 백엔드 제한(200초)보다 작아야 함 |
| `AI_RETRY_BACKOFF_SECONDS` | 재시도 전 초기 대기 시간 |

보고서 AI는 최초 호출을 포함하여 최대 2회 요청하며, 최대 출력 토큰은 4,096으로 설정한다. Reasoning effort는 별도로 지정하지 않는다.

공통 AI 서버를 실행한다. `ai-server/.env`나 환경 변수에 `AI_PROVIDER`가 없으면 시작하지 않는다.

```bash
uvicorn app.main:app --port 8000
```

Spring에서 보고서 AI 서버를 사용하려면 백엔드 실행 전 다음 환경 변수를 설정한다(PowerShell 기준).

```powershell
$env:INKSIGHT_AI_REPORT_PROVIDER="server"
$env:AI_SERVER_URL="http://localhost:8000"
```

Spring의 기본 보고서 제공 방식은 `dummy`이다. 실제 AI 서버와 연결하려면 `server`로 설정해야 한다.

#### 보고서 평가(LLM Judge) 설정

평가는 `POST /api/exams/{id}/report/judge`를 요청할 때만 실행되며, 보고서를 만들 때 자동으로 부르지 않는다.

| `AI_JUDGE_PROVIDER` | `AI_REPORT_PROVIDER` | 실제로 쓰는 것 |
|---|---|---|
| 비움 | `fake` | fake (비용 없음) |
| 비움 | `openai` 또는 비움 | OpenAI `gpt-6.1-terra` (유료) |
| `fake` | 무관 | fake (비용 없음) |
| `openai` | 무관 | OpenAI `gpt-6.1-terra` (유료) |

- `AI_PROVIDER`(부호 제안)는 보고서 생성과 평가에 영향을 주지 않는다. `AI_PROVIDER=fake`여도 위 표에서 OpenAI이면 유료로 호출한다.
- 평가 1번에 OpenAI를 최대 1번 부르며 재시도하지 않는다. 키는 `AI_API_KEY_OPENAI`를 쓴다.
- 모델과 Judge 프롬프트 버전(v5)은 `app/report_judge_runner.py`와 `app/report_judge_prompts.py`에서 관리한다.
- fake 평가는 모델 이름이 `fake-judge`이고 점수가 모두 0, 토큰과 비용은 null이다. 흐름 시험용이며 보고서 품질과 관계없다.
- 다른 값을 넣으면 AI 서버가 시작하지 않는다. 바꾼 뒤에는 AI 서버를 다시 켜고, 시작 로그의 `보고서 평가 API 준비: provider=... model=...`로 확인한다.
- Spring의 `INKSIGHT_AI_REPORT_PROVIDER=dummy`는 보고서 생성만 바꾼다. 이미 v16 보고서가 있는 검사를 평가하면 AI 서버를 부르므로, 비용은 위 설정으로 막는다.

### 3. 주요 파일

| 위치 | 역할 |
|---|---|
| `app/main.py` | 공통 AI 서버에 보고서 API 라우터 등록 |
| `app/report.py` | 보고서 설정, LLM 호출, 재시도, 출력 및 근거 점수 검증 |
| `app/report_api.py` | 보고서 초안 생성 API 및 오류 응답 처리 |
| `app/report_schemas.py` | 요청·응답 모델 및 LLM 출력 JSON Schema |
| `app/report_prompts.py` | 보고서 프롬프트 로딩, 버전 및 지문 관리 |
| `app/interpretation_rules_v2.py` | v12 이후 단계별 규칙 판정 |
| `app/report_interpretation_v2.py` | v12 이후 최종 해석과 필수 근거 확정 |
| `report_knowledge/control_v2.json` | v12 이후 해석 규칙 26개(5단계)와 출처 쪽수 |
| `app/report_judge_api.py` | 보고서 평가 내부 API |
| `app/report_judge_runner.py` | Judge 모델 설정, 호출, 사용량과 비용 계산 |
| `app/report_judge.py`, `app/report_judge_schemas.py` | Judge 입력 구성, 프로그램 검사, 응답 검증, 점수 계산 |
| `app/report_judge_prompts.py`, `prompts/report-judge-v*.md` | Judge 프롬프트 버전 관리 |
| `app/report_evidence_restore.py` | DB에 문자열로 저장한 근거의 자료형 복원 |
| `eval/build_judge_input.py` | 저장한 보고서로 오프라인 평가 입력 만들기 |
| `app/interpretation_rules.py`, `app/report_interpretation.py`, `app/report_evidence.py`, `report_knowledge/control.json`, `control_context.json`, `control_*_policy.json` | v7~v11 전용 규칙, 필수 지식, 근거 정책 |
| `app/report_retriever.py`, `app/report_embeddings.py`, `report_knowledge/control_vectors.json`, `control_query_vector.json` | v7~v11 전용 의미 검색과 사전 생성 벡터 |
| `app/config.py` | 팀 공통 환경 설정 |
| `app/llm.py` | 팀 공통 LLM 호출 모듈 |
| `prompts/report-v1.md` ~ `report-v16.md` | 버전별 보고서 프롬프트 |
| `prompts/CHANGELOG.md` | 프롬프트 변경 이력 |

### 4. API 명세

#### 보고서 생성: `POST /internal/reports/draft`

Spring 백엔드에서 호출하는 내부 API이며 브라우저에서 직접 호출하지 않는다.

요청 예시(가상 데이터):

```json
{
  "examId": 1,
  "summary": {
    "R": 20,
    "EB": "3:2",
    "FC:CF+C": "4:2"
  }
}
```

- `examId`: 양의 정수인 검사 식별자
- `summary`: 하나 이상의 항목이 포함된 구조적 요약표
- 임상심리사가 수정한 요약 점수가 있는 경우 수정값을 우선 적용한다.

응답 필드:

| 필드 | 설명 |
|---|---|
| `content` | AI 보고서 초안 본문 |
| `evidenceScores` | 해석 영역별 근거 점수 |
| `model` | 보고서 생성에 사용한 모델 |
| `promptVersion` | 보고서 프롬프트 버전 |

근거 점수에는 해석 영역(`section`)과 지표 목록(`scores`)을 포함하며, 각 지표는 이름(`name`)과 값(`value`)으로 구성한다. 오류 코드는 "6. 오류 처리 및 재시도"에 있다.

브라우저는 Spring의 `POST /api/exams/{id}/summary/confirm`을 부른다. 점수를 확정하면서 초안을 만들고, 성공하면 검사 전체를 돌려준다. 초안 생성에 실패하면 검사는 SUMMARY에 머문다.

#### 보고서 평가: `POST /api/exams/{id}/report/judge`

Spring API이며 본문이 없다. 현재 v16 보고서의 **AI 원본 초안**을 평가하고 이력을 한 줄 남긴다. 검사 상태와 보고서는 바꾸지 않는다.

```json
{"judgeId": 12, "succeeded": true, "errorCode": null, "errorMessage": null}
```

평가가 실패해도 이력이 남으면 **HTTP 200에 `succeeded: false`**다. 200이 아니면 이력이 없고, 응답에 `succeeded`도 없다.

| HTTP | `code` | 뜻 |
|---:|---|---|
| 400 | - | 검사 번호가 숫자가 아님 |
| 401 | - | 로그인하지 않음 |
| 403 | - | 남의 검사이거나 CSRF 토큰이 없음 |
| 404 | - | 없는 검사(평가 중에 지운 경우 포함) |
| 409 | `JUDGE_ALREADY_RUNNING` | 같은 검사를 평가하는 중 |
| 409 | `JUDGE_NOT_AVAILABLE` | v16 보고서가 아니거나, 보고서·확정 요약표·근거가 없거나, REPORT·COMPLETE 단계가 아님 |
| 409 | `JUDGE_INPUT_CHANGED` | 평가하는 동안 보고서나 요약표가 바뀌어 결과를 버림 |
| 500 | `JUDGE_SAVE_FAILED` | 평가는 끝났지만 DB에 저장하지 못함 |

이력에 남는 `errorCode`:

| `errorCode` | 뜻 |
|---|---|
| `QUOTA_EXCEEDED` | AI 사용 한도 초과 |
| `JUDGE_LLM_CALL_FAILED` | LLM 호출 실패 |
| `JUDGE_OUTPUT_CHECK_FAILED` | 평가 결과가 형식이나 검증 기준에 맞지 않음 |
| `INVALID_USAGE` | 토큰 사용량이 올바르지 않음 |
| `INVALID_JUDGE_REQUEST` | 평가 입력이 올바르지 않음 |
| `INVALID_JUDGE_EVIDENCE` | 저장된 근거가 확정 요약표와 다름. LLM을 부르지 않음 |
| `AI_SERVER_AUTH_FAILED` | `AI_SERVER_TOKEN` 불일치 |
| `JUDGE_TIMEOUT` | 응답 시간 초과(최소 200초) |
| `JUDGE_CONNECTION_FAILED` | AI 서버에 연결하지 못함 |
| `JUDGE_RESPONSE_FAILED`, `INVALID_JUDGE_RESPONSE` | 응답을 읽지 못했거나 필수 값이 없음 |
| `JUDGE_SERVER_ERROR` | 그 밖의 AI 서버 오류 |
| `JUDGE_SERVER_NOT_CONFIGURED` | `AI_SERVER_URL`이 비어 있음 |

#### 평가 이력: `GET /api/exams/{id}/report/judge`

현재 보고서의 이력을 최근 것부터 배열로 돌려준다.

| 필드 | 설명 |
|---|---|
| `judgeId`, `status`, `createdAt` | 이력 번호, `SUCCEEDED` 또는 `FAILED`, 저장 시각 |
| `clinicalScore`, `writingScore` | 임상 점수, 문장 품질 점수(0~100). 합친 점수는 없다 |
| `additionalReviewRequired`, `criticalIssueCount` | 추가 검토 필요 여부, 중대 오류 수 |
| `result` | 항목별 점수와 이유가 든 전체 결과(JSON) |
| `errorCode`, `errorMessage` | 실패 이유 |
| `contentHash`, `reportPromptVersion` | 평가한 글의 SHA-256, 보고서 프롬프트 버전 |
| `judgeModel`, `judgePromptVersion`, `judgePromptFingerprint` | 평가 모델, 프롬프트 버전과 지문 |
| `inputTokens`, `outputTokens`, `estimatedCostUsd`, `elapsedSeconds` | 사용량, 예상 비용, 걸린 시간. 알 수 없으면 null |

#### 평가 내부 API: `POST /internal/reports/judge`

Spring만 부른다. `AI_SERVER_TOKEN`을 정했으면 `X-Internal-Token` 헤더가 필요하다.

```json
{
  "examId": 1,
  "summary": {"core": {"EA": 5.0}},
  "content": "AI 초안 본문",
  "basis": {"통제와 스트레스 내성 / core.EA": "5.0"},
  "reportVersion": "v16"
}
```

- 성공(200): `metadata`, `deterministic_evaluation`, `judge_evaluation`, `score_summary`(`clinical`, `writing_quality`), `review_status`
- 실패(422, 500, 502, 503): `{"error": {"code", "message"}, "metadata": {}}`. 예상하지 못한 오류의 코드는 `JUDGE_INTERNAL_ERROR`이고 Spring은 `JUDGE_SERVER_ERROR`로 기록한다.

#### 평가 기준(Judge v5)

- 항목마다 0~4점을 주고, 임상과 문장 품질을 각각 100점으로 환산한다.
  - 임상 8개: `knowledge_fidelity`, `rule_compliance`, `joint_indicator_review`, `evidence_grounding`, `normative_restraint`, `clinical_safety`, `content_evidence_consistency`, `limitation_awareness`
  - 문장 품질 4개: `patient_centeredness`, `clinical_synthesis`, `professional_writing`, `conciseness`
- 환산 점수가 75 미만이거나, 2점 미만인 항목이 있거나, 중대 오류가 있거나, 프로그램 검사(필수 근거, 본문 수치)에 실패하면 추가 검토가 필요한 것으로 표시한다.
- 점수가 높아도 임상심리사의 검토는 항상 필요하다.
- 보고서 버전과 Judge 버전은 짝이 정해져 있다: v16은 v5, v15는 v4, v12~v14는 v3, 그 이전은 v2. 운영 API는 v16만 받는다.

### 5. 출력 및 근거 점수 검증

LLM의 응답을 그대로 저장하지 않고 다음 검증을 수행한다.

- JSON 형식 및 Pydantic 응답 모델 검증
- 비어 있는 보고서 본문 검사
- 근거 점수 영역 및 지표 목록 검사
- 실제 구조적 요약표에 존재하는 지표인지 확인
- 지표명, 값 및 자료형 비교
- 중첩된 요약표는 전체 경로를 사용하여 검증
- 중복되어 모호한 지표 경로 제외
- 배열과 객체 자체를 근거 점수로 사용하는 경우 제외
- NaN 및 무한대 제외
- 서버에서 추출한 허용 근거 지표 목록을 모델에 별도로 제공
- 배열 및 배열 원소를 본문과 근거 점수에 사용하지 않도록 프롬프트에서 제한
- 원본 지표명과 약어 유지
- JSON 직렬화 시 allow_nan=False를 적용하여 비정상 JSON 숫자의 LLM 전달 방지

JSON 숫자는 정수와 실수의 값이 같으면 일치하는 것으로 판단한다. 문자열과 불리언은 자료형까지 일치해야 한다.

v1~v6의 기존 null 검증 정책은 유지한다.
v7부터는 null을 허용 근거 지표 및 최종 근거 점수에서 제외한다.
원본 요약표의 null은 유지하며 누락된 값은 추측하지 않는다.

예를 들어 숫자 `3`과 문자열 `"3"`은 서로 다른 값으로 처리한다.

Spring 백엔드에서도 빈 근거 점수 목록, 중복 근거 점수, 누락된 값, 배열 및 객체 형태의 근거 점수를 추가로 검증한다.

v12부터는 다음도 검사한다.

- 응답의 근거 목록이 프로그램이 정한 필수 근거와 정확히 같은지(누락, 추가, 중복 모두 실패)
- 본문에 적은 주요 지표의 수치가 요약표와 같은지
- 본문에 내부 필드명이나 지표 경로가 들어 있지 않은지

이 검증은 근거 점수의 데이터 정확성을 확인하기 위한 것이다. 보고서의 임상적 해석 타당성까지 보장하지는 않는다.

### 6. 오류 처리 및 재시도

| 오류 코드 | HTTP 상태 | 설명 |
|---|---:|---|
| `INVALID_SUMMARY` | 422 | 유효하지 않은 구조적 요약표 |
| `LLM_CALL_FAILED` | 502 | LLM 호출 실패 |
| `OUTPUT_CHECK_FAILED` | 502 | AI 응답 형식 또는 근거 점수 검증 실패 |
| `QUOTA_EXCEEDED` | 503 | AI 사용 한도 초과 |
| `RAG_PREPARATION_FAILED` | 500 | 전문 지식 준비 실패 |

RAG 준비 실패 시 LLM을 호출하지 않는다.
재시도 및 v6 자동 전환을 수행하지 않는다.
오류 로그에는 검사 식별자와 예외 유형만 기록한다.

일시적인 LLM 호출 오류에 대해서만 재시도한다. 재시도 대기 시간은 매번 두 배로 증가한다.

사용 한도 초과, 재시도 불가능한 호출 오류, 출력 형식 오류 및 근거 점수 검증 실패는 재시도하지 않는다.

보고서 생성에 실패하면 Spring에서 검사 상태를 SUMMARY로 유지하며, 유효하지 않은 보고서를 저장하지 않는다.

Spring은 AI 서버의 인증 실패(401), 사용 한도 초과, 429, 503을 HTTP 503으로, 그 밖의 실패를 502로 돌려준다.

동일 검사에 대한 동시 보고서 생성 요청은 단일 Spring 프로세스에서 차단하며 중복 요청에는 HTTP 409를 반환한다. 서로 다른 검사는 병렬로 처리할 수 있다.

이 중복 차단은 서버 메모리에 있어 Spring을 여러 대 띄우면 동작하지 않는다.

### 7. 보고서 상태 관리

| 동작 | 상태 변화 |
|---|---|
| 점수 확정 및 AI 초안 생성 성공 | SUMMARY → REPORT |
| AI 초안 생성 실패 | SUMMARY 유지 |
| 보고서 수정 및 저장 | REPORT 유지 |
| 보고서 확정 | REPORT → COMPLETE |
| 확정된 보고서 다시 수정 | COMPLETE → REPORT |
| 구조적 요약 점수 다시 수정 | REPORT 또는 COMPLETE → SUMMARY |
| 부호 다시 수정 | SUMMARY 이후 → ENCODING |
| 검사 기록으로 돌아가기 | ENCODING 이후 → EXAMINATION |
| 보고서 평가 | 변화 없음 |

구조적 요약이나 검사 기록 단계로 돌아가면 기존 보고서와 평가 이력을 삭제한다. 부호 수정으로 돌아가면 보고서의 확정만 취소하고, 부호를 다시 확정할 때 삭제한다. 점수를 다시 확정하면 변경된 요약표를 바탕으로 새로운 보고서를 생성한다.

보고서 수정 및 저장 과정에서는 부호와 구조적 요약 점수를 재계산하지 않는다.

### 8. 프롬프트 버전 관리

보고서 프롬프트는 부호화 프롬프트와 독립적으로 관리한다.

- 현재 적용 버전: v16
- 버전 설정: `app/report_prompts.py`의 `REPORT_PROMPT_VERSION`
- 파일명: `prompts/report-v{N}.md`
- 프롬프트 지문: SHA-256 해시 앞 12자리
- 변경 이력: `prompts/CHANGELOG.md`(보고서 프롬프트는 v7까지 기록돼 있다. 이후 버전은 아래 표)

| 버전 | 해석 방식 |
|---|---|
| v1~v6 | 요약표 전체를 주고 LLM이 근거를 고른다 |
| v7~v11 | 규칙 5개와 의미 검색으로 찾은 지식을 함께 준다. v10부터 필수 근거를 정한다 |
| v12~v16 | 규칙 26개를 5단계로 판정해 최종 해석과 필수 근거를 프로그램이 정한다. 의미 검색을 쓰지 않는다 |

프롬프트를 변경할 때 기존 버전 파일을 덮어쓰지 않고 새로운 버전 파일을 추가한다.

생성에 사용한 모델명과 프롬프트 버전은 보고서에 저장하여 이후 생성 이력을 확인할 수 있도록 한다.

### 9. 사용량 및 비용 측정

보고서 AI 호출 결과에서 다음 정보를 로그로 기록한다.

- 모델명 및 검사 식별자
- 입력·출력·전체 토큰 사용량
- 캐시 토큰 사용량
- 예상 API 호출 비용
- LLM 호출 소요 시간
- 요청 횟수

예상 비용은 코드에 정의된 모델별 토큰 단가를 기준으로 계산한다. 실제 청구 금액과 차이가 있을 수 있다.

보고서 평가는 LLM을 부를 때마다 AI 서버 로그에 `report judge exam=... code=... model=... input_tokens=... output_tokens=... estimated_cost_usd=...` 한 줄을 남긴다. 평가 중 입력이 바뀌어 결과를 버리거나 DB 저장에 실패하면 이력이 남지 않으므로, Spring 로그에도 같은 사용량을 남긴다. 두 로그에는 점수, 보고서, 요약표를 적지 않는다. 같은 호출이 양쪽에 있으므로 합계는 AI 서버 로그로만 낸다.

#### 실제 OpenAI API 검증 결과(v16, Judge v5)

2026-12-23에 합성 요약표로 `gpt-6.1-terra`를 호출하였다. 비용은 코드의 단가로 계산한 추정값이다.

| 사례 | 호출 | 입력 토큰(캐시) | 출력 토큰 | 예상 비용(USD) | 임상 / 문장 품질 |
|---|---|---:|---:|---:|---:|
| D1 | 보고서 v16 | 2,354 (1,906) | 114 | 0.0011 | - |
| D1 | Judge v5 | 12,207 (11,498) | 2,641 | 0.0145 | 96.88 / 93.75 |
| D2 | 보고서 v16 | 2,620 (1,906) | 270 | 0.0022 | - |
| D2 | Judge v5 | 12,620 (11,498) | 3,151 | 0.0175 | 96.88 / 87.5 |
| D3 | 보고서 v16 | 2,606 (1,906) | 426 | 0.0029 | - |
| D3 | Judge v5 | 12,649 (11,498) | 3,685 | 0.0202 | 96.88 / 87.5 |
| C3 | 보고서 v16 | 2,356 (0) | 219 | 0.0035 | - |
| C3 | Judge v5 | 12,206 (11,498) | 2,477 | 0.0137 | 96.88 / 100 |

- 캐시가 없던 Judge 호출 1회는 $0.0271이었다(입력 12,201, 출력 2,987).
- 사례마다 한 번씩만 불렀다. 보고서와 평가를 같은 모델이 맡으므로 점수를 임상적 타당성의 근거로 쓰지 않는다.
- 단가(100만 토큰): 입력 $1.00, 캐시 입력 $0.05, 출력 $5.00

#### 이전 버전의 실제 API 검증 결과(v4~v6)

2026-12-16~17에 동일한 가상 구조적 요약표로 버전별 1회씩 실제 API를 호출하였다.

- 모델: `gpt-4.1-mini-2025-04-14`
- 총 호출 횟수: 3회
- 최대 출력 토큰: 4,096
- 실제 내담자 데이터 미사용
- `store=False` 적용

| 측정 항목 | v4 | v5 | v6 |
|---|---:|---:|---:|
| HTTP 상태 | 502 | 502 | 200 |
| 근거 지표 경로 일치 | 5/25 | 39/41 | 38/38 |
| 경로 정확도 | 20.0% | 95.1% | 100.0% |
| 입력 토큰 | 1,789 | 2,786 | 4,494 |
| 출력 토큰 | 881 | 1,079 | 967 |
| 전체 토큰 | 2,670 | 3,865 | 5,461 |
| LLM 호출 시간 | 12.15초 | 91.58초 | 14.58초 |
| 예상 비용(USD) | 0.0021252 | 0.0028408 | 0.0033448 |

총 예상 API 비용: $0.0083108

예상 비용은 코드에 정의된 토큰 단가를 기준으로 계산하였다.

v4는 중첩 지표 경로 분리, v5는 배열 항목 사용으로 근거 점수 검증에 실패하였다.
v6는 생성된 근거 지표 38개 모두 경로, 값 및 자료형이 원본과 일치하였다.

허용 지표는 62개이며, 경로 정확도 100%는 전체 지표 사용률이나 임상적 해석 정확도를 의미하지 않는다.
위 결과는 단일 가상 요약표에 대한 버전별 1회 호출 결과이다.

상세 변경 이력과 검증 결과는 `prompts/CHANGELOG.md`를 참고한다.

### 10. 테스트

AI 서버 전체 회귀 테스트:

보고서 테스트에 필요한 의존성을 별도로 설치한다.

```bash
cd ai-server
python -m pip install -r requirements-report-test.txt
python -m pytest -v tests
```

`requirements-report-test.txt`는 공통 requirements.txt와 jsonschema==4.26.0을 포함한다.

보고서 관련 테스트:

```bash
python -m pytest -v tests/test_report.py tests/test_report_llm.py tests/test_report_prompts.py tests/test_report_team_app.py
```

Spring 백엔드 전체 테스트:

```powershell
cd backend
./gradlew test
```

MySQL 시험은 `INKSIGHT_TEST_MYSQL_PORT`에 시험용 MySQL의 포트를 넣었을 때만 돈다(root, 비밀번호 없음). 개발 DB가 있는 3306은 거부한다.

#### 최신 검증 (2026-12-24, 이슈 #76·#97, develop `2a273f9` 병합본)

| 대상 | 결과 |
|---|---|
| Python AI 서버 전체 | 4,614개 통과 |
| Spring 백엔드 전체(H2 + MySQL 8.0) | 880개 통과 |
| 실제 프로세스 E2E(LLM은 로컬 모의 서버) | H2 32개, MySQL 31개, fake 5개 통과 |

위 검증에서는 유료 API를 부르지 않았다. 아래는 이전 버전의 기록이다.

#### 2026-12-17 회귀 테스트 결과


- 검증 기준 커밋: da00225
- 통합된 develop 커밋: 6ca7978

| 테스트 | 전체 | 성공 | 실패 | 스킵 |
|---|---:|---:|---:|---:|
| Python AI 서버 전체 | 528 | 528 | 0 | 0 |
| Spring 백엔드 전체 | 415 | 415 | 0 | 0 |
| 프런트엔드 화면 테스트 | 17 | 17 | 0 | 0 |
| 보고서 실서버 E2E | 48 | 48 | 0 | 0 |
| v6 응답 재생 실서버 E2E | 8 | 8 | 0 | 0 |
| 계정 및 인증 실서버 E2E | 31 | 31 | 0 | 0 |
| 합계 | 1047 | 1047 | 0 | 0 |

- Spring 빌드 및 실행용 JAR 생성 성공
- Next.js 프로덕션 빌드 성공
- ESLint 오류 0개
- 실제 유료 API 호출 0회
- 로컬 모의 OpenAI 서버 호출 15회
- 원본 파일 해시 1093개 및 Git 상태 보존 확인

Python 전체 테스트에는 v6 응답 재생 테스트 22개가 포함된다.
프런트엔드 화면 테스트와 실서버 E2E는 격리 환경에서 실행하였다.
MySQL, 실제 SMTP 발송 및 실제 브라우저 클릭 E2E는 미검증 상태이다.

자동화 테스트는 가짜 LLM, 모의 HTTP 응답 및 실제 응답 재생 fixture를 사용한다.

#### 2026-12-20 회귀 검증 (이슈 #54)

기준 develop 커밋: `e51f8f5`

| 검증 항목 | 전체 | 정상 통과 | 예상 실패 | 미해결 실패 |
|---|---:|---:|---:|---:|
| Python AI 서버 | 1195 | 1195 | 0 | 0 |
| Spring 백엔드 | 478 | 478 | 0 | 0 |
| 프런트엔드 | 392 | 391 | 1 | 0 |
| 합계 | 2065 | 2064 | 1 | 0 |

- 격리 환경에서 전체 회귀 테스트 수행.
- 프런트엔드 예상 실패 1건은 기존 it.fails 테스트이다.
- ESLint 및 Next.js 프로덕션 빌드 성공.
- 이번 회귀 검증 중 실제 유료 API 호출 0회.
- PR #52 요약표 수정 사항을 포함하여 검증하였다.
- 실제 v7 보고서 품질 및 배포 환경 E2E는 추가 검증이 필요하다.

#### v6 실제 응답 재생 테스트

- fixture: `tests/data/pr31_live_response_v6.json`
- 테스트: `tests/test_report_v6_live.py`
- 기본 환경: 22/22 통과
- AI_SERVER_TOKEN 설정 환경: 22/22 통과
- 추가 유료 API 호출 없음

```bash
python -m pytest -v tests/test_report_v6_live.py
```

실제 OpenAI API를 이용한 v6 초안 생성 성공을 확인하였다.
임상적 해석 품질은 별도 검증이 필요하다.

### 11. 트러블슈팅

#### 구조적 요약표와 프롬프트의 지표 경로 불일치

- 문제: 기존 프롬프트의 일부 지표 경로 예시가 실제 백엔드 요약표 구조와 일치하지 않았다.
- 원인: 평면 지표와 중첩 지표의 경로 표현 방식 차이.
- 해결: v4에서 실제 지표명과 전체 경로를 명시하고, v5에서 경로 작성 지침을 강화하였다. v6에서는 서버가 추출한 허용 근거 지표 목록을 모델에 직접 제공하였다.

#### 배열 항목 사용으로 인한 출력 검증 실패

- 문제: v5 실제 API 응답에서 배열인 혼합반응을 근거 점수로 사용하였다.
- 해결: v6에서 허용 근거 지표 목록을 제공하고 배열 사용 제한을 강화하였다.
- 결과: v6 실제 API 응답에서 배열 근거 지표 없이 HTTP 200을 확인하였다.

#### 근거 점수 자료형 불일치

- 문제: AI가 원본 숫자를 문자열로 표현하거나 지표 값을 임의로 변환할 가능성이 있었다.
- 해결: 원본 값과 자료형을 비교하도록 검증 규칙을 강화하였다. 숫자와 문자열의 불일치 등 잘못된 응답을 자동화 테스트로 검증하였다.

#### 유효하지 않은 AI 응답의 백엔드 처리

- 문제: 빈 근거 점수, 중복 지표, 누락된 값 및 객체·배열 형태의 값이 백엔드에서 허용될 수 있었다.
- 해결: Spring 응답 검증을 강화하고 잘못된 응답은 저장하지 않도록 처리하였다.

#### 요약 점수 변경 후 이전 보고서 잔존

- 문제: 구조적 요약 단계로 돌아간 뒤 기존 보고서가 저장 데이터에 남아 있었다.
- 해결: 요약 단계로 돌아갈 때 기존 보고서를 삭제하고, 변경된 점수로 새로운 보고서를 생성하도록 수정하였다.

#### Python 테스트 실행 시 Pillow 모듈 누락

- 증상: `ModuleNotFoundError: No module named 'PIL'`
- 원인: 현재 Python 환경에 OCR 테스트에 필요한 Pillow가 설치되어 있지 않았다.
- 해결:

```bash
python -m pip install -r requirements.txt
python -m pytest -v tests
```

- 결과: 전체 240개 테스트 통과.

#### 프런트엔드 빌드 시 recharts 모듈 누락

- 증상: 관리자 AI 정확도 화면에서 recharts 모듈을 찾지 못해 빌드 실패.
- 원인: 패키지 명세에는 존재했지만 로컬 의존성이 설치되어 있지 않았다.
- 해결:

```bash
cd frontend
npm ci
npm run build
```

- 결과: 프로덕션 빌드 성공.
- 참고: npm 보안 취약점 경고 및 Next.js의 다중 lockfile 경고는 별도 확인이 필요하다.

### 12. 보안 및 한계

- AI API 키는 AI 서버의 환경 변수에서만 관리한다.
- 내담자 이름과 검사 반응 원문을 보고서 AI 요청에 포함하지 않는다.
- 구조적 요약표 원문 및 보고서 본문을 AI 호출 로그에 남기지 않는다.
- OpenAI 호출 시 `store=False`를 사용한다.
- 개발 및 평가에는 가상 검사 데이터를 사용한다.
- AI 보고서는 임상심리사의 검토를 보조하는 초안이며 자동 진단을 목적으로 하지 않는다.
- 출처를 확인한 통제와 스트레스 내성 영역의 전문 지식을 연동하였다.
- 해당 전문 지식의 임상적 검토는 완료되지 않았다.
- v16은 통제와 스트레스 내성만 해석한다. 나머지 영역은 초안에 나오지 않는다.
- 연령을 입력받지 않아 규칙 26개 중 연령 규준이 필요한 10개는 적용하지 않는다.
- 필수 해석을 본문에서 빠뜨렸는지는 프로그램이 검사하지 않는다.
- 보고서, 근거, 평가 상세는 Spring이 AES-256-GCM으로 암호화해 DB에 저장한다. AI 서버는 저장하지 않는다.
- 본문의 임상적 타당성과 진단 표현 금지는 프롬프트 지침만으로 완전히 보장할 수 없다.
- 본문은 주요 지표의 수치만 검사하며 문장 전체를 검증하지는 않는다.
- 최대 출력 토큰 4,096의 적정성은 다양한 요약표를 대상으로 추가 검증해야 한다.

### 13. 향후 검증 및 개선

- 다양한 가상 요약표를 활용한 실제 OpenAI API 및 Spring 연동 추가 검증
- 가상 구조적 요약표 기반 평가 데이터셋 구축
- 프롬프트 버전별 출력 정확성 및 해석 품질 비교
- 토큰 사용량, 비용 및 응답 시간 비교
- 전문가 검토를 통한 임상적 해석 타당성 평가
- 전문 지식의 임상적 검토 및 나머지 해석 영역 확장
- Judge 점수와 전문가 평가의 비교
- 보고서 평가 화면

### 14. 전문 지식과 단계별 해석

#### 현재 구조(v16)

요약표를 `report_knowledge/control_v2.json`의 규칙 26개로 판정한다. 규칙마다 출처(「로르샤하 해석 입문」 2장)의 쪽수가 있다.

| 단계 | 규칙 | 하는 일 |
|---:|---|---|
| 1 | CONTROL_001~005 | Adj D와 CDI로 초기 가설을 세운다 |
| 2 | CONTROL_006~011 | 연령 규준에 비춘 EA로 가설을 검토한다. **지금은 적용하지 않는다** |
| 3 | CONTROL_012~017 | EB, EA, Lambda로 EA의 신뢰성을 본다. 015~017에 해당하면 멈춘다. 014는 지금 적용하지 않는다 |
| 4 | CONTROL_018~020 | 연령 규준에 비춘 Adj es로 과대·과소평가를 검토한다. **지금은 적용하지 않는다** |
| 5 | CONTROL_021~026 | eb, es, FM, SumC', SumV, SumT로 심리적 부담을 보충한다 |

연령을 입력받지 않으므로 연령 규준이 필요한 규칙 10개(006~011, 014, 018~020)는 건너뛰고 **16개만 판정에 쓴다.**

- 015에 해당하면 통제능력 평가를 포기하고, 016·017에 해당하면 초기 가설 대신 대체 소견을 쓴다.
- LLM에는 최종 해석과 필수 근거만 보낸다. 요약표 원본은 보내지 않으며, 근거도 LLM이 고르지 않는다.
- 값이 없거나 형식이 다른 지표는 추측하지 않는다.

#### v7~v11의 의미 검색

코드와 자료는 남아 있지만 v16에서는 쓰지 않는다.

- 조건 기반 규칙 5개와 EA, EB, Lambda 관련 전문 지식 3개
- 임베딩 `text-embedding-3-small`(1536차원), 사전 생성 벡터(JSON), 코사인 유사도, top_k=3
- 보고서를 만들 때 임베딩 API를 부르지 않는다.

#### 처리 흐름

현재(v16):

구조적 요약표 → 해석 규칙 판단(`report_knowledge/control_v2.json`)
→ 단계별 해석 결과 및 필수 근거 확정 → v16 프롬프트 구성
→ LLM 보고서 생성 → 근거 점수 및 본문 수치 검증

v16은 의미 검색과 사전 생성 벡터를 사용하지 않는다.

v7~v11:

구조적 요약표 → 허용 근거 지표 추출 → 조건 기반 규칙 판단
→ 필수 전문 지식 검색 → 의미 검색 → 결과 병합
→ 근거 지표 검증 → v7 프롬프트 구성
→ LLM 보고서 생성 → 최종 근거 점수 검증

#### 검증 정책 및 한계

- 규칙 판단은 조건 충족, 불충족, 판단 불가를 구분한다.
- v7부터는 null 근거 지표를 제외하고 원본 요약표의 null은 유지한다. 0, 0.0, False는 유효한 값이다.
- v7~v11의 전문 지식이나 검색 질의를 바꾸면 벡터를 다시 만들어야 한다. 벡터가 맞지 않으면 경고를 남기고 의미 검색 없이 필수 지식만으로 만든다. 의미 검색이 품질을 높이는지는 입증하지 않았다.
- 출처 확인은 임상적 타당성 검증 완료를 의미하지 않는다.
- 기존 v1~v15 프롬프트와 내부 API 응답 형식을 유지한다.
