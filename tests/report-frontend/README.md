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

## 기존 실패 테스트와 제외 사유

### 1. #32 최종 85개 중 13개: 기대값 변경(정책 변경, 결함 아님)

ReportSection.js 2차 수정 전 기대값 그대로 돌리면 85개 중 **72 성공 / 13 실패**였다. 아래 정책 변경에 맞춰 기대값만 바꿨고, 테스트 삭제나 조건 완화는 없다(검증 항목은 오히려 늘었다). 각 위치에 `[v2 정책 변경]` / `[v2 결함 해소]` 주석으로 근거가 있다.

| 테스트 | 이전 기대 | 바뀐 기대 | 근거 |
|---|---|---|---|
| 2-7 | 실패 후 되돌리면 '✓ 저장 완료', 저장 비활성 | '저장 결과 확인 필요 · 다시 저장', 저장 활성, 재저장하면 완료 | `dirty = … \|\| saveUncertain` |
| 2-7b (관찰) | 화면 '저장 완료' ↔ 서버 다른 글 | 되돌려도 확인 필요, 재저장하면 서버와 화면 일치 | 이전 관찰 문제 해결 |
| 3-4 | "저장되었지만 확정 결과를 확인하지 못했습니다" | getAnalysis 1회 후 "보고서 내용은 저장되었지만 확정하지 못했습니다" | 확정 오류 시 상태 조회 |
| 3-6 ×4 | 응답 불일치 → '저장 완료 · 확정 실패' | 조회 결과 서버 COMPLETE → 완료 화면 | 같음(실제 REPORT인 경우는 v2 B3/B4/B8에서 검증) |
| 3-6b (관찰) | 재시도하면 409로 막힘 | 재시도 없이 완료 화면, 추가 POST 0 | 이전 관찰 문제 해결 |
| 3-7c ×3 (관찰) | U+3164 / U+115F·U+1160 / U+2800 → 확정 활성 | 비활성, API 0 | 채움 문자 정규식 추가 |
| 5-1b | 실패 후 되돌리면 이동 경고 해제 | 되돌려도 유지, 재저장 성공 후 해제 | needsProtection |
| 5-5b 일부 | target="_TOP" → 확인창 없음 | 확인창 1회 | `_top`·`_parent` 가드 추가 |

### 2. 구 자동 저장 테스트 29개: 보관만, 기본 실행 제외

`legacy/autosave/report.test.js`는 #32 이전의 **자동 저장**(입력 후 일정 시간 뒤 PUT)을 전제로 한다. #32에서 저장 방식이 **수동 저장**으로 바뀌어 기대 동작 자체가 다르므로 현재 코드에서 돌리면 실패하는 것이 정상이다. 이력 보존용으로만 두고 `tests/` 밖에 있어 `npm test`에 포함되지 않는다. 마지막 #32 재검증에서도 지시에 따라 실행하지 않았다.

### 3. 브라우저 E2E

| 스크립트 | 결과(2026-12-17 재검증) | 비고 |
|---|---|---|
| e2e4_issue32_v2.mjs | 73 / 73 | #32 v2 신규 |
| e2e3_issue32_v2.mjs | 60 / 60 | F 블록 1곳 기대값 변경(위 3-6과 같은 이유) |
| e2e.mjs | 37 / 37 | 재사용, 수정 없음 |
| e2e2.mjs | 26 / 27 | **#11 SPA 뒤로 가기 실패** — 이미 알려진 문제(이동 가드가 history 이동을 못 잡음), 재조사 대상 아님 |

- 수정 전 `e2e3_issue32.mjs`는 F 블록에서 `waitStatus("확정 실패")` 시간 초과로 중단(43 PASS 후)됐다. 정책 변경 때문이며 `e2e3_issue32_v2.mjs`가 이를 대체하므로 패키지에는 v2만 넣었다.

### 4. 변이 시험

14종 중 13종 검출. **M10**(초안 복원 핸들러의 불확실 가드 제거)은 React가 `disabled` 기준으로 클릭을 막고 onChange도 같은 가드를 가져 관찰할 수 없는 등가 변이(결함 아님).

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

## PR #36 통합 검증 및 트러블슈팅

### 1. 검증 환경 및 최종 결과

2026-12-17, develop(0d876d5)을 통합한 #32 작업 브랜치에서 검증하였다.

