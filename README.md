# 로르샤흐 검사 결과지 작성 서비스 — 개발

검사 기록 → 내담자 리스트 → AI 부호 제안·검토 → 구조적 요약 → 보고서 초안·Word 내려받기까지의 핵심 흐름을 구현했다.
관리자 로그인, 공지, 문의, 한글(.hwp) 출력, 실제 AI 연결은 다음 단계에서 한다.

| 폴더            | 내용                                                                                                 |
| --------------- | ---------------------------------------------------------------------------------------------------- |
| `backend/`      | Spring Boot 4.2, Java 21, Gradle. 포트 8080                                                          |
| `frontend/`     | Next.js 15.5, JavaScript, CSS Modules. 포트 3000                                                     |
| `private-data/` | 워크북에서 옮긴 표(저작권 자료). 저장소가 비공개라 함께 올린다. **저장소를 공개로 바꾸면 빼야 한다** |

## 팀원 설치 안내 (처음 받았을 때)

### 1. 준비물

JDK 21, Node.js 20 이상, Python 3.12(AI 서버, `./dev.sh`가 가상환경을 만든다). 자세한 것은 아래 "0. 준비물".

### 2. 받아서 켜기

```bash
git clone <저장소 주소> && cd InkSight
./dev.sh          # Mac. 백엔드(8080) + 프런트엔드(3000) + AI 서버(8000)를 함께 켠다. Ctrl+C로 모두 끈다
```

- Windows는 `run.bat`이 백엔드와 프런트엔드만 켠다. AI 서버는 `ai-server`에서 따로 켜야 한다(`ai-server/README.md`). 켜지 않으면 사진 읽기는 쓸 수 없다고 안내된다.
- 처음 켤 때 패키지를 설치하고 `frontend/.env.local`을 만든다. 브라우저는 <http://localhost:3000> 이다.
- 이전에 켠 서버가 남아 "포트를 이미 쓰고 있습니다"가 나오면 `./dev.sh stop`.
- **아무 설정 없이도 돈다.** 기본은 H2 파일 DB이고, 시연용 더미 검사·공지·문의가 자동으로 들어간다.

### 3. 설정 파일 (모두 git에 올라가지 않는다. `.env.example`을 복사해 쓴다)

| 파일                  | 언제 필요한가                                                | 주요 값                                                                      |
| --------------------- | ------------------------------------------------------------ | ---------------------------------------------------------------------------- |
| `frontend/.env.local` | 항상(없으면 `dev.sh`/`run.bat`이 만든다)                     | `NEXT_PUBLIC_API_BASE_URL`(백엔드 주소, 기본 `http://localhost:8080`)        |
| `ai-server/.env`      | AI 서버를 실제 모델로 쓸 때. 없으면 `fake`(가짜 응답)        | `AI_PROVIDER`, `AI_API_KEY_ANTHROPIC`/`AI_API_KEY_OPENAI`, `AI_OCR_PROVIDER` |
| `.env`(저장소 맨 위)  | MySQL을 쓰거나 암호화 키·메일을 바꿀 때. `./dev.sh`만 읽는다 | `DB_USERNAME`, `DB_PASSWORD`, `INKSIGHT_CRYPTO_KEY` 등                       |

- **API 키는 `ai-server/.env`에만** 넣는다. 백엔드(Spring)는 키를 모르고 AI 서버를 부를 뿐이다. 키를 채팅·문서·커밋에 적지 않는다.
- **AI 서버 인증**: 백엔드는 `X-Internal-Token` 헤더로 공유 비밀(`AI_SERVER_TOKEN`)을 보내고, AI 서버는 값이 다르면 401로 거절한다. 같은 값을 루트 `.env`에 넣으면 `./dev.sh`가 두 서버에 함께 넘긴다(만들기: `openssl rand -hex 32`). 비우면 인증 없이 돌며 개발용이다. `./dev.sh`는 AI 서버를 `127.0.0.1`에만 연다. 다른 컴퓨터에서 닿는 곳(`--host 0.0.0.0`, 서버 배포)에서는 반드시 토큰을 채운다.
- 사진 읽기(OCR)를 실제 AI로 쓰려면 `ai-server/.env`에 `AI_OCR_PROVIDER=anthropic`과 `AI_API_KEY_ANTHROPIC`을 넣고 `./dev.sh`로 켠다(`dev.sh`가 백엔드의 `INKSIGHT_AI_OCR_PROVIDER=server`를 알아서 정한다). 키가 없으면 "검사지 사진으로 입력"을 눌러도 안내 창만 뜬다.
- 백엔드를 IntelliJ 등에서 따로 켜면 `.env`를 읽지 않는다. 필요한 값은 실행 구성의 환경 변수에 넣고, **이름 앞뒤에 공백이 들어가지 않게** 한다(공백이 있으면 다른 이름이 되어 값이 무시된다).
- DB 프로필: 기본은 H2(`h2`), 내 PC의 MySQL은 `SPRING_PROFILES_ACTIVE=local`, 서버는 `mysql`.

