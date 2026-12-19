# tests/report-frontend — 보고서 화면 프런트 회귀 테스트

#32(보고서 수동 저장), PR #31(구조적 요약 확정 오류, 계정 페이지), PR #36(Word 다운로드 및 인증 오류)의 프런트 동작을 검증하는 **독립 테스트 패키지**다.

- `frontend/package.json`, `frontend/package-lock.json`은 건드리지 않는다. 이 폴더에 따로 `package.json`과 `package-lock.json`을 둔다.
- 운영 코드는 **읽기만** 한다. 테스트를 실행할 때마다 `frontend/`의 최신 코드를 임시 폴더 `app-copy/`로 새로 복사해서 렌더링한다.
- 기본 단위 테스트는 실제 백엔드, AI 서버, 유료 API를 부르지 않는다. API는 가짜 서버(`fakeServer32.js`)나 `fetch` 가로채기로 대신한다.

## 구성

```
tests/report-frontend/
├─ package.json / package-lock.json   독립 의존성 (vitest 3.2.7, react 19.1.0 = frontend와 같은 버전)
├─ vitest.config.js                    기본 회귀 대상: tests/** (392개)
├─ vitest.legacy.config.js             보관용 구 자동 저장 테스트 전용
├─ .gitignore                          app-copy, node_modules, .env, 로그, 결과물, 검사 데이터 제외
├─ scripts/
│  ├─ prepare-app-copy.mjs             frontend → app-copy 새로 복사(실행 준비 스크립트)
│  └─ global-setup.mjs                 vitest 시작 시 위 스크립트를 자동 실행
├─ stubs/                              next/link, next/navigation 대체본
├─ e2e/captured_errors.json            PR #31 테스트가 쓰는 백엔드 오류 응답 표본(로컬 서버에서 수집, 개인 정보 없음)
├─ tests/                              ← 기본 회귀 대상
│  ├─ issue32/
│  │  ├─ fakeServer32.js               가짜 API 서버
│  │  ├─ manual-save.test.js           #32 최종 단위 테스트 85개
│  │  └─ issue32-v2.test.js            #32 v2 단위 테스트 69개
│  ├─ pr31_regression/
│  │  ├─ summary-confirm-errors.test.js  9개
│  │  └─ account-pages.test.js           8개
│  ├─ pr36_integration/
│  │  └─ word-download-auth.test.js      24개
│  └─ pr45_auth_pages/
│     └─ auth-pages-policy.test.js       25개
├─ legacy/autosave/                    보관용(기본 실행 제외) 구 자동 저장 테스트 29개 + fakeServer.js
├─ browser-e2e/                        실브라우저 E2E(별도 실행, 별도 package.json)
│  ├─ pr36/
│  │  ├─ pr36_browser_check.mjs         Word 다운로드 및 401 브라우저 검증
│  │  └─ stub_backend.mjs               로컬 모의 백엔드
│  └─ pr45/
│     └─ pr45_real_chrome.mjs            실제 세션 만료 및 인증 정책 검증
└─ tools/                              일반 회귀 테스트가 아닌 관찰·변이 시험 도구
   ├─ backend_filler_probe.mjs
   └─ mutate.py
```

| 묶음 | 파일 | 개수 | 기본 실행 |
|---|---|---:|:---:|
| #32 최종 | tests/issue32/manual-save.test.js | 85 | O |
| #32 v2 | tests/issue32/issue32-v2.test.js | 69 | O |
| PR #31 회귀 | tests/pr31_regression/*.test.js | 17 | O |
| PR #36 회귀 | tests/pr36_integration/word-download-auth.test.js | 24 | O |
| PR #40 리뷰 집중 | tests/report_error_recovery/review-focus.test.js | 47 | O |
| PR #40 리뷰 수정 | tests/report_error_handling/fix1-verify.test.js | 63 | O |
| PR #40 상태 분류 | tests/report_status_policy/status-policy.test.js | 62 | O |
| PR #45 인증 정책 | tests/pr45_auth_pages/auth-pages-policy.test.js | 25 | O |
| **합계** | | **392** | |
| 구 자동 저장(보관) | legacy/autosave/report.test.js | 29 | X |

## 실행 방법

필요한 것: Node.js 20.11 이상, npm. (작성 시 Node 24.20.0 / npm 11.19.0에서 확인)

```bash
cd tests/report-frontend
npm ci          # 처음 한 번 (이 폴더의 package-lock.json 기준)
npm test        # 392개 실행. 시작할 때 frontend → app-copy 를 자동으로 새로 복사한다
```

