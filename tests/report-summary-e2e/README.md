# ReportService 최종 요약표 연동 E2E

점수 확정(요약표 → 보고서) 흐름에서 최신 요약표가 AI 서버와 Word에 반영되는지 실서버로 확인한다. DB 직접 조회 여부에 대한 검증 범위는 아래 PR #46·#48 통합 이후 설명을 참고한다.
검증 항목은 31개이고, 모든 서버는 `127.0.0.1`에서만 뜬다. 합성 데이터만 쓰고 유료 API는 부르지 않는다.

## 파일

| 파일 | 역할 |
|---|---|
| `run_e2e_summary_link.py` | 서버 5개를 띄우고 시나리오(검증 31개)를 돌린 뒤 모두 내린다. 결과는 종료 코드로도 알려 준다 |
| `guard_proxy.py` | 외부 호출 감시 프록시. 들어온 요청을 모두 기록하고 403으로 끊는다 |
| `openai_stub.py` | OpenAI Responses API 흉내. 실제 OpenAI는 부르지 않는다 |
| `capture_proxy.py` | Spring → Python AI 서버 요청 본문을 저장하고 그대로 넘기는 프록시 |

## 준비

1. **격리 저장소**: InkSight 저장소를 새로 복제한 폴더. 운영 코드를 고치지 않으며 작업 중인 저장소가 아니어야 한다.
   - `.env`, `ai-server/.env`, `backend/.env` 가 **없어야** 한다. 있으면 실행을 거부한다.
     `ai-server/app/config.py` 가 `.env` 를 자동으로 읽어서 실제 키가 섞일 수 있기 때문이다.
   - `backend/data` 가 **없어야** 한다. 실제 검사 파일이나 로컬 DB일 수 있어서 있으면 실행을 거부한다.
   - `private-data/` 참조표가 있어야 한다. Spring은 `backend` 기준으로 `../private-data` 를 읽는다.
     이 폴더는 비공개 자료라 공개 저장소에는 없다.
2. **Spring jar**: 격리 저장소의 `backend` 에서 `gradlew bootJar -x test` 를 돌리면
   `backend/build/libs/inksight-0.0.1-SNAPSHOT.jar` 가 생긴다. 다른 jar를 쓰려면 `--jar` 로 지정한다.
3. **Python**: 이 스크립트를 실행한 Python(`sys.executable`)으로 AI 서버, 흉내 서버, 프록시도 띄운다.
   그 환경에 `ai-server/requirements.txt` 와 `requests` 가 설치돼 있어야 한다.
4. **Java 21**: `--java`, `JAVA_HOME`, `PATH` 의 `java` 순서로 찾는다.
5. **포트**: 19999(감시), 19901(흉내), 19900(AI), 19902(캡처), 19080(Spring)이 비어 있어야 한다.
   하나라도 쓰이고 있으면 실행하지 않고 종료 코드 1을 낸다.

## 실행

```bash
python run_e2e_summary_link.py --repo <격리 저장소> [--out <결과 폴더>] [--jar <jar>] [--java <java>]
```

옵션은 환경 변수로도 줄 수 있다. 같은 값을 옵션으로도 주면 옵션을 쓴다.

| 옵션 | 환경 변수 | 기본값 |
|---|---|---|
| `--repo` (필수) | `INKSIGHT_E2E_REPO` | 없음 |
| `--out` | `INKSIGHT_E2E_OUT` | `<시스템 임시 폴더>/inksight-e2e` |
| `--jar` | `INKSIGHT_E2E_JAR` | `<repo>/backend/build/libs/inksight-0.0.1-SNAPSHOT.jar` |
| `--java` | `INKSIGHT_E2E_JAVA` | `JAVA_HOME/bin/java` → `PATH` 의 `java` |

한 번 실행하는 데 2분쯤 걸린다. 대부분은 Spring이 뜨는 시간이다.

### 종료 코드

- `0`: 검증 31개가 모두 PASS
- `1`: 아래 중 하나라도 해당하는 경우
  - FAIL이 있거나, 31개 중 빠진 항목이 있거나, 중간에 멈춤(`X`)
  - 감시 프록시가 뜨지 않았거나, 자체 점검에 실패했거나, 끝나기 전에 죽음
  - 사전 점검 실패(저장소·jar·java가 없음, `.env` 또는 `backend/data` 가 있음, 포트가 이미 쓰임)

## 안전장치