### 4. 데이터와 암호화

- 내담자 기록(`backend/data/`)은 git에 올라가지 않는다. 받으면 빈 상태에서 시작하고, 더미 데이터는 서버가 만든다.
- 검사 반응과 부호화 근거(DB `exam_coding`), `data/exams/*.json`(요약표·보고서), OCR 사진은 AES-256으로 암호화해 저장한다. 개발용 프로필은 코드에 든 공개 키로 돌므로 **개발 데이터만** 안전하다. 실제 내담자 데이터는 직접 만든 키(`openssl rand -base64 32`)를 `INKSIGHT_CRYPTO_KEY`로 넣어야 하고, 키를 잃으면 데이터를 읽을 수 없다.
- 다른 사람이 만든 암호화 데이터를 읽으려면 (1) 암호화된 파일·DB를 안전한 경로로 받고 (2) **같은 `INKSIGHT_CRYPTO_KEY`**를 별도 경로(비밀번호 관리자 등)로 받아야 한다. 키는 git에 올리지 않는다.
- 예전에 `backend/data`가 git에 올라가 있었다. 이를 끊은 커밋을 받으면 로컬의 `backend/data` 파일이 지워질 수 있으니, **받기 전에 폴더를 복사해 둔다.**

## 실행 방법

### 한 번에 실행: `run.bat`(Windows), `./dev.sh`(Mac)

저장소 맨 위의 `run.bat`을 더블클릭하거나 터미널에서 `./dev.sh`를 실행한다.

- 백엔드 창과 프런트엔드 창이 따로 열리고, 둘 다 준비되면 브라우저에서 <http://localhost:3000> 이 열린다.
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

- 기본 DB는 H2 파일 DB(`backend/data/db`)다. 설치할 것이 없다. 반응과 부호는 DB(`exam_coding`)에, 보고서가 든 검사 JSON은 `backend/data/exams/`에 저장된다. **검사를 열려면 둘 다 있어야 한다.**
- MySQL을 쓸 때: 환경 변수 `DB_USERNAME`, `DB_PASSWORD`를 설정하고 `./gradlew bootRun --args='--spring.profiles.active=mysql'`
  - MySQL에 빈 데이터베이스 `inksight`를 미리 만들어 둔다(utf8mb4, 시간대 Asia/Seoul 권장). 표는 Flyway가 만든다.
  - 서버(AWS 등)에서는 `SPRING_DATASOURCE_URL` 환경 변수로 접속 주소를 바꾼다.
- 인증서 오류(PKIX)로 Gradle 내려받기가 실패하면 `JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT`를 설정한다.

#### DB 스키마 관리(Flyway)

테이블 구조는 Flyway가 `backend/src/main/resources/db/migration/`의 SQL 파일로 만든다. 서버가 시작될 때 아직 적용하지 않은 파일을 번호 순서대로 실행한다.

- 처음 만든 구조는 `V1__init_schema.sql` 하나다. H2와 MySQL에서 같은 문장으로 돌아간다. 표·칸 이름은 소문자로 쓴다(RDS는 대소문자를 구분한다).
- **구조를 바꿀 때는 이미 있는 파일을 고치지 말고** 다음 번호로 새 파일을 추가한다(적용된 파일을 고치면 서버가 시작되지 않는다). 엔티티(`@Entity`)도 같이 고친다. 팀 레포와 번호가 겹치지 않게 미리 맞춘다.
- `ddl-auto`는 `validate`다. 엔티티와 DB 구조가 다르면 어느 컬럼인지 알려 주며 서버가 멈춘다. TEXT 칸에는 `@Lob`을 붙이지 않는다(H2에서 타입이 달라 멈춘다).
- 12-22에 V1~V7을 새 V1 하나로 합쳤다. 그 전에 만든 DB로는 서버가 시작되지 않으니 지우고 새로 만든다. H2는 `backend/data/db/` 폴더, MySQL은 `inksight` 데이터베이스를 지운다. 검사 JSON(`backend/data/exams/`, `backend/data/local/`)도 같이 지운다(파일 이름에 검사 번호가 들어가 새 검사와 섞일 수 있다).
- 12-23에 부호화 결과를 검사 JSON에서 DB(`exam_coding`, V9)로 옮겼다. 그 전에 분석한 검사는 부호가 옮겨지지 않아 비어 보인다. 위와 같이 DB와 검사 JSON을 지우고 새로 시작한다.
- 자동 시험(`./gradlew test`)은 메모리 H2에 같은 SQL을 적용해 돌린다(`test` 프로필). 개발용 H2 파일 DB는 건드리지 않는다.