| 테스트 | 통과 |
|---|---:|
| #32 수동 저장 기본 | 85/85 |
| #32 수동 저장 안정성 개선 | 69/69 |
| PR #31 구조적 요약 확정 오류 | 9/9 |
| PR #31 계정 페이지 | 8/8 |
| PR #36 Word 다운로드 및 인증 오류 | 24/24 |
| 단위 테스트 합계 | 195/195 |

- 원본 프로젝트에서 npm ci 및 npm test 실행 성공
- 테스트 파일 5개, 테스트 195개 통과
- 실패 0개, 스킵 0개
- 실행 시간 6.85초
- 최신 frontend 파일 68개를 app-copy로 복사하여 검증
- 실제 유료 AI API 호출 없음

별도 격리 환경에서 수행한 PR #36 집중 검증:

| 검증 | 결과 |
|---|---:|
| Chrome 및 로컬 모의 백엔드 | 13/13 |
| 실제 Spring 요청 | 8/8 |
| Next.js 빌드 | 성공 |
| ESLint | 오류 0개, 경고 0개 |

위 브라우저 및 Spring 검증은 단위 테스트 195개와 별도의 검증이다. 브라우저 스크립트를 최종 패키지 위치로 옮긴 이후에는 재실행하지 않았다.

### 2. Word 다운로드 방식 변경에 따른 회귀 테스트 실패

PR #36 통합 직후 기존 단위 테스트 171개 중 165개가 통과하고 6개가 실패하였다.

원인:

- 기존 테스트는 Word 다운로드를 링크와 docxUrl 호출로 검증하였다.
- PR #36은 다운로드 버튼과 downloadDocx API 호출 방식으로 변경하였다.
- 기존 테스트의 요소 검색 및 API mock이 변경된 인터페이스와 일치하지 않았다.

해결:

- fakeServer32.js의 Word 다운로드 mock을 downloadDocx 방식으로 변경하였다.
- manual-save.test.js와 issue32-v2.test.js의 Word 요소 검색 조건을 버튼으로 변경하였다.
- 6-6 테스트는 downloadDocx(1) 호출 1회, 확인창 없음, 링크 아님, 오류 알림 없음으로 검증하였다.
- 기존 테스트 삭제, 스킵 추가 또는 검증 조건 완화는 수행하지 않았다.
- 보관용 legacy/autosave 테스트는 수정하지 않았다.

기존 테스트 171개와 신규 테스트 24개를 합쳐 최종 195개 전체 통과를 확인하였다.

### 3. Word 다운로드 및 오류 처리 검증

- 쿠키를 포함한 다운로드 요청
- 서버가 제공하는 한글 파일명 처리
- 다운로드용 Blob URL 해제
- 중복 다운로드 요청 방지
- 다운로드 중 다른 보고서 작업 차단
- 404, 409, 500 응답의 서버 오류 메시지 표시
- 비정상 오류 응답 및 네트워크 실패 처리
- 다운로드 실패 후 재시도 가능 여부

### 4. 인증 만료 및 미저장 내용 보호

PR #36 통합 당시에는 401 응답을 모의 API 응답으로 검증하였다.

- 저장 요청이 401로 실패하면 확정 요청을 진행하지 않는다.
- 미저장 내용이 있는 상태에서 로그인 화면으로 이동할 경우 브라우저 이동 경고가 발생한다.
- 이동을 취소하면 편집 내용이 유지된다.
- 다른 탭에서 재로그인한 뒤 저장을 다시 시도할 수 있다.
- 이동을 허용하면 저장하지 않은 내용이 유실될 수 있다.
- Word 다운로드의 401 오류는 오류 알림으로 표시한다.

PR #36 통합 당시에는 실제 Spring의 검사 API가 비로그인 접근을 허용하여 실제 세션 만료에 따른 401 응답을 검증하지 못하였다. PR #39 통합 후 실제 세션 만료 및 인증 오류를 검증하였다.

PR #39에서 검사 API의 로그인 필수 정책이 적용되었다. 검사별 접근 권한은 공통 보안 영역의 후속 검토 사항이다.

### 5. React act 경고

최종 단위 테스트 실행 중 manual-save.test.js의 6-6 Word 다운로드 테스트에서 React act 경고가 1건 발생하였다.

