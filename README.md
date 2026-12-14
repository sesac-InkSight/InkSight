# 로르샤흐 검사 결과지 작성 서비스 — 개발

검사 기록 → 내담자 리스트 → AI 부호 제안·검토 → 구조적 요약 → 보고서 초안·Word 내려받기까지의 핵심 흐름을 구현했다.
관리자 로그인, 공지, 문의, 한글(.hwp) 출력, 실제 AI 연결은 다음 단계에서 한다.

| 폴더 | 내용 |
|---|---|
| `backend/` | Spring Boot 4.2, Java 21, Gradle. 포트 8080 |
| `frontend/` | Next.js 15.5, JavaScript, CSS Modules. 포트 3000 |
| `private-data/` | 워크북에서 옮긴 표(저작권 자료). 저장소가 비공개라 함께 올린다. **저장소를 공개로 바꾸면 빼야 한다** |

## 실행 방법

### 한 번에 실행: `run.bat`
저장소 맨 위의 `run.bat`을 더블클릭한다.
- 백엔드 창과 프런트엔드 창이 따로 열리고, 둘 다 준비되면 브라우저에서 http://localhost:3000 이 열린다.
- 처음 실행할 때는 `.env.local`을 만들고 프런트엔드 패키지를 설치하므로 몇 분 걸릴 수 있다.
- 다른 PC에서 처음 받을 때는 아래 "0. 준비물"(Java, Node.js)을 먼저 갖춘다.

아래는 직접 하나씩 실행하는 방법이다.

### 0. 준비물
- JDK 21(권장), Node.js 20 이상
  - Gradle은 Java 17 이상이면 돌아가고, JDK 21이 없으면 처음 실행할 때 자동으로 내려받는다.
- `private-data/`의 기준 자료(저장소에 함께 있다). 없으면 영역 판정, 형태질 확인, 특수지표 계산이 빠진다.
  - `area-map.json`: 카드별 영역 다각형(대략)
  - `fq-table.json`: 표 A 형태질 목록
  - `card-tables.json`: 카드별 Z값, 평범반응, 영역 번호
  - `score-tables.json`: Zest, D 점수 환산표, 특수지표 조건(+ 공식 명세 `score-spec.md`)
  - (시험용) `samples/workbook-sample.json`: 워크북 예시 프로토콜과 기대값
- 파일이 없어도 서버는 뜬다. 다만 해당 기능(영역 판정, 형태질·P·Z 재확인, Zest·D 점수·특수지표)이 빠진다.
  상태는 `GET http://localhost:8080/api/reference/status`로 확인한다.

### 1. 백엔드
```powershell
cd 4_개발/backend
./gradlew bootRun
```
- DB는 **내 PC에 설치한 MySQL 8**(`local` 프로필, `localhost:3306`, DB 이름 `inksight`)이다. Docker는 쓰지 않는다.
- MySQL 준비(처음 한 번):
  ```sql
  CREATE DATABASE inksight CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
  CREATE USER 'inksight'@'localhost' IDENTIFIED BY '<DB_PASSWORD>';
  GRANT ALL PRIVILEGES ON inksight.* TO 'inksight'@'localhost';
  ```
  저장소 맨 위에서 `.env.example`을 `.env`로 복사하고 같은 `DB_PASSWORD`를 채운다. 포트나 사용자 이름이 다르면 `DB_PORT`, `DB_USERNAME`도 고친다. `.env`는 git에 올리지 않는다.
  - Mac: `brew install mysql` → `brew services start mysql`. Windows: MySQL Installer로 설치하고 서비스를 켠다.
  - 표는 앱을 켜면 Flyway가 만든다(아래). 데이터를 지우고 처음부터: `DROP DATABASE inksight;` 후 위 `CREATE DATABASE`부터 다시.
  - 예전 H2 파일 DB(`backend/data/db`)의 데이터는 옮기지 않는다. 처음 켜면 시연용 더미 데이터가 들어간다.
- 저장소 맨 위의 `./dev.sh`(Mac, zsh)나 `run.bat`(Windows)이 백엔드·프런트엔드·AI 서버를 함께 켠다. MySQL은 미리 켜져 있어야 한다.
- 내담자 기록 JSON은 `backend/data/local/exams/`에 저장된다. git에 올리지 않는다.