### 2. 프런트엔드

```powershell
cd 4_개발/frontend
copy .env.example .env.local
npm install
npm run dev
```

브라우저에서 <http://localhost:3000> 을 연다.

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
- 12-22에 V1~V7을 새 V1 하나로 합쳤다. 그 전에 만든 DB로는 서버가 시작되지 않으니 지우고 새로 만든다. H2는 `backend/data/db/` 폴더, MySQL은 `inksight` 데이터베이스를 지운다. 검사 JSON(`backend/data/exams/`, `backend/data/local/`)도 같이 지운다(파일 이름에 검사 번호가 들어가 새 검사와 섞일 수 있다).
- 12-23에 부호화 결과를 검사 JSON에서 DB(`exam_coding`, V9)로 옮겼다. 그 전에 분석한 검사는 부호가 옮겨지지 않아 비어 보인다. 위와 같이 DB와 검사 JSON을 지우고 새로 시작한다.
- MySQL로 옮길 때는 빈 데이터베이스를 만들고 `SPRING_PROFILES_ACTIVE=mysql`로 시작하면 V1부터 자동으로 만들어진다. H2의 기존 데이터는 따로 옮겨야 한다.

## 검사지 사진 읽기(OCR, 1~2단계)

검사지 사진을 올리면 AI가 반응·질문 단계 글과 카드 번호를 읽어 **초안 JSON**을 돌려준다. 초안은 검사 기록이 아니며 자동 저장하지 않는다. 검사자가 사진과 비교해 고치고 "기록에 추가"를 눌러야만 카드별로 해당 카드의 끝에 반응이 덧붙는다. 사진 한 장에 카드가 여러 개 있어도 된다(`POST /api/ocr/confirm`, 사진 여러 장과 여러 카드를 한 번에 저장하며 하나라도 잘못이면 전부 취소, 같은 사진은 한 번만, 영역 표시는 비워 둠).

- 화면: `/exams/{id}/ocr` (기록 화면의 "검사지 사진으로 입력"). API: `POST /api/ocr`(사진 한 장을 multipart `file`, 검사 번호를 `examId`로, 작업 번호를 바로 돌려줌. 화면은 사진마다 한 번씩 호출해 최대 10장까지 올린다), `GET /api/ocr/{jobId}`(상태·결과 확인), `GET /api/ocr/{jobId}/image`
- 검사 하나당 읽는 중이거나 읽기가 끝났지만 기록에 추가하지 않은 사진은 최근 2시간 안에 최대 10장이다. 넘으면 `POST /api/ocr`가 409를 돌려준다(화면의 10장 제한과 같다). 실패한 작업과 기록에 추가한 작업은 세지 않는다. 화면에서 사진을 지우면 `DELETE /api/ocr/{jobId}`로 서버의 작업과 사진도 지우고, 화면에 들어올 때 `DELETE /api/ocr?examId=`로 그 검사에서 기록에 추가하지 않은 작업을 모두 지운다(새로고침하면 목록을 되살리지 못하기 때문).
- 사진은 `data/ocr/`에 파일로 저장(긴 변 2576px 이하 JPEG로 줄임), DB `ocr_job`에는 경로와 AI 원본 결과(암호화)를 둔다.
- 기본은 `inksight.ai.ocr-provider=dummy`(고정된 예시 초안). 실제로 읽으려면 AI 서버(`ai-server/`)를 켜고 `INKSIGHT_AI_OCR_PROVIDER=server`로 켠다. AI API 키와 모델(`AI_OCR_PROVIDER`, `AI_OCR_MODEL_*`)은 `ai-server/.env`에만 둔다. Spring은 키를 모른다.
- `INKSIGHT_AI_OCR_PROVIDER=server`가 아니면(`GET /api/ocr/status`가 알려 준다) "검사지 사진으로 입력"을 눌러도 안내 창만 뜨고 화면으로 넘어가지 않는다. 사진 화면 주소로 직접 들어가도 같다.
- 주의: 사진이 외부 AI 서비스로 전송된다. 개발·시연에서는 가짜 데이터만 쓴다. 사진 파일 자체는 아직 암호화하지 않는다.