- 하위 프로세스에는 `AI_*`, `OPENAI_*`, `ANTHROPIC_*`, `INKSIGHT_*`, `SPRING_*`, `SERVER_*`, `DB_*` 환경 변수와
  프록시·`JAVA_TOOL_OPTIONS` 계열을 물려주지 않는다. 그 위에 E2E 전용 값만 넣는다.
- Spring은 `h2` 프로필로 뜬다. 결과 폴더 안의 H2 파일 DB와 저장소 폴더를 쓰고, 암호화 키는 실행할 때마다 새로 만든다.
  `h2` 프로필이 넣는 시연용 더미 검사 10개(`C-01xx`)와 합성 검사 1개(`SYN-LINK-A`)만 생긴다.
- OpenAI 호출은 `OPENAI_BASE_URL` 로 로컬 흉내 서버에 보낸다. 그 밖에 외부로 나가는 요청은
  Python 쪽 `HTTP(S)_PROXY`·`ANTHROPIC_BASE_URL` 과 JVM 쪽 `-Dhttp(s).proxyHost` 설정으로 감시 프록시가 받아 403으로 끊는다.
- **G1 판정**(외부 호출 0건)은 아래 세 조건을 모두 만족해야 PASS다.
  예전에는 감시 프록시가 뜨지 않아 기록 파일이 없을 때도 PASS였는데, 이제는 FAIL이다.
  1. 기동 직후 자체 점검 요청(`/__inksight_e2e_guard_selftest__`)에 403을 돌려주고, 그 요청을 기록했다
  2. 시나리오가 끝날 때까지 프로세스가 살아 있었다
  3. 자체 점검 한 줄을 빼면 기록이 0줄이다

## 생성 파일

결과는 `<out>/e2e_YYYYMMDD_HHMMSS/` 에 실행마다 새 폴더로 쌓인다. 저장소 안에는 아무것도 만들지 않는다.
단, Python이 `ai-server` 안에 `__pycache__` 를 만들 수는 있다.

| 경로 | 내용 |
|---|---|
| `e2e_result.json` | 항목별 결과, `passed`·`failed`·`missing`·`exit_code`, 흉내 서버 호출 수 |
| `guard.log` | 감시 프록시 기록. 정상이면 자체 점검 1줄만 있다 |
| `guard_stdout.log`·`stub.log`·`ai.log`·`capture.log`·`spring.log` | 각 프로세스의 표준 출력·오류 |
| `stub_mode.json`·`stub_count.txt`·`stub_last_prompt.txt` | 흉내 서버의 응답 설정, 누적 호출 수(정상 4회), 마지막 사용자 프롬프트 |
| `captured/captured_NNN.json`·`response_NNN.json` | Spring → AI 요청 본문(내부 토큰 헤더는 빼고 저장)과 응답. 정상 3건 |
| `db/inksight.mv.db`(+`.lock.db`) | 임시 H2 DB |
| `store/exams/*.json`·`store/audit/*.jsonl` | 임시 검사 파일(암호화됨), 감사 기록 |
| `word_1.docx` ~ `word_4.docx` | 단계별로 내려받은 Word |

결과 폴더에는 합성 데이터만 있다. 그래도 저장소에 커밋하지 않는다.

## 검증 항목(31개)

| ID | 내용 |
|---|---|
| S1 · S2 | 부호 확정 후 SUMMARY 상태이고 요약표가 14개 영역이다. 요약표 수정 후 검사 문서에도 최신 14개 영역의 값과 자료형이 반영된다 |
| W1 · W2 · W3 | SUMMARY Word에는 DB 최신 점수가 나오고 계산 당시 값은 없다. 내려받기 전후 검사 문서 요약표 전체의 값과 자료형이 동일하다 |
| F1 ~ F4 | AI가 실패하면 5xx를 반환하고 상태와 API로 조회한 검사 문서 요약표 전체가 유지된다. 실패할 때도 요청에는 DB 최신 값이 실렸고, 흉내 서버까지 도달했다 |
| C1 ~ C8 | 확정이 200·REPORT로 끝나고, Spring→AI 요청은 1건이다. 수정값·14개 영역 전체의 값·자료형·키 순서가 맞고, AI 서버는 200을 낸다. LLM 입력이 Spring이 보낸 요약표와 같고, 흉내 서버 호출은 1회다 |
| P1 · P2 · P3 | 확정 후 검사 파일이 보낸 요약표와 같고, `confirmed=true` 이며 note가 유지된다. basis에 R=77이 있다 |
| D1 · W4 | REPORT 단계에서 요약표를 수정하면 409다. 이 단계 Word는 생성 당시 점수다 |
| R1 · R2 · W5 · R3 · R4 · R5 | 보고서 저장, 확정(COMPLETE), COMPLETE Word, 확정 취소, 재개 후 저장이 되고, 그동안 AI 호출이 없다 |
| W6 · G2 | 요약표로 돌아간 뒤 Word는 DB 최신 값이다. 다시 생성하면 최신 R=55가 전달되고 나머지 수정값은 유지된다 |
| G1 | 외부 호출 0건(위 안전장치 참고) |