비동기 상태 갱신을 테스트가 충분히 기다리지 않은 것으로 추정된다. 테스트 자체는 통과하였으나 비동기 검증 방식의 개선이 필요하다.

### 6. 테스트 의존성 보안 취약점

2026-12-17 npm audit 결과:

- moderate 1건, critical 2건
- @vitest/mocker: 경로 탐색 및 코드 삽입 관련 취약점
- tinypool: Prototype Pollution 및 원격 코드 실행 관련 취약점
- vitest: 취약한 하위 의존성 사용

관련 보안 권고:

- https://github.com/advisories/GHSA-82fw-gwwq-j7x9
- https://github.com/advisories/GHSA-qxg6-89mg-rqv8
- https://github.com/advisories/GHSA-5gmw-xhrv-c9v3
- https://github.com/advisories/GHSA-85c8-ppgw-ccpr

현재 독립 테스트 패키지는 Vitest 3.2.7을 사용한다. npm audit은 Vitest 5.1.2로의 메이저 버전 변경을 제안하였다.

호환성 검증 없이 npm audit fix --force를 실행하지 않는다. 의존성 개선 전까지 신뢰할 수 있는 로컬 코드만 테스트하며 테스트 서버를 외부에 노출하지 않는다.

운영 frontend의 package.json 및 package-lock.json은 변경하지 않았다. 위 audit 결과는 독립 테스트 패키지에 대한 결과이며 운영 frontend의 보안 검증 결과가 아니다.

### 7. 남은 검증 범위