## 흐름과 역할 나누기

| 단계                       | 누가 정하나                                                    | 화면        |
| -------------------------- | -------------------------------------------------------------- | ----------- |
| 반응영역(W/D/Dd)           | 프로그램: 그린 타원과 영역 다각형이 겹치는 정도(IoU)           | 검사 기록   |
| DQ, 결정인, 내용, 특수점수 | AI 제안(지금은 더미) → 임상심리사가 반응마다 확정              | 부호 검토   |
| 형태질, P, Z               | 프로그램이 표로 다시 확인. AI와 다르면 "규칙 불일치"           | 부호 검토   |
| 구조적 요약                | 프로그램만 계산(AI 사용 안 함). 임상심리사가 값을 고칠 수 있음 | 구조적 요약 |
| 보고서                     | AI 초안(가설 형태, 진단명 없음) → 임상심리사가 고쳐서 확정     | 보고서 작성 |

- 한꺼번에 수락하는 버튼은 두지 않는다. 반응마다 [수락] 또는 [고쳐서 확정]을 누른다.
- AI에는 내담자 이름을 보내지 않는다.
- AI 정확도 기록: `backend/data/accuracy-log.jsonl`에 AI 초안과 확정 부호만 남긴다(반응 원문은 남기지 않음).
- 사진 읽기(OCR) 횟수 제한: 사진 읽기는 로그인한 계정만 쓸 수 있고(상태 확인 `/api/ocr/status`만 열려 있다), 관리자 계정은 횟수 제한이 없다. 개발·시험 중 AI 토큰을 아끼려고 임상심리사 계정은 계정당 사진 10장까지만 읽는다. 한 장 올릴 때마다 1회이고 지워도 돌아오지 않는다. 사진 읽기 화면에 들어올 때 창으로 알리고, 횟수를 다 쓰면 429(`OCR_LIMIT_REACHED`)로 거절한다. `INKSIGHT_OCR_LIMIT_PER_ACCOUNT`로 바꾸고 0이면 제한이 없다. 횟수는 서버 메모리에 있어 다시 켜면 0으로 돌아간다.
- 감사 기록: 누가 어떤 내담자 검사를 열람·수정·삭제·내려받았는지 `backend/data/audit/audit-날짜.jsonl`에 한 줄씩 남긴다(시각, 로그인 계정 또는 `anonymous`, IP, 동작, 주소, 검사 번호, 결과 코드). 이름·반응 같은 내용은 적지 않는다. 화면이 계속 부르는 상태 확인은 남기지 않고, 자동 저장은 같은 검사에 5분에 한 번만 남긴다. 보존 기간은 기본 730일(2년)이고(`INKSIGHT_AUDIT_RETENTION_DAYS`로 변경, 0이면 지우지 않음), 지난 날짜의 파일은 하루에 한 번 자동으로 지운다. 접속기록 보관 기준(1~2년 이상)은 기관 상황에 맞게 확인한다.

## 실제 AI 연결(다음 단계)

- 부호 제안과 사진 읽기는 Python AI 서버(`ai-server/`)가 맡는다. 백엔드는 `inksight.ai.provider`·`ocr-provider`가 `server`일 때 그 서버를 부르고, `dummy`이면 가짜 응답을 쓴다.
- API 키는 `ai-server/.env`의 `AI_API_KEY_OPENAI`·`AI_API_KEY_ANTHROPIC`(회사별)로만 넣는다. 파일이나 채팅에 적지 않는다. 자세한 설정은 위 "팀원 설치 안내"와 `ai-server/README.md`.

## 주요 API