| 명령 | 내용 |
|---|---|
| `npm test` | 기본 회귀 392개 (정상 통과 391개, 예상 실패 1개) |
| `npm run test:issue32` | #32만 (154개) |
| `npm run test:pr31` | PR #31만 (17개) |
| `npx vitest run tests/pr36_integration` | PR #36만 (24개) |
| `npm run copy-app` | app-copy 만 새로 만들기(테스트 실행 없음) |
| `npm run test:legacy-autosave` | 보관용 구 자동 저장 테스트(현재 코드에선 실패가 정상, 아래 참고) |

frontend가 `../../frontend`가 아닌 곳에 있으면 `FRONTEND_DIR`로 지정한다.

```bash
FRONTEND_DIR=/path/to/repo/frontend npm test          # bash
$env:FRONTEND_DIR="C:\path\to\repo\frontend"; npm test   # PowerShell
```

> npm 11에서 `esbuild ... install scripts not yet covered by allowScripts` 경고가 나올 수 있다. 플랫폼별 esbuild 바이너리 패키지로 동작하므로 테스트 실행에는 지장이 없다(작성 시 확인).

### 오래된 운영 코드 복사본을 쓰지 않는 장치

- `vitest.config.js`의 `globalSetup`이 **매 실행마다** `app-copy/`를 지우고 `frontend/`의 `app/`, `components/`, `lib/`, `jsconfig.json`을 다시 복사한다. `npm test`든 `npx vitest run ...`이든 같다.
- 복사 결과는 `app-copy/.app-copy.json`(복사 시각, 파일 수, 전체 sha256)에 남고, 실행 첫 줄에 `[app-copy] ... 파일 N개 새로 복사 (tree sha256 …)`가 찍힌다.
- frontend를 찾지 못하면 테스트를 시작하지 않고 멈춘다(예전 복사본으로 넘어가지 않는다).
- `REPORT_FE_SKIP_COPY=1`은 `tools/mutate.py`(변이 시험) 전용 예외다. tools/mutate_fix2.py에서도 사용한다. 일반 회귀 테스트에는 쓰지 않는다.
- frontend의 react 버전과 이 패키지의 react 버전이 다르면 경고를 찍는다.

## 저장소 반영 방법

1. 이 폴더를 저장소 루트의 `tests/report-frontend/`에 그대로 둔다. `node_modules/`, `app-copy/`는 옮기지 않는다(있어도 `.gitignore`로 빠진다).
2. 저장소 루트에서 `git status`로 아래만 추가되는지 확인한다. `frontend/` 아래는 바뀌지 않아야 한다.
3. `cd tests/report-frontend && npm ci && npm test` → `Tests 392 passed (392)` (it.fails 예상 실패 1개 포함).

커밋 대상: `README.md`, `.gitignore`, `package.json`, `package-lock.json`, `vitest.config.js`, `vitest.legacy.config.js`, `scripts/`, `stubs/`, `e2e/captured_errors.json`, `tests/`, `legacy/`, `browser-e2e/`(`package.json`, `package-lock.json`, `*.mjs`), `tools/`.

커밋 제외(`.gitignore`): `app-copy/`, `node_modules/`, `.env*`, `*.log`, `results/`, `browser-e2e/*_result.json`, `browser-e2e/dl/`, `*.docx`, `*.png`, `data/`, `*.mv.db`.

## 보관용 테스트

구 자동 저장 테스트 29개는 수동 저장 정책과 일치하지 않아 기본 회귀 대상에서 제외한다.
기존 테스트 기대값 변경 과정과 과거 브라우저 및 변이 시험 결과는 [상세 검증 이력](VERIFICATION_HISTORY.md)을 참고한다.

## 브라우저 E2E (별도 실행)

단위 테스트와 달리 **실제 서버가 필요**하다. 공용·운영 DB에 대고 돌리지 말 것: `seed.mjs`가 매번 가상 검사(`clientCode: "E2E-TEST"`)를 만든다.

준비

1. 백엔드(Spring): H2 프로필, AI는 `dummy`(application.yml 기본값), 포트 18080, CORS에 `http://localhost:13000` 허용. **새 H2 파일 DB를 따로 지정**할 것.
   - 예: `SERVER_PORT=18080 SPRING_PROFILES_ACTIVE=h2 SPRING_DATASOURCE_URL="jdbc:h2:file:<임시폴더>/inksight;MODE=MySQL" INKSIGHT_STORAGEPATH=<임시폴더>/data INKSIGHT_CRYPTO_KEY=<임의 32바이트 base64> INKSIGHT_CORS_ORIGINS=http://localhost:13000 java -jar backend/build/libs/inksight-0.0.1-SNAPSHOT.jar`