#### DB 스키마 (Flyway)
- 표는 Hibernate가 아니라 **Flyway SQL**이 만든다: `backend/src/main/resources/db/migration/V1__init.sql`. 앱을 켤 때 아직 적용하지 않은 파일을 차례로 적용하고, Hibernate는 엔티티와 표가 맞는지만 확인한다(`ddl-auto: validate`).
- 표를 바꿀 때: 엔티티를 고치고 **새 파일** `V2__무엇을_바꾸는지.sql`을 추가한다. 이미 적용된 V 파일은 절대 고치지 않는다(체크섬이 달라져 앱이 켜지지 않는다).
- 자동 시험(`./gradlew test`)은 메모리 H2에 같은 SQL을 적용해 돌린다(`test` 프로필).

#### AWS 준비 (`mysql` 프로필)
- RDS for MySQL 8.4, 파라미터 그룹에서 `character_set_server=utf8mb4`, `collation_server=utf8mb4_0900_ai_ci`, `time_zone=Asia/Seoul`.
- 빈 DB `inksight`를 만들고 앱을 켜면 Flyway가 V1부터 표를 만든다. 접속 정보는 환경 변수로만 넣는다:
  `SPRING_PROFILES_ACTIVE=mysql`, `DB_URL=jdbc:mysql://<RDS 엔드포인트>:3306/inksight?serverTimezone=Asia/Seoul&characterEncoding=UTF-8&sslMode=REQUIRED`, `DB_USERNAME`, `DB_PASSWORD`, `INKSIGHT_CRYPTO_KEY`
- `mysql` 프로필은 `flyway clean`을 막아 둔다(운영 표 전체 삭제 방지).
- 인증서 오류(PKIX)로 Gradle 내려받기가 실패하면 `JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT`를 설정한다.

### 2. 프런트엔드
```powershell
cd 4_개발/frontend
copy .env.example .env.local
npm install
npm run dev
```
브라우저에서 http://localhost:3000 을 연다.

### 3. 테스트
```powershell
cd 4_개발/backend
./gradlew test
```
- 구조적 요약 계산을 손으로 채점한 표본 2개(프로젝트 표본, 워크북 예시)와 비교한다. `score-tables.json`이 없으면 이 시험은 건너뛴다.

## DB 스키마 관리(Flyway)

테이블 구조는 Flyway가 `backend/src/main/resources/db/migration/`의 SQL 파일로 만든다. 서버가 시작될 때 아직 적용하지 않은 파일을 번호 순서대로 실행한다.

- 처음 만든 구조는 `V1__init_schema.sql`이다. H2와 MySQL에서 같은 문장으로 돌아간다.
- **구조를 바꿀 때는 이미 있는 파일을 고치지 말고** `V2__설명.sql`처럼 새 파일을 추가한다(적용된 파일을 고치면 서버가 시작되지 않는다). 엔티티(`@Entity`)도 같이 고친다.
- `ddl-auto`는 `validate`다. 엔티티와 DB 구조가 다르면 어느 컬럼인지 알려 주며 서버가 멈춘다.
- Flyway 도입 전에 만든 개발 DB는 V1을 건너뛰고 그 상태를 V1로 보고 시작한다(`baseline-on-migrate`).
- MySQL로 옮길 때는 빈 데이터베이스를 만들고 `SPRING_PROFILES_ACTIVE=mysql`로 시작하면 V1부터 자동으로 만들어진다. H2의 기존 데이터는 따로 옮겨야 한다.

## 검사지 사진 읽기(OCR, 1~2단계)

검사지 사진을 올리면 AI가 반응·질문 단계 글과 카드 번호를 읽어 **초안 JSON**을 돌려준다. 초안은 검사 기록이 아니며 자동 저장하지 않는다. 검사자가 사진과 비교해 고치고 "기록에 추가"를 눌러야만 카드별로 해당 카드의 끝에 반응이 덧붙는다. 사진 한 장에 카드가 여러 개 있어도 된다(`POST /api/ocr/confirm`, 사진 여러 장과 여러 카드를 한 번에 저장하며 하나라도 잘못이면 전부 취소, 같은 사진은 한 번만, 영역 표시는 비워 둠).