| 메서드     | 경로                                                             | 설명                                                                                                              |
| ---------- | ---------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| GET        | `/api/exams?q=&state=&page=&size=`                               | 내담자 리스트                                                                                                     |
| POST       | `/api/exams`                                                     | 새 검사                                                                                                           |
| DELETE     | `/api/exams/{id}`                                                | 검사 지우기                                                                                                       |
| GET        | `/api/record?examId=`                                            | 검사 기록 화면용 검사 읽기                                                                                        |
| GET        | `/api/analysis?examId=`                                          | 결과지 분석 화면용 검사 읽기                                                                                      |
| POST       | `/api/record`                                                    | 반응 전체 자동 저장(5초마다)                                                                                      |
| POST       | `/api/record/submit`                                             | 반응 전체 최종 저장(+ 기록 중이면 검사 완료)                                                                      |
| PATCH      | `/api/record/words`                                              | 대체 단어로 반응·질문 답변 바꾸기                                                                                 |
| POST       | `/api/exams/{id}/analysis?force=`                                | AI 부호 제안 받기                                                                                                 |
| PUT / POST | `/api/exams/{id}/responses/{rid}/code`, `/accept`, `/unconfirm`  | 부호 고치기·확정·확정 취소                                                                                        |
| POST       | `/api/exams/{id}/coding/confirm`, `/coding/reopen`               | 부호 확정(요약 계산) / 다시 고치기                                                                                |
| PUT / POST | `/api/exams/{id}/summary`, `/summary/confirm`, `/summary/reopen` | 요약 값 고치기 / 점수 확정(보고서 초안) / 다시 고치기                                                             |
| PUT / POST | `/api/exams/{id}/report`, `/report/confirm`, `/report/reopen`    | 보고서 저장 / 확정 / 다시 고치기                                                                                  |
| GET        | `/api/exams/{id}/report.docx`                                    | Word 내려받기(어느 단계든. 아직 없는 부분은 "아직 작성되지 않음". [검사 완료]를 누르면 자동으로 저장)             |
| GET        | `/api/exams/{id}/report.hwpx`                                    | 한글(.hwpx) 내려받기. docx와 같은 구조. 파일은 AI 서버(`POST /report/hwpx`)가 만들어서 AI 서버가 켜져 있어야 한다 |

### 공지·문의·관리자

| 메서드              | 경로                                       | 누가       | 설명                                                                                                                                                                                |
| ------------------- | ------------------------------------------ | ---------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| GET                 | `/api/notices?page=&size=`                 | 누구나     | 공지 목록(중요도 1 긴급 → 4 참고, 같은 중요도는 최근 것부터)                                                                                                                        |
| GET                 | `/api/notices/latest`, `/api/notices/{id}` | 누구나     | 가장 최근에 쓴 공지 1개(없으면 204, 처음 화면 공지 띠) / 공지 하나                                                                                                                  |
| GET                 | `/api/account/me`                          | 누구나     | 임상심리사 로그인 상태(이메일, 소속 병원)                                                                                                                                           |
| POST                | `/api/account/signup`, `/login`, `/logout` | -          | 임상심리사 회원가입(이메일이 아이디, 비밀번호 영문+숫자 8자 이상, 소속 병원 선택) / 로그인 / 로그아웃                                                                               |
| POST                | `/api/account/password/reset`              | -          | 비밀번호 찾기: 가입한 이메일이면 재설정 링크(30분, 한 번만)를 메일로 보낸다. 링크를 누르기 전에는 비밀번호가 바뀌지 않는다(가입 여부와 상관없이 같은 답, 같은 이메일은 1분에 한 번) |
| POST                | `/api/account/password/reset/confirm`      | -          | 메일 링크의 token과 새 비밀번호로 비밀번호를 바꾼다                                                                                                                                 |
| POST                | `/api/account/password`                    | 임상심리사 | 비밀번호 변경(지금 비밀번호 확인)                                                                                                                                                   |
| PUT                 | `/api/account/work`                        | 임상심리사 | 소속 병원 변경(마이페이지). 비우면 소속 없음, 100자 이하. 다른 기기의 로그인은 끊지 않는다                                                                                          |
| GET                 | `/api/inquiries/options`                   | 누구나     | 문의 종류·관련 기능 목록                                                                                                                                                            |
| GET                 | `/api/hospitals?q=&limit=`                 | 누구나     | 소속 병원 찾기(지금은 임시 병원 100곳, `hospital/HospitalDirectory`를 외부 API로 바꿀 자리)                                                                                         |
| POST                | `/api/inquiries`                           | 누구나     | 문의 쓰기. 병원을 비우면 "익명"                                                                                                                                                     |
| GET                 | `/api/auth/csrf`, `/me`, `/signup-open`    | 누구나     | CSRF 토큰 / 로그인 상태 / 첫 관리자 만들기가 열려 있는지                                                                                                                            |
| POST                | `/api/auth/signup`, `/login`, `/logout`    | -          | 첫 관리자 만들기(관리자가 없을 때만) / 로그인 / 로그아웃                                                                                                                            |
| GET / PATCH         | `/api/admin/inquiries`, `/counts`, `/{id}` | 관리자     | 문의 목록 / 상태별 개수 / 상태 바꾸기(대기·처리 중·해결)                                                                                                                            |
| POST / PUT / DELETE | `/api/admin/notices[/{id}]`                | 관리자     | 공지 쓰기·고치기·지우기                                                                                                                                                             |
| GET / POST          | `/api/admin/users`                         | 관리자     | 관리자 목록 / 관리자 추가                                                                                                                                                           |
| DELETE              | `/api/admin/users/{id}`                    | 관리자     | 다른 관리자 삭제(자기 계정과 검사가 있는 계정은 안 됨)                                                                                                                              |