## 추가 실행 주의사항

- 감시 프록시는 시스템 전체의 외부 통신을 차단하는 방화벽이 아니다.
- 결과 출력 경로(--out)는 Git 저장소 외부의 별도 임시 폴더로 지정한다.
- 실제 내담자 데이터, API 키, 임시 DB 및 테스트 결과물을 커밋하지 않는다.

## PR #46·#48 통합 이후 테스트 계약 변경 (2026-12-18)

- 요약표 수정 API를 PUT /api/exams/{id}/summary 로 변경하였다.
- 합성 반응의 부호 확정 준비 과정에 areaConfirmed 및 reviewedWarnings 요청을 반영하였다.
- CODING_WARNINGS 응답에 한해서만 서버가 반환한 경고 메시지를 전달하여 재시도한다.
- 실제 내담자 검사의 경고를 자동 승인하는 운영 기능이 아니다.
- S2는 수정된 요약표 14개 영역 전체의 값·자료형 동기화를 검증한다.
- W3와 F2는 각각 요청 직전과 이후의 검사 문서 요약표 전체를 비교한다.
- 기존 검증 ID 31개와 외부 호출 감시 및 실행 전 안전장치를 유지한다.

PR #46 이후 DB 요약표와 검사 문서 요약표가 함께 갱신된다.
따라서 정상적인 API 흐름에서 두 값이 일치하므로 이 E2E만으로는
보고서가 DB를 직접 조회하는지 구분할 수 없다.
SUMMARY 단계에서 DB와 검사 문서의 값이 서로 다른 경우의 최신 DB 값 참조 여부는
ReportSummaryLinkTest 단위 테스트에서 검증한다.
ReportSummaryLinkIntegrationTest는 현재 저장 정책에 따른 연동과 REPORT 이후 DB 변경 시 스냅샷 유지 등을 검증한다.

### PR #46·#48 통합 이후 실제 E2E 실행 결과

| 항목 | 결과 |
|---|---:|
| 전체 검증 | 31 |
| 통과 | 31 |
| 실패 | 0 |
| 누락 | 0 |
| 중복 | 0 |
| 종료 코드 | 0 |
| 로컬 LLM stub 호출 | 4 |
| 유료 API 호출 | 0 |

- 기준 develop: 87c3998.
- 격리 저장소에서 새로 빌드한 Spring jar를 사용하였다.
- 합성 반응 20개 중 10개는 최초 부호 확정 요청에서 200을 반환하였다.
- 나머지 10개는 CODING_WARNINGS 409 응답 이후 서버가 반환한 경고 메시지를 전달하여 각각 한 번만 재시도하였으며 모두 200을 반환하였다.
- 신규 요약표 API의 수정 요청 2건은 200, REPORT 단계 수정 요청 1건은 409를 반환하였다.
- S2, W3, F2의 비교 차이는 모두 0건이었다.
- e2e_result.json에서 실패, 누락 및 중복이 없음을 확인하였다.
- 감시 프록시에는 자체 점검 기록 1줄만 존재하였다.
- 실제 검사 데이터와 .env를 복사하지 않았다.

### 현재 검증의 한계

- DB 요약표와 검사 문서 요약표가 함께 갱신되므로 정상 API 흐름만으로는 DB 직접 조회 여부를 구분할 수 없다.
- 합성 검사의 반응 수는 R=20이며 note가 처음부터 null이다. 따라서 요약표 수정 과정에서 기존 note가 유실되는 결함은 이 E2E로 검출할 수 없다.
- note 유실 결함은 Spring ReportSummaryLinkIntegrationTest에서 별도로 검출하였다.
- W3와 F2는 API로 조회한 검사 문서 요약표의 값과 자료형을 비교하며 암호화 파일의 바이트 전체를 비교하는 검증은 아니다.
- 실제 MySQL, AWS 배포 환경 및 유료 LLM을 사용한 검증은 수행하지 않았다.