2. 프런트: `cd frontend && npm run build && NEXT_PUBLIC_API_BASE_URL=http://localhost:18080 npx next start -p 13000`
3. 로컬에 Google Chrome 설치(스크립트가 `channel: "chrome"` 사용). `e2e3_issue32_v2.mjs`의 Word 검사에는 `unzip` 명령이 필요하다.

실행

```bash
cd tests/report-frontend/browser-e2e
npm ci
node e2e4_issue32_v2.mjs            # #32 v2 (73)
node e2e3_issue32_v2.mjs            # #32 수동 저장 (60)
node e2e2.mjs                       # 재사용 (27, #11 실패는 알려진 문제)
node e2e.mjs $(node seed.mjs | node -pe "JSON.parse(require('fs').readFileSync(0)).id")   # 재사용 (37), 검사 id 인자 필요
```

- 주소가 다르면 `E2E_FE_URL`(기본 `http://localhost:13000`), `E2E_API_URL`(기본 `http://localhost:18080`)로 바꾼다.
- 결과 `*_result.json`, 내려받은 `dl/*.docx`는 커밋 대상이 아니다.

## tools/ — 일반 회귀 테스트가 아님

| 파일 | 용도 | 실행 |
|---|---|---|
| `backend_filler_probe.mjs` | **관찰용**. 백엔드 확정 API가 채움 문자(U+3164, U+115F, U+1160, U+2800, U+FFA0)만 있는 보고서를 막는지 직접 호출로 확인. 합격/불합격 판정 없음(INFO 출력) | E2E와 같은 서버 준비 후 `node tools/backend_filler_probe.mjs` (browser-e2e 의 `npm ci` 불필요) |
| `mutate.py` | **변이 시험**. app-copy의 ReportSection.js에만 변이 14종을 넣고 `tests/issue32`를 돌린 뒤 원복. 운영 코드는 건드리지 않음 | `npm ci` 후 패키지 폴더에서 `python tools/mutate.py` (수 분 소요) |

## 재현 환경의 한계