- 관리자 화면은 `http://localhost:3000/admin`. 관리자가 한 명도 없으면 로그인 화면에 [첫 관리자 만들기]가 보인다. 그 뒤로는 로그인한 관리자만 다른 관리자를 추가한다.
- 로그인은 서버 세션(쿠키) 방식. 비밀번호는 bcrypt로 저장하고, 5번 틀리면 5분 동안 막는다.
- `/api/auth/**`, `/api/account/**`, `/api/admin/**`의 POST·PUT·PATCH·DELETE는 `X-CSRF-TOKEN` 헤더가 필요하다(프런트 `lib/api.js`가 알아서 붙인다).
- 임상심리사 계정은 관리자와 같은 `users` 표에 role `USER`로 들어간다(테이블 정의서의 USER/ADMIN). PR #39부터 검사 기능을 사용하려면 임상심리사 또는 관리자 로그인이 필요하다. "본인 검사만 보기"는 다음 작업이다.
- 비밀번호 찾기 메일은 SMTP로 보낸다. 메일 서버는 환경 변수로만 넣는다: `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`(Gmail이면 앱 비밀번호), `SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH=true`, `SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE=true`, 보내는 사람을 따로 쓰려면 `MAIL_FROM`. 메일은 HTML과 일반 텍스트를 함께 보내고 보내는 이름은 `InkSight`다.
- 메일 서버 설정이 없으면: 개발용(local)은 재설정 링크를 서버 로그에만 남기고, 서버(mysql)에서는 "지금은 메일을 보낼 수 없습니다"로 알린다. 재설정 링크는 `INKSIGHT_FRONTEND_URL`(없으면 `cors-origins`의 첫 주소) 기준으로 만든다. 메일이 안 가도 기존 비밀번호는 그대로다.
- 임상심리사 계정은 관리자와 같은 `user` 표에 role `USER`로 들어간다(테이블 정의서의 USER/ADMIN). PR #39부터 검사 기능을 사용하려면 임상심리사 또는 관리자 로그인이 필요하다. "본인 검사만 보기"는 다음 작업이다.

## 실제 AI 연결

- 부호화 AI는 `coding/CodingAi` 인터페이스와 `inksight.ai.provider` 설정을 사용한다.
- API 키는 환경 변수 `AI_API_KEY_OPENAI`·`AI_API_KEY_ANTHROPIC`(회사별)로만 넣는다. 파일이나 채팅에 적지 않는다.

### 보고서 AI 초안 생성

보고서 AI는 공통 AI 서버(`ai-server/`, FastAPI)에 통합되어 있으며, 부호화 및 OCR AI와 독립적으로 설정할 수 있다.

#### 주요 기능

- 구조적 요약표 기반 보고서 초안 및 근거 점수 생성
- 임상심리사가 수정한 요약 점수 우선 적용
- AI 응답의 JSON 형식, 지표명, 값 및 자료형 검증
- 보고서 생성 모델명 및 프롬프트 버전 저장
- 보고서 수정, 수동 저장, 확정 및 재생성
- 미저장 변경 사항 및 저장·확정 처리 상태 표시
- 저장 및 확정 요청의 중복 실행 방지
- 저장 실패 시 보고서 확정 차단
- 확정 응답 불일치 또는 유실 시 서버 상태 재조회
- 미저장 내용이 있는 경우 일반 링크 이동 및 새로고침 경고
- 토큰 사용량, 예상 API 비용 및 응답 시간 기록
- 동일 검사에 대한 중복 보고서 생성 요청 차단
- 허용 근거 지표 목록 기반 출력 정확성 강화
- RAG 기반 전문 지식 검색 및 관련 근거 지표 추출
- 조건 기반 해석 규칙과 의미 검색 결과 결합
- 사전 생성 벡터를 활용한 임베딩 API 호출 없는 검색
- v7의 null 근거 지표 제외 및 원본 값 검증
- AI 생성 실패 시 SUMMARY 상태 유지

