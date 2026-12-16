# InkSight AI 서버

Spring이 부르는 내부 API(FastAPI, 포트 8000). 반응 하나를 받아 부호 초안을 돌려준다. 외부에 열지 않는다.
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
cp .env.example .env          # AI_PROVIDER, AI_API_KEY_OPENAI·AI_API_KEY_ANTHROPIC 채우기 (키 없이 시험: AI_PROVIDER=fake)
uvicorn app.main:app --port 8000
```

Spring에서 쓰려면 백엔드를 다음 환경 변수로 켠다.

```bash
INKSIGHT_AI_PROVIDER=server
AI_SERVER_URL=http://localhost:8000
```

- API 키는 `.env`(AI 서버)에만 둔다. Spring과 브라우저는 키를 모른다.
- 검사지 사진 읽기만 Claude Haiku로 쓰려면 `ai-server/.env`에 `AI_OCR_PROVIDER=anthropic`, `AI_API_KEY_ANTHROPIC=…`(모델은 기본 `claude-haiku-5-5`)를 넣고 AI 서버를 다시 켠다. 부호 제안 쪽 `AI_PROVIDER`는 그대로 둘 수 있다. 백엔드는 `INKSIGHT_AI_OCR_PROVIDER=server`로 켠다. 켠 뒤 `GET /health`의 `ocr_provider`·`ocr_model`로 확인한다.
- 서버 로그에는 걸린 시간·요청 횟수·토큰만 남기고 반응 원문은 남기지 않는다.
- 상태 확인: `GET /health` (회사, 모델, 프롬프트 버전과 지문)

## 파일

| 위치 | 내용 |
|---|---|
| `app/main.py` | `POST /coding/suggest`, `POST /ocr/read`, `GET /health` |
| `app/coding.py` | 가리기 → LLM 호출 → 형식 검사 → 재요청 규칙 |
| `app/ocr.py`, `prompts/ocr-v1.md`, `prompts/ocr-review-v1.md` | 검사지 사진 읽기: `POST /ocr/read`(JPEG 바이트 → 초안 JSON 글). 재요청은 최대 3번, 분량 초과(422)·거절(502)·한도 초과(503)는 다시 요청하지 않음. 1차(싼 모델)가 `needsReview`로 표시한 행만 `rowBox`로 잘라 `AI_OCR_REVIEW_MODEL_*`(기본 Sonnet 5.5)로 다시 읽고, 실패하면 1차 결과를 그대로 쓴다 |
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
../.venv/Scripts/python make_tests.py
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
python -m pytest
```