- 화면: `/exams/{id}/ocr` (기록 화면의 "검사지 사진으로 입력"). API: `POST /api/ocr`(사진 한 장을 multipart `file`, 검사 번호를 `examId`로, 작업 번호를 바로 돌려줌. 화면은 사진마다 한 번씩 호출해 최대 10장까지 올린다), `GET /api/ocr/{jobId}`(상태·결과 확인), `GET /api/ocr/{jobId}/image`
- 사진은 `data/ocr/`에 파일로 저장(긴 변 2576px 이하 JPEG로 줄임), DB `ocr_job`에는 경로와 AI 원본 결과(암호화)를 둔다.
- 사진을 읽는 AI는 Spring이 아니라 **Python AI 서버**(`ai-server/`의 `POST /ocr/read`)가 부른다. Spring은 사진(JPEG)을 보내고 초안 글을 받는다(`ocr/ServerOcrAi`). 모델·API 키는 AI 서버만 안다(`AI_OCR_MODEL_ANTHROPIC` 등, 기본 `claude-haiku-5-5`).
- 기본은 `inksight.ai.ocr-provider=dummy`(고정된 예시 초안). 실제로 읽으려면 AI 서버를 켜고(`ai-server/README.md`) 백엔드를 `INKSIGHT_AI_OCR_PROVIDER=server`, `AI_SERVER_URL=http://localhost:8000`으로 켠다.
- `INKSIGHT_AI_OCR_PROVIDER=server`가 아니면(`GET /api/ocr/status`가 알려 준다) "검사지 사진으로 입력"을 눌러도 안내 창만 뜨고 화면으로 넘어가지 않는다. 사진 화면 주소로 직접 들어가도 같다.
- 주의: 사진이 AI 서버를 거쳐 외부 AI 서비스로 전송된다. 개발·시연에서는 가짜 데이터만 쓴다. 사진 파일 자체는 아직 암호화하지 않는다.

## 흐름과 역할 나누기

| 단계 | 누가 정하나 | 화면 |
|---|---|---|
| 반응영역(W/D/Dd) | 프로그램: 그린 타원과 영역 다각형이 겹치는 정도(IoU) | 검사 기록 |
| DQ, 결정인, 내용, 특수점수 | AI 제안(지금은 더미) → 임상심리사가 반응마다 확정 | 부호 검토 |
| 형태질, P, Z | 프로그램이 표로 다시 확인. AI와 다르면 "규칙 불일치" | 부호 검토 |
| 구조적 요약 | 프로그램만 계산(AI 사용 안 함). 임상심리사가 값을 고칠 수 있음 | 구조적 요약 |
| 보고서 | AI 초안(가설 형태, 진단명 없음) → 임상심리사가 고쳐서 확정 | 보고서 작성 |

- 한꺼번에 수락하는 버튼은 두지 않는다. 반응마다 [수락] 또는 [고쳐서 확정]을 누른다.
- AI에는 내담자 이름을 보내지 않는다.
- AI 정확도 기록: `backend/data/accuracy-log.jsonl`에 AI 초안과 확정 부호만 남긴다(반응 원문은 남기지 않음).

## 실제 AI 연결(다음 단계)
- `coding/CodingAi`, `report/ReportAi` 인터페이스를 구현하는 클래스를 추가하고 `application.yml`의 `inksight.ai.provider`를 바꾼다.
- API 키는 환경 변수 `AI_API_KEY_OPENAI`·`AI_API_KEY_ANTHROPIC`(회사별)로만 넣는다. 파일이나 채팅에 적지 않는다.