- 실제 Spring Word 파일의 브라우저 다운로드 (PR #39 통합 후 Chrome 검증 완료)
- 실제 세션 만료에 따른 검사 API의 인증 오류 (PR #39 통합 후 검증 완료)
- Firefox, Safari 및 모바일 브라우저
- SPA 뒤로/앞으로 가기 및 프로그램 방식의 이동 보호
- 미수정 보고서의 확정 요청 처리 중 이동 보호
- 동일 검사에 대한 여러 탭의 동시 수정
- 백엔드 직접 호출 시 채움 문자 검증
- 최종 패키지 구조에서 PR #36 브라우저 스크립트 재실행 (2026-12-18 격리 검증 완료)

공통 백엔드 및 팀원 담당 코드는 이번 작업에서 수정하지 않았다.

#### PR #37 통합 후 최종 재검증 (2026-12-17)

- 기준 develop: 52aab40
- OCR 횟수 제한 및 인증 정책 변경 반영
- 최신 frontend 파일 69개 복사
- 테스트 파일 5/5 통과
- 전체 단위 테스트 195/195 통과
- 실패 및 스킵 0개
- 실행 시간: 18.57초
- 기존 React act 경고 1건 유지
- 실제 유료 AI API 호출 없음
- 공통 백엔드 및 다른 팀원 담당 코드 수정 없음
- PR #37 통합 후 브라우저 E2E 및 실제 Spring 요청은 재실행하지 않음


## PR #40 리뷰 반영 및 PR #39 통합 검증

### 1. 기존 단위 테스트 호환성 수정

PR #39 인증 정책 통합 직후 기존 단위 테스트 195개 중 184개가 실패하였다.

- next/navigation 모의 모듈에 usePathname 추가
- API 모의 모듈에 ApiError 추가
- 가짜 API 서버의 기본 로그인 상태 및 관리자 로그인 조회 보완
- 인증 상태에 따른 관리자 링크 검증 조건 반영
- 보고서 오류 안내에 서버 오류 사유가 포함되도록 기대값 수정

기존 테스트 관련 파일 5개를 수정하였다.
테스트 삭제, 스킵 추가 및 검증 조건 완화는 수행하지 않았다.

2026-12-17 16:49 원본 프로젝트 재검증 결과:

| 항목 | 결과 |
|---|---:|
| 테스트 파일 | 5/5 |
| 기존 단위 테스트 | 195/195 |
| 실패 | 0 |
| 스킵 | 0 |
| 실행 시간 | 22.58초 |
| 최신 frontend 복사 파일 | 71개 |

- 기존 React act 경고 1건 유지
- 실제 유료 AI API 호출 없음
- 공통 운영 코드 및 다른 팀원 담당 코드 수정 없음

### 2. 오류 응답 및 저장 불확실성 검증 기준

- 저장 전 거절로 분류하는 상태: 400, 401, 403, 404, 405, 409, 415
- 그 외 오류: 서버 저장 여부가 불확실한 상태로 처리
- 이전 저장 불확실성은 정상 저장이 확인될 때까지 유지
- 저장 실패 시 확정 요청 차단
- 확정 실패 시 실제 서버 상태 재조회
- 공통 API의 오류 사유 표시

실제 Spring에서 저장 완료 후 406 응답이 반환되는 사례가 확인되었다.
403은 실제 서버에서 재현하지 못하였다.

### 3. 브라우저 E2E 스크립트별 검증 범위

| 스크립트 | 주요 검증 내용 |
|---|---|
| e2e.mjs | 자동 저장 미발생, 수동 저장, 저장 실패 및 재시도, 이동 경고, 저장 후 확정, 다시 고치기 |
| e2e2.mjs | Word 다운로드, 빈 보고서 확정 차단, 중복 확정, 요약 및 부호 단계 복귀, 여러 탭 수정, SPA 이동 |
| e2e3_issue32_v2.mjs | 수동 저장 및 확정 기본 회귀 |
| e2e4_issue32_v2.mjs | 저장 불확실성, 확정 결과 재조회 및 안정성 개선 |
| pr36/pr36_browser_check.mjs | Word 다운로드, 인증 오류 및 미저장 내용 보호 |
| pr36/stub_backend.mjs | PR #36 브라우저 검증용 로컬 모의 백엔드 |
| pr45/pr45_real_chrome.mjs | 실제 Spring 및 Chrome 인증 정책 검증 |

e2e.mjs는 가상 검사 ID를 실행 인자로 받는다.
e2e2.mjs의 #11 SPA 뒤로 가기 실패는 알려진 한계이며 삭제하지 않는다.

PR #39 이후 실제 검사 API를 사용하는 브라우저 테스트에는 로그인 세션이 필요하다.
가상 계정과 격리된 H2 데이터베이스를 사용하며 실제 내담자 데이터나 운영 DB를 사용하지 않는다.

### 4. PR #36 모의 백엔드 브라우저 테스트 실행

저장소 루트 기준으로 별도 터미널에서 모의 백엔드를 실행한다.

    node tests/report-frontend/browser-e2e/pr36/stub_backend.mjs 18181

프런트엔드는 NEXT_PUBLIC_API_BASE_URL을 http://localhost:18181로 설정하여 빌드한 뒤 포트 13000에서 실행한다.

PowerShell:

    cd frontend
    $env:NEXT_PUBLIC_API_BASE_URL="http://localhost:18181"
    npm run build
    npx next start -p 13000

Bash:

    cd frontend
    NEXT_PUBLIC_API_BASE_URL=http://localhost:18181 npm run build
    npx next start -p 13000

별도 터미널에서 저장소 루트 기준으로 브라우저 테스트를 실행한다.

    cd tests/report-frontend/browser-e2e
    npm ci
    node pr36/pr36_browser_check.mjs

PR #36 전용 스크립트는 프런트엔드 13000, 모의 백엔드 18181 포트를 사용한다.
일반 E2E의 E2E_FE_URL 및 E2E_API_URL 설정이 이 스크립트에는 적용되지 않는다.
2026-12-18 격리 환경에서 모의 백엔드 포트 18181에 맞춰 프런트엔드를 다시 빌드하고 PR #36 브라우저 테스트 13/13 통과를 확인하였다.

### 5. 알려진 한계 및 후속 개선

- 저장 요청 무응답 시 타임아웃이 없어 편집 및 관련 버튼이 잠길 수 있다.
- 미저장 내용은 브라우저 임시 저장소에 별도로 보관하지 않는다.
- 강제 종료, 탭 충돌 및 경고를 무시한 이동 시 미저장 내용이 유실될 수 있다.
- SPA 뒤로/앞으로 가기, 프로그램 방식의 이동 및 상단바 로그아웃은 완전히 보호되지 않는다.
- 백엔드와 프런트엔드의 채움 문자 검증 기준이 일치하지 않는다.
- 여러 탭의 동시 수정에 대한 충돌 방지 정책이 필요하다.
- Firefox, Safari 및 모바일 브라우저는 미검증 상태이다.

### 6. 최종 단위 테스트 및 변이 시험

2026-12-17 17:19:50 원본 프로젝트에서 전체 단위 테스트를 실행하였다.

| 테스트 | 통과 | 실패 |
|---|---:|---:|
| 기존 단위 테스트 | 195 | 0 |
| report_error_recovery/review-focus.test.js | 46 | 1 |
| report_error_handling/fix1-verify.test.js | 63 | 0 |
| report_status_policy/status-policy.test.js | 62 | 0 |
| 합계 | 366 | 1 |

- 테스트 파일 8개, 전체 테스트 367개
- 실행 시간 20.45초
- 스킵 0개
- 최신 frontend 파일 71개 복사
- 기존 React act 경고 1건 유지
- 격리 검증 결과와 원본 프로젝트 결과 일치
- 실제 유료 AI API 호출 없음

알려진 실패:

    tests/report_error_recovery/review-focus.test.js:353
    저장 PUT 무응답 -> 60초 안에 잠금이 풀리고 다시 시도할 수 있다

요청 타임아웃이 구현되지 않아 발생하는 기존 결함이다.
당시 테스트를 삭제하거나 스킵하지 않았으며 기본 npm test는 실패 종료 코드를 반환하였다. 2026-12-18부터 it.fails로 관리한다.

신규 테스트의 주요 검증 범위:

- 저장 전 거절 상태 7종과 저장 결과 불확실 상태 구분
- 406, 408, 429 응답의 저장 불확실성 유지
- 서버 저장 후 406 응답 발생 상황
- 기존 불확실 상태에서 후속 401, 409 응답 처리
- 저장 실패 시 확정 요청 차단
- 서버 오류 사유 표시 및 확정 결과 재조회

최신 정책의 격리 변이 시험에서는 13종 모두 검출하였다.
운영 코드가 아닌 app-copy에만 변이를 적용하고 원복 해시를 확인하였다.

패키지 폴더에서 변이 시험을 실행하는 방법(PowerShell):

    python tools/mutate_fix2.py "$((Get-Location).Path)"

위 명령은 tests/report-frontend 폴더에서 실행한다.
2026-12-17에는 최종 저장소 위치로 이동한 이후 변이 시험을 재실행하지 않았다. 2026-12-18 격리 환경에서 변경된 경로로 재검증하였다.

### 7. 실제 Spring 및 Chrome 인증 검증

최종 상태 분류 정책 변경 전 격리 환경에서 수행한 검증:

| 검증 | 결과 |
|---|---:|
| 실제 Spring 인증 및 오류 응답 | 30/30 |
| 실제 Chrome 및 Spring 인증 검증 | 33/33 |
| 기존 브라우저 E2E | 196/197 |

기존 브라우저 E2E의 실패 1개는 SPA 뒤로 가기 관련 알려진 결함이다.

검증 범위:

- 비로그인 검사 API 접근 차단
- 로그인 후 저장, 확정, 조회, 다시 고치기 및 Word 다운로드
- 로그아웃, 비밀번호 변경 및 실제 세션 만료 후 인증 오류
- 미저장 상태에서 로그인 이동 경고
- 다른 탭에서 재로그인한 뒤 저장 재시도
- 실제 서버 저장 후 406 응답 발생

인증 스크립트는 e2e_auth/ 아래에 보관한다.

| 파일 | 용도 |
|---|---|
| api_auth_check.mjs | 실제 Spring 인증 및 오류 응답 검증 |
| real_browser_auth.mjs | 실제 Chrome 인증 및 보고서 동작 검증 |
| legacy_login_preload.mjs | 기존 브라우저 E2E 로그인 세션 준비 |
| lib.mjs | 인증 요청, 가상 검사 생성 및 검증 보조 함수 |

환경변수 설정:

| 환경변수 | 설정 대상 |
|---|---|
| PLAYWRIGHT_DIR | 선택: Playwright 설치 경로. 기본값은 browser-e2e/node_modules/playwright |
| E2E_DATA_DIR | 필수: 실제 존재하는 격리 테스트 데이터 폴더 |
| E2E_API_URL | 테스트 백엔드 주소 |
| E2E_FE_URL | 테스트 프런트엔드 주소 |

2026-12-18부터 개인 절대경로 기본값을 제거하였다. E2E_DATA_DIR는 필수이며 PLAYWRIGHT_DIR는 선택 설정이다.
2026-12-18부터 real_browser_auth.mjs의 요청 감시는 E2E_API_URL의 origin과 /api/ 경로를 기준으로 한다.
세션 만료 검증에는 SERVER_SERVLET_SESSION_TIMEOUT=1m 설정이 필요하다.

실제 내담자 데이터나 운영 DB를 사용하지 않는다.
별도의 H2 DB, 격리 저장 폴더, 테스트 계정 및 dummy AI 서버를 사용한다.
2026-12-17에는 최종 저장소 위치에서의 실행 호환성이 미검증 상태였다. 2026-12-18 격리 환경에서 경로 및 포트 변경 후 재검증하였다.
2026-12-17에는 최종 HTTP 상태 분류 정책 변경 이후 실제 Spring 및 브라우저 E2E를 재실행하지 않았다. 2026-12-18 재검증 결과는 아래 PR #44 항목을 참고한다.

### 8. 추가된 테스트 패키지 구성

    tests/report-frontend/
      tests/report_error_recovery/review-focus.test.js
      tests/report_error_handling/fix1-verify.test.js
      tests/report_status_policy/status-policy.test.js
      e2e_auth/api_auth_check.mjs
      e2e_auth/real_browser_auth.mjs
      e2e_auth/legacy_login_preload.mjs
      e2e_auth/lib.mjs
      tools/mutate_fix2.py

기존 browser-e2e 스크립트 4개도 PR #39 인증 정책 및 Word 다운로드 방식에 맞춘 검증본으로 갱신하였다.
추가 및 갱신 파일 12개는 원본과 복사본의 SHA-256 일치를 확인하였다.
격리 서버 실행 스크립트와 이전 정책 전용 변이 시험 도구는 저장소에 추가하지 않았다.

## PR #44 리뷰 반영 및 최종 검증 (2026-12-18)

### 1. 최종 단위 테스트

| 테스트 | 정상 통과 | 예상 실패 |
|---|---:|---:|
| 기존 단위 테스트 | 195 | 0 |
| report_error_recovery | 46 | 1 |
| report_error_handling | 63 | 0 |
| report_status_policy | 62 | 0 |
| 합계 | 366 | 1 |

- 원본 프로젝트 실행 시각: 11:15:44
- 테스트 파일 8/8
- Vitest 표시: 367 passed (367)
- 실행 시간: 29.01초
- 일반 실패 및 스킵: 0개
- 최신 frontend 파일 71개 복사
- 기존 React act 경고 1건 유지

저장 PUT 무응답 테스트는 it.fails로 실행한다.
실제 검증 본문은 유지하며 60초 이내 편집 잠금 해제를 기대한다.
현재는 해당 단언이 실패하므로 예상 실패로 처리된다.
본문이 통과하면 Vitest가 실패로 보고하므로 결함 해결 후 일반 it으로 복원한다.
it.fails는 다른 원인의 실패도 예상 실패로 처리할 수 있다는 한계가 있다.

### 2. 테스트 폴더 정리

| 이전 폴더 | 현재 폴더 |
|---|---|
| pr40_review | report_error_recovery |
| pr40_fix1 | report_error_handling |
| pr40_fix2 | report_status_policy |

기존 테스트 파일명과 검증 본문은 유지하였다.
새 경로에서 각각 47, 63, 62개 테스트가 정상 탐색되었다.
이전 경로는 기본 회귀 대상에서 발견되지 않는다.

### 3. 인증 및 브라우저 검증

| 검증 | 결과 | INFO |
|---|---:|---:|
| 실제 Spring 인증 | 30/30 | 3 |
| 실제 Chrome 인증 | 33/33 | 2 |
| e2e4 | 73/73 | 0 |
| e2e3 | 59/60 | 9 |
| e2e2 | 25/27 | - |
| e2e | 37/37 | - |
| PR #36 모의 백엔드 | 13/13 | - |
| 인증 안전장치 | 28/28 | 2 |

INFO는 별도 관찰 항목이며 통과 건수에 포함하지 않는다.

실제 Spring 및 Chrome 인증 검증은 최종 HTTP 상태 분류 정책을 반영한 격리 환경에서 수행하였다.

기존 브라우저 실패 3건:

- e2e3 J: DummyReportAi의 이전 평면 요약표 키 사용으로 근거 점수가 비어 있는 기존 제품 결함.
- e2e2 #9: 이전 summary.values 구조를 기대하는 테스트 노후 문제.
- e2e2 #11: SPA 뒤로 가기 관련 기존 결함.

### 4. 인증 스크립트 실행 환경

- E2E_DATA_DIR는 필수이며 공백 또는 존재하지 않는 경로는 시작 전에 거절한다.
- 현재 저장소의 backend/data 및 하위 경로를 차단한다.
- PLAYWRIGHT_DIR를 생략하면 browser-e2e/node_modules/playwright를 상대경로로 찾는다.
- E2E_API_URL 및 E2E_FE_URL은 실제 격리 서버 주소와 일치해야 한다.
- 프런트엔드 빌드 시 NEXT_PUBLIC_API_BASE_URL도 실제 테스트 백엔드 주소와 일치해야 한다.
- 세션 만료 검증은 SERVER_SERVLET_SESSION_TIMEOUT=1m 설정을 사용한다.
- 실제 세션 쿠키 값은 로그에 출력하지 않는다.

PowerShell 설정 예시:

    $env:E2E_DATA_DIR="C:\isolated-test\data"
    $env:E2E_API_URL="http://localhost:18280"
    $env:E2E_FE_URL="http://localhost:13280"

위 데이터 경로는 예시이며 실제 격리 서버의 저장 경로로 변경해야 한다.

별도의 H2 DB, 가상 검사, 테스트 계정, dummy AI를 사용하는 격리 서버를 먼저 준비한다.

저장소 루트에서 인증 검증 실행:

    node tests/report-frontend/e2e_auth/api_auth_check.mjs
    node tests/report-frontend/e2e_auth/real_browser_auth.mjs

Playwright 의존성은 browser-e2e 폴더에서 npm ci로 설치한다.
기존 브라우저 E2E에는 legacy_login_preload.mjs를 이용한 로그인 세션 준비가 필요하다.

인증 스크립트는 현재 저장소의 backend/data만 보호한다.
상위 폴더, 다른 저장소의 데이터 폴더 및 서버의 실제 저장 설정까지 검증하지는 않는다.
운영 DB 또는 실제 내담자 데이터에 연결된 서버에서는 실행하지 않는다.

기존 PR #36 전용 브라우저 스크립트는 포트 13000/18181을 사용한다.
모든 브라우저 스크립트의 포트가 동적으로 변경되는 것은 아니다.

### 5. 변이 시험 및 남은 한계

- mutate_fix2.py: 변경된 report_status_policy 경로에서 13/13 검출.
- mutate.py: 10/14 검출. M10은 등가 변이이며 M2, M9, M14는 대상 문자열 노후화로 실행되지 않았다.
- 기존 브라우저 스크립트는 실패가 발생해도 종료 코드가 0일 수 있으므로 결과 본문을 확인한다.
- 413 및 429는 저장 전 거절이 보장되지 않아 기존 불확실성 처리 정책을 유지한다.
- 인증 및 브라우저 E2E는 별도 수동 검증이며 CI 자동 실행을 확인하지 않았다.
- 신규 임시 검증 도구는 저장소에 추가하지 않았다.
- 유료 AI API 호출 0회.
- 운영 frontend 및 다른 팀원 담당 운영 코드는 변경하지 않았다.

## PR #45 통합 이후 인증 정책 회귀 검증 (2026-12-18)

### 인증 정책 변경

이전 PR의 로그인 자동 이동 검증 결과는 당시 정책의 이력이다.
PR #45 통합 이후 분석 화면에서는 API 401 응답으로 로그인 화면에 자동 이동하지 않는다.

- 저장 실패 시 작성 내용 유지 및 서버 오류 사유 표시.
- 미저장 상태에서 저장 실패 시 확정 POST 차단.
- 확정 결과를 확인하지 못하면 기존 확정 불확실성 정책 유지.
- 다른 탭에서 재로그인한 후 저장 및 확정 상태 확인 가능.
- Word 다운로드 및 다시 고치기 실패 시 분석 화면 유지.
- 직접 새로고침하거나 화면을 떠날 때 기존 미저장 내용 보호 정책 유지.
- 내담자 리스트, 검사 기록 화면 및 AuthGate의 기존 인증 정책 유지.

### 최종 프런트엔드 단위 테스트

| 테스트 구분 | 실행 수 |
|---|---:|
| issue32 | 154 |
| pr31_regression | 17 |
| pr36_integration | 24 |
| report_error_recovery | 47 |
| report_error_handling | 63 |
| report_status_policy | 62 |
| pr45_auth_pages | 25 |
| 합계 | 392 |

- 테스트 파일 9/9.
- 정상 통과 391개, 예상 실패 1개, 일반 실패 및 스킵 0개.
- Vitest 표시: 392 passed (392).
- 실행 시간: 25.44초.
- 기존 React act() 경고 1건 발생.
- 저장 PUT 무응답 결함은 해결되지 않았으며 it.fails로 유지한다.

### 격리 환경 검증

| 항목 | 결과 |
|---|---|
| 신규 인증 정책 단위 테스트 | 25/25 |
| 단위 테스트 변이 검증 | 3/3 탐지 |
| 실행 전 안전장치 검증 | 16/16 |
| 결과 판정 함수 검증 | 17/17 |
| 실행 중 실패 및 브라우저 정리 | 2/2 |
| 실제 Chrome 최초 실행 | 26/27 |
| 실제 Chrome 최종 실행 | 27/27 |

실제 Chrome 검증은 격리 Spring/H2, AI dummy, 세션 유효 시간 1분 환경에서 수행하였다.
일부 저장 불확실성 검증은 모의 500 응답을 사용한다.

D3(재로그인 후 Word 다운로드)는 간헐적으로 실패하였다.
요청 가로채기 사용 및 미사용 조건에서 각각 3/3 성공하였으나 원인은 확인되지 않았다.
최종 실행은 통과했지만 간헐 실패가 해결된 것으로 판단하지 않는다.

분석 화면의 인증 오류 안내는 일시적인 토스트이며, 검사 기록 화면과 같은 지속적인 로그인 안내 띠는 없다.

### 신규 실제 Chrome 스크립트 실행

대상: browser-e2e/pr45/pr45_real_chrome.mjs

실행 전에 격리 백엔드와 프런트엔드를 별도로 실행한다.
실제 운영 데이터 및 유료 AI API는 사용하지 않는다.

필수 환경변수:

| 변수 | 설명 |
|---|---|
| E2E_DATA_DIR | 서버가 실제 사용하는 격리 데이터 폴더 |
| E2E_API_URL | 로컬 HTTP 백엔드 주소 |
| E2E_FE_URL | 로컬 HTTP 프런트엔드 주소 |
| E2E_OUT_DIR | 저장소 및 데이터 폴더 외부의 절대 결과 경로 |
| PLAYWRIGHT_DIR | 선택: Playwright 설치 경로 |

PowerShell 실행 예시:

    $env:E2E_DATA_DIR="C:\isolated-test\data"
    $env:E2E_API_URL="http://localhost:18480"
    $env:E2E_FE_URL="http://localhost:13480"
    $env:E2E_OUT_DIR="C:\isolated-test\results\pr45"
    node tests/report-frontend/browser-e2e/pr45/pr45_real_chrome.mjs

예시 경로와 포트는 실제 격리 환경에 맞게 설정한다.

- API 및 프런트엔드 주소는 로컬 HTTP만 허용한다.
- 브라우저의 외부 요청은 차단하고 실패 처리한다.
- 지정 데이터 폴더와 서버의 실제 파일 저장 위치가 일치하는지 검사한다.
- 결과 JSON 및 다운로드 파일은 지정 결과 폴더에 저장한다.
- 검증 ID 누락·중복, 실패, 예외 및 결과 파일을 검사한다.
- 종료 코드 0: 전체 통과, 1: 실패 또는 실행 중 예외, 2: 실행 전 거부.
- 예외 발생 시에도 브라우저를 정리한다.
- 안전장치는 운영 환경 사용을 완전히 보장하는 보안 경계가 아니므로 반드시 격리 서버에서 실행한다.

PR #45 통합 이후 백엔드 및 AI 서버 전체 테스트는 재실행하지 않았다.
유료 AI API 호출은 0회이다.