#### 실행 설정

`ai-server/.env.example`을 참고하여 `ai-server/.env`를 설정한다.

- 비용 없는 기능 시험: `AI_REPORT_PROVIDER=fake`
- 실제 OpenAI 사용: `AI_REPORT_PROVIDER=openai`
- 기본 OpenAI 모델: `gpt-4.1-mini`
- 현재 보고서 프롬프트: v7
- 최대 출력 토큰: 4,096
- 최대 호출 횟수: 최초 호출 포함 2회

AI 서버를 실행한다.

```bash
cd ai-server
python -m pip install -r requirements.txt
uvicorn app.main:app --port 8000
```

Spring 백엔드 실행 전 다음 환경 변수를 설정한다(PowerShell 기준).

```powershell
$env:INKSIGHT_AI_REPORT_PROVIDER="server"
$env:AI_SERVER_URL="http://localhost:8000"
```

Spring의 기본 보고서 AI 제공 방식은 `dummy`이다.

#### 보고서 상태 관리

| 동작                       | 상태 변화                      |
| -------------------------- | ------------------------------ |
| AI 보고서 초안 생성 성공   | SUMMARY → REPORT               |
| AI 보고서 초안 생성 실패   | SUMMARY 유지                   |
| 보고서 수정 및 저장        | REPORT 유지                    |
| 보고서 확정                | REPORT → COMPLETE              |
| 확정된 보고서 다시 수정    | COMPLETE → REPORT              |
| 구조적 요약 점수 다시 수정 | REPORT 또는 COMPLETE → SUMMARY |

구조적 요약 단계로 돌아가면 기존 보고서를 삭제한다. 점수를 다시 확정하면 변경된 요약표를 기반으로 새로운 보고서를 생성한다.

AI 보고서는 임상심리사의 검토를 보조하는 초안이며 자동 진단 결과가 아니다.

#### 상세 기술 문서

- [AI 서버 및 보고서 AI 상세 문서](ai-server/README.md)
- [프롬프트 변경 이력](ai-server/prompts/CHANGELOG.md)

상세 문서에는 환경 설정, 내부 API 명세, 출력 검증, 프롬프트 버전 관리, 테스트 결과 및 트러블슈팅을 기록한다.

#### 현재 보고서 처리 정책

- 보고서 편집은 자동 저장하지 않으며 저장 버튼으로 서버에 반영한다.
- 미저장 내용이 있는 상태에서 확정하면 저장 성공 이후 확정 요청을 보낸다.
- 저장 응답이 요청 내용과 일치하지 않으면 저장 완료로 처리하지 않는다.
- 저장 전 요청 거절로 분류하는 HTTP 상태는 400, 401, 403, 404, 405, 409, 415이다.
- 저장 결과가 불확실하면 정상 저장이 확인될 때까지 불확실성을 유지한다.
- 확정 결과가 불확실하면 서버 상태 확인을 우선한다.
- AI 초안 복원은 편집 내용만 변경하며 별도 저장이 필요하다.
- 보고서 화면에서 인증 만료 오류가 발생하면 자동 로그인 화면 이동 대신 오류를 표시한다.
- AI 보고서 생성에는 DB의 최신 구조적 요약표를 사용한다.
- DB 요약표가 없으면 AI를 호출하지 않고 404를 반환한다.
- SUMMARY 단계의 Word 다운로드에는 최신 DB 요약표를 사용한다.
- DB 요약표가 없는 경우 기존 검사 문서의 요약표로 Word 다운로드를 제공하고 경고 로그를 남긴다.
- REPORT 및 COMPLETE 단계에서는 보고서 생성 당시의 요약표를 사용한다.

#### 이전 검증 현황 (2026-12-18, PR #51)

| 검증 항목                      | 전체 | 정상 통과 | 예상 실패 | 미해결 실패 |
| ------------------------------ | ---: | --------: | --------: | ----------: |
| Spring 보고서 관련 회귀 테스트 |  339 |       337 |         0 |           2 |
| 프런트엔드 단위 테스트         |  392 |       391 |         1 |           0 |
| 요약표 연동 실서버 E2E         |   31 |        31 |         0 |           0 |
| 합계                           |  762 |       759 |         1 |           2 |