## 주요 API

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/exams?q=&state=&page=&size=` | 내담자 리스트 |
| POST | `/api/exams` | 새 검사 |
| DELETE | `/api/exams/{id}` | 검사 지우기 |
| GET | `/api/record?examId=` | 검사 기록 화면용 검사 읽기 |
| GET | `/api/analysis?examId=` | 결과지 분석 화면용 검사 읽기 |
| POST | `/api/record` | 반응 전체 자동 저장(5초마다) |
| POST | `/api/record/submit` | 반응 전체 최종 저장(+ 기록 중이면 검사 완료) |
| PATCH | `/api/record/words` | 대체 단어로 반응·질문 답변 바꾸기 |
| POST | `/api/exams/{id}/analysis?force=` | AI 부호 제안 받기 |
| PUT / POST | `/api/exams/{id}/responses/{rid}/code`, `/accept`, `/unconfirm` | 부호 고치기·확정·확정 취소 |
| POST | `/api/exams/{id}/coding/confirm`, `/coding/reopen` | 부호 확정(요약 계산) / 다시 고치기 |
| PUT / POST | `/api/exams/{id}/summary`, `/summary/confirm`, `/summary/reopen` | 요약 값 고치기 / 점수 확정(보고서 초안) / 다시 고치기 |
| PUT / POST | `/api/exams/{id}/report`, `/report/confirm`, `/report/reopen` | 보고서 저장 / 확정 / 다시 고치기 |
| GET | `/api/exams/{id}/report.docx` | Word 내려받기(어느 단계든. 아직 없는 부분은 "아직 작성되지 않음". [검사 완료]를 누르면 자동으로 저장) |

### 공지·문의·관리자

| 메서드 | 경로 | 누가 | 설명 |
|---|---|---|---|
| GET | `/api/notices?page=&size=` | 누구나 | 공지 목록(중요도 1 긴급 → 4 참고, 같은 중요도는 최근 것부터) |
| GET | `/api/notices/latest`, `/api/notices/{id}` | 누구나 | 가장 최근에 쓴 공지 1개(없으면 204, 처음 화면 공지 띠) / 공지 하나 |
| GET | `/api/account/me` | 누구나 | 임상심리사 로그인 상태(이메일, 소속 병원, 임시 비밀번호 여부) |
| POST | `/api/account/signup`, `/login`, `/logout` | - | 임상심리사 회원가입(이메일이 아이디, 비밀번호 영문+숫자 8자 이상, 소속 병원 선택) / 로그인 / 로그아웃 |
| POST | `/api/account/password/reset` | - | 비밀번호 찾기: 가입한 이메일이면 임시 비밀번호를 메일로 보낸다(가입 여부와 상관없이 같은 답, 같은 이메일은 1분에 한 번) |
| POST | `/api/account/password` | 임상심리사 | 비밀번호 변경. 임시 비밀번호로 로그인하면 화면이 이리로 보낸다 |
| GET | `/api/inquiries/options` | 누구나 | 문의 종류·관련 기능 목록 |
| GET | `/api/hospitals?q=&limit=` | 누구나 | 소속 병원 찾기(지금은 임시 병원 100곳, `hospital/HospitalDirectory`를 외부 API로 바꿀 자리) |
| POST | `/api/inquiries` | 누구나 | 문의 쓰기. 병원을 비우면 "익명" |
| GET | `/api/auth/csrf`, `/me`, `/signup-open` | 누구나 | CSRF 토큰 / 로그인 상태 / 첫 관리자 만들기가 열려 있는지 |
| POST | `/api/auth/signup`, `/login`, `/logout` | - | 첫 관리자 만들기(관리자가 없을 때만) / 로그인 / 로그아웃 |
| GET / PATCH | `/api/admin/inquiries`, `/counts`, `/{id}` | 관리자 | 문의 목록 / 상태별 개수 / 상태 바꾸기(대기·처리 중·해결) |
| POST / PUT / DELETE | `/api/admin/notices[/{id}]` | 관리자 | 공지 쓰기·고치기·지우기 |
| GET / POST | `/api/admin/users` | 관리자 | 관리자 목록 / 관리자 추가 |

- 관리자 화면은 `http://localhost:3000/admin`. 관리자가 한 명도 없으면 로그인 화면에 [첫 관리자 만들기]가 보인다. 그 뒤로는 로그인한 관리자만 다른 관리자를 추가한다.
- 로그인은 서버 세션(쿠키) 방식. 비밀번호는 bcrypt로 저장하고, 5번 틀리면 5분 동안 막는다.
- `/api/auth/**`, `/api/account/**`, `/api/admin/**`의 POST·PUT·PATCH·DELETE는 `X-CSRF-TOKEN` 헤더가 필요하다(프런트 `lib/api.js`가 알아서 붙인다).
- 임상심리사 계정은 관리자와 같은 `users` 표에 role `USER`로 들어간다(테이블 정의서의 USER/ADMIN). 지금은 로그인하지 않아도 검사 기능을 쓸 수 있다. "본인 검사만 보기"는 다음 작업이다.
- 비밀번호 찾기 메일은 SMTP로 보낸다. 메일 서버는 환경 변수로만 넣는다: `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`(Gmail이면 앱 비밀번호), `SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH=true`, `SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE=true`, 보내는 사람을 따로 쓰려면 `MAIL_FROM`.
- 메일 서버 설정이 없으면: 개발용(local)은 임시 비밀번호를 서버 로그에만 남기고, 서버(mysql)에서는 "지금은 메일을 보낼 수 없습니다"로 알린다. 메일이 안 가면 기존 비밀번호는 그대로다.