1. 단위 테스트는 jsdom + 가짜 API 서버다. 실제 네트워크, 브라우저 렌더링, Spring 동작은 검증하지 않는다. `next/link`, `next/navigation`, Toast, 일부 하위 컴포넌트(ReplaceWordsModal, CodingSection)는 대체본·mock이다.
2. app-copy는 `app/`, `components/`, `lib/`, `jsconfig.json`만 복사한다. Next 설정(`next.config.mjs`), 환경 변수, `public/`은 반영되지 않는다. CSS는 `css: false`로 처리하지 않는다.
3. 테스트 의존성(react 19.1.0)은 frontend와 같은 버전으로 고정했지만 frontend 의존성이 바뀌면 이 패키지도 함께 맞춰야 한다(다르면 경고 출력).
4. `e2e/captured_errors.json`은 특정 시점 로컬 백엔드에서 수집한 오류 응답 표본이다. 백엔드 오류 문구가 바뀌면 PR #31 테스트도 갱신해야 한다.
5. 브라우저 E2E의 장애 재현은 Playwright 가로채기(응답 유실, 위조, 500)이고 실제 네트워크 단절이나 서버 장애가 아니다. Chrome, 로컬 Spring, next start가 필요해 CI에 바로 넣기 어렵다.
6. 백엔드 `ReportService.confirm`은 채움 문자만 있는 보고서 확정을 200으로 허용한다(프런트만 막음). `backend_filler_probe.mjs`로 관찰만 했고 이 패키지는 고치지 않는다.
7. 미수정 보고서 확정 POST 대기 중 이동 보호 없음(v2 D6), SPA 뒤로/앞으로 가기·`router.push` 미보호(5-8, e2e2 #11)는 알려진 한계로 테스트에 관찰 항목으로 남아 있다.
8. 테스트 파일은 Windows(Git Bash/PowerShell)에서 확인했다. macOS/Linux에서는 실행해 보지 않았다(인증 검증 스크립트는 격리 데이터 경로 환경변수 설정 필요).


## 현재 인증 및 오류 처리 정책

- 보고서 분석 화면에서 401 응답이 발생해도 자동으로 로그인 화면으로 이동하지 않는다.
- 저장 실패 시 편집 내용을 유지하고 서버 오류 사유를 표시한다.
- 미저장 내용의 저장이 실패하면 확정 요청을 보내지 않는다.
- 확정 결과가 불확실하면 서버 상태 확인을 우선한다.
- 이전 저장 결과가 불확실하면 이후 요청 거절만으로 불확실성을 해제하지 않는다.
- 저장 전 거절 상태는 400, 401, 403, 404, 405, 409, 415로 제한한다.
- Word 다운로드 및 다시 고치기 실패 시 오류를 표시한다.

## 최신 단위 테스트 결과 (2026-12-18)

| 테스트 파일 | 테스트 수 |
|---|---:|
| auth-pages-policy.test.js | 25 |
| 계정 페이지 테스트 | 8 |
| 요약표 확정 테스트 | 9 |
| word-download-auth.test.js | 24 |
| review-focus.test.js | 47 |
| issue32-v2 테스트 | 69 |
| fix1-verify.test.js | 63 |
| 수동 저장 기본 테스트 | 85 |
| status-policy 테스트 | 62 |
| 합계 | 392 |

- 테스트 파일: 9/9
- 정상 통과: 391개
- 예상 실패(it.fails): 1개
- 예상하지 않은 실패 및 스킵: 0개
- 원본 프로젝트 실행 시간: 25.44초
- React act 경고: 1건
- 실제 유료 AI API 호출: 0건

PR #45 통합 이후 실행한 결과이며 PR #51의 모든 변경 사항을 대상으로 전체 회귀 테스트를 다시 실행한 결과는 아니다.

## 기존 브라우저 E2E 인증 준비

PR #39 이후 실제 검사 API에는 로그인 세션이 필요하다.
기존 브라우저 E2E는 e2e_auth/legacy_login_preload.mjs를 이용한 로그인 세션 준비가 필요하다.

- E2E_DATA_DIR: 실제 존재하는 격리 테스트 데이터 폴더.
- E2E_API_URL 및 E2E_FE_URL: 격리 서버 주소.
- PLAYWRIGHT_DIR: 선택 설정.
- 세션 만료 검증: SERVER_SERVLET_SESSION_TIMEOUT=1m.
- 프런트엔드 빌드 시 NEXT_PUBLIC_API_BASE_URL을 실제 테스트 백엔드 주소와 일치시킨다.
- 기존 브라우저 스크립트는 실패해도 종료 코드가 0일 수 있으므로 결과 본문을 확인한다.
- 기존 안전장치는 모든 운영 데이터 경로를 보호하지 않는다.
- 실제 운영 DB 및 내담자 데이터에 연결된 서버에서는 실행하지 않는다.
- 상세 인증 실행 환경과 과거 검증 결과는 검증 이력 문서를 참고한다.

## 실제 Chrome 인증 회귀 테스트

PR #45 인증 정책 집중 검증 스크립트:

`browser-e2e/pr45/pr45_real_chrome.mjs`

필수 환경 변수:

- E2E_DATA_DIR
- E2E_API_URL
- E2E_FE_URL
- E2E_OUT_DIR

PLAYWRIGHT_DIR은 필요한 경우 별도로 설정한다.

격리된 테스트 서버와 가상 검사 데이터만 사용한다.
실제 검사 데이터가 있는 backend/data를 사용하지 않는다.
출력 경로는 저장소 및 검사 데이터 폴더 외부로 지정한다.
로컬 서버만 허용하며 외부 브라우저 요청은 차단한다.

실행 예시:

    node browser-e2e/pr45/pr45_real_chrome.mjs

종료 코드:

- 0: 전체 검증 성공
- 1: 검증 실패 또는 실행 중 오류
- 2: 사전 안전 검사 실패

최종 격리 실행 결과는 27/27 통과이다.
이전 실행에서 재로그인 후 Word 다운로드 검증이 간헐적으로 실패했으며 원인은 확정되지 않았다.

## 현재 알려진 한계

- 저장 요청 무응답 시 편집 잠금이 유지되는 결함은 it.fails로 관리한다.
- SPA 뒤로/앞으로 가기, 프로그램 방식 이동 및 로그아웃에 대한 미저장 내용 보호는 완전하지 않다.
- 브라우저 강제 종료 시 미저장 편집 내용이 유실될 수 있다.
- 프런트엔드와 백엔드의 공백 및 채움 문자 검증 기준이 일부 다르다.
- React act 경고 1건이 남아 있다.
- 기존 npm audit 보안 취약점은 의존성 갱신 및 호환성 검증이 필요하다.
- 실제 MySQL 및 Firefox/Safari 환경의 최종 검증은 수행하지 않았다.
- 요약표 담당 결함 수정 반영 이후 전체 회귀 테스트를 재실행할 예정이다.

## 상세 검증 이력

[PR별 검증 결과 및 트러블슈팅](VERIFICATION_HISTORY.md)

과거 정책, 테스트 집계, 변이 시험, 인증 검증, 실행 환경 및 상세 트러블슈팅을 보존한다.
과거 검증 결과를 현재 실행 결과와 혼동하지 않도록 구분한다.