위 집계는 최초 실행 결과에 통합 테스트 6건의 재검증 결과를 대체 반영한 것이다.
최신 전체 테스트를 한 번에 재실행한 결과는 아니다.

PR #51 리뷰어의 별도 백엔드 전체 실행 결과는 475개 중 473개 통과, 2개 실패이다.
실패 항목은 ReportSummaryLinkIntegrationTest의 note 보존 단언 2건이다.

프런트엔드 예상 실패 1건은 저장 요청 무응답 시 편집 잠금이 해제되지 않는 기존 결함이다.
it.fails로 관리하며 기능이 정상 동작한다는 의미는 아니다.

실서버 E2E는 H2와 로컬 모의 AI를 사용하였다.
이번 회귀 검증에서는 실제 유료 AI API를 호출하지 않았다.

#### 최신 회귀 검증 (2026-12-20, 이슈 #54)

기준 develop 커밋: `e51f8f5`

| 검증 항목      | 전체 | 정상 통과 | 예상 실패 | 미해결 실패 |
| -------------- | ---: | --------: | --------: | ----------: |
| Python AI 서버 | 1195 |      1195 |         0 |           0 |
| Spring 백엔드  |  478 |       478 |         0 |           0 |
| 프런트엔드     |  392 |       391 |         1 |           0 |
| 합계           | 2065 |      2064 |         1 |           0 |

- 격리 환경에서 전체 회귀 테스트 수행.
- 프런트엔드 예상 실패 1건은 기존 it.fails 테스트이다.
- ESLint 및 Next.js 프로덕션 빌드 성공.
- 이번 회귀 검증 중 실제 유료 API 호출 0회.
- PR #52 요약표 수정 사항을 포함하여 검증하였다.
- 실제 v7 보고서 품질 및 배포 환경 E2E는 추가 검증이 필요하다.

#### 실제 AI API 검증

- v6 단일 가상 요약표 검증: HTTP 200
- 근거 지표 경로, 값 및 자료형 일치: 38/38
- LLM 호출 시간: 14.58초
- 예상 API 비용: $0.0033448

단일 사례의 출력 정확성 검증이며 임상적 해석 정확도를 의미하지 않는다.

#### 알려진 한계 및 후속 개선

- 요약표 수정 과정에서 기존 note가 유실되는 결함이 확인되었다.
- PR #51 리뷰에서 confirmed 보존 문제도 지적되었다.
- 요약표 담당 코드 수정 반영 후 note 및 confirmed 보존과 후속 단언을 재검증해야 한다.
- 저장 요청 타임아웃 및 안전한 재시도 정책이 필요하다.
- 일반 링크 이동 및 새로고침 경고는 제공하지만 SPA 이동, 로그아웃, 강제 종료 등에 대한 미저장 내용 보호는 완전하지 않다.
- 미저장 편집 내용을 브라우저 저장소에 별도로 보관하지 않는다.
- 여러 탭에서 동일 검사를 수정하는 경우의 충돌 방지는 공통 저장 영역의 후속 개선 사항이다.
- 프런트엔드와 백엔드의 공백 및 채움 문자 검증 기준을 통일해야 한다.
- 기존 검사 문서 요약표를 사용하는 Word 호환 정책은 최신 DB 점수와의 일치를 보장하지 않는다.
- 요약표 내부 Map 객체의 얕은 복사 관련 개선 사항이 남아 있다.
- 실제 MySQL, Firefox 및 Safari 환경의 최종 검증은 수행하지 않았다.
- 통제와 스트레스 내성 영역의 RAG 연동을 구현하였다.
- 전문 지식의 임상적 검토와 나머지 해석 영역 확장이 필요하다.
- 실제 v7 보고서 품질 평가, LLM as a Judge 및 평가 데이터셋 구축은 후속 작업으로 진행한다.
- PR #52 요약표 수정 반영 이후 전체 회귀 테스트를 다시 실행하였다.

#### 테스트 실행 및 검증 이력

- [보고서 프런트엔드 회귀 테스트](tests/report-frontend/README.md)
- [요약표 연동 E2E 테스트](tests/report-summary-e2e/README.md)
- [보고서 상세 검증 이력](tests/report-verification-history.md)
- [프런트엔드 상세 검증 이력](tests/report-frontend/VERIFICATION_HISTORY.md)

과거 PR별 테스트 결과, 변이 시험, 실제 API 검증 및 상세 트러블슈팅은 검증 이력 문서에 보존한다.
