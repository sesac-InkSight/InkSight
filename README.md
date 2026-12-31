# InkSight

로르샤흐 검사 결과지 작성을 돕는 웹 서비스다. 임상심리사가 반응을 기록하면 AI가 부호를 제안하고, 프로그램이 점수를 계산하고, AI가 보고서 초안을 쓴다. **확정은 언제나 임상심리사가 한다.** AI 결과는 참고 자료이며 진단이 아니다.

부트캠프 파이널 프로젝트로 R-Ink 팀이 만들었다. AWS에 올려 비영리 파일럿으로 운영하고 있고, 2027년 1월 14일에 끝난다.

## 왜 만들었나

임상심리사는 로르샤흐 반응을 하나하나 부호로 바꾸는 데 많은 시간을 쓴다. AI가 부호를 먼저 제안하면 이 시간을 줄일 수 있는지 확인하려고 만들었다.

## 쓰는 순서

| 단계 | 하는 일 |
| --- | --- |
| 1. 검사 기록 | 카드 그림에 반응 영역을 표시하고 반응과 질문 답변을 적는다. 적은 내용은 자동으로 저장된다 |
| 2. 부호 검토 | AI가 제안한 부호를 반응마다 확인하고 고쳐서 확정한다 |
| 3. 구조적 요약 | 확정한 부호로 프로그램이 점수를 계산한다. AI를 쓰지 않는다 |
| 4. 보고서 작성 | AI 초안을 고쳐서 확정하고 Word나 한글(.hwpx) 파일로 내려받는다 |

부호와 보고서는 AI 없이 직접 입력할 수도 있다.

아래 그림의 내용은 지어낸 예시이고, 카드 그림은 일부러 가렸다. 빨간 번호는 이용 안내에 쓴 것이다.

**검사 기록**

<img src="frontend/public/guide/03-record.png" alt="검사 기록 화면. 카드 그림에 영역을 표시하고 반응과 질문 답변을 적는다" width="720">

**부호 검토**

<img src="frontend/public/guide/07-coding.png" alt="부호 검토 화면. AI가 제안한 부호를 반응마다 고치거나 수락한다" width="720">

**보고서 작성**

<img src="frontend/public/guide/09-report.png" alt="보고서 작성 화면. AI 초안을 고치고 근거로 쓴 점수를 함께 본다" width="720">

## 구성

```mermaid
flowchart LR
  U[브라우저] --> N[Nginx]
  N --> F[화면<br/>Next.js]
  N --> B[백엔드<br/>Spring Boot]
  B --> D[(MySQL)]
  B --> A[AI 서버<br/>FastAPI]
  A --> O[LLM API]
```

- 실제 서버는 EC2 한 대에 Nginx, 화면, 백엔드, AI 서버를 올리고 DB는 RDS MySQL 8.4를 쓴다. Docker는 쓰지 않는다.
- 밖에서는 Nginx로만 들어온다. AI 서버는 백엔드만 부른다.
- 내 PC에서는 Nginx와 MySQL 없이 돈다. 기본 DB는 H2 파일이다.

| 폴더 | 내용 |
| --- | --- |
| `backend/` | Spring Boot 4.2, Java 21, Gradle. 포트 8080 |
| `frontend/` | Next.js 15.5, JavaScript, CSS Modules. 포트 3000 |
| `ai-server/` | Python 3.12, FastAPI. 부호 제안, 보고서 초안·평가, HWPX 생성. 포트 8000 |
| `private-data/` | 워크북에서 옮긴 표(저작권 자료). `.gitignore`에 있어 새 파일은 올라가지 않는다 |
| `scripts/` | 백업·복원, Windows 실행 |
| `tests/` | 보고서 화면 회귀 테스트, 요약표 연동 E2E, 검증 이력 |

## 문서에서 찾기

| 알고 싶은 것 | 어디 |
| --- | --- |
| 처음 받아서 켜기 | [팀원 설치 안내](#팀원-설치-안내-처음-받았을-때) |
| 직접 하나씩 켜기, DB 구조 바꾸기, 테스트 | [실행 방법](#실행-방법) |
| 누가 무엇을 정하나 | [흐름과 역할 나누기](#흐름과-역할-나누기) |
| API 목록 | [주요 API](#주요-api) |
| 실제 AI 연결, 보고서 AI, 검사 상태 | [실제 AI 연결](#실제-ai-연결) |
| 부호 제안과 보고서 AI의 설계 | [AI 서버 문서](ai-server/README.md) |

## AI 설정에서 헷갈리기 쉬운 것

AI 설정은 Spring과 Python AI 서버에 따로 있고 기본값이 서로 다르다.

- **Spring**: 부호 제안과 보고서 초안의 기본값은 모두 `dummy`(가짜 응답)다. `server`로 바꿔야 AI 서버를 부른다.
- **Python AI 서버**: 부호 제안은 `AI_PROVIDER`로 정하고, **비어 있으면 AI 서버가 시작하지 않는다.** `./dev.sh`는 `ai-server/.env`도 없을 때만 `fake`를 넣어 준다. **보고서 초안은 `AI_REPORT_PROVIDER`를 비우면 `openai`(유료)다.**
- **보고서 평가(Judge)**: Spring에 `dummy` 설정이 없어 평가를 요청하면 AI 서버를 부른다. `AI_JUDGE_PROVIDER`를 비우면 `AI_REPORT_PROVIDER`가 `fake`일 때만 `fake`이고, 그 밖에는 `openai`(유료)다.
- **`AI_PROVIDER=fake`는 보고서와 평가의 유료 호출을 막지 못한다.** 비용 없이 켜는 방법은 아래 "비용 없이 실행하기(fake)"에 있다.

## 팀원 설치 안내 (처음 받았을 때)

### 1. 준비물

JDK 21, Node.js 20 이상(프런트 `npm test`는 22.22.2 이상), Python 3.12(AI 서버, `./dev.sh`가 가상환경을 만든다). 자세한 것은 아래 "0. 준비물".

### 2. 받아서 켜기

```bash
git clone <저장소 주소> && cd InkSight
./dev.sh          # Mac. 백엔드(8080) + 프런트엔드(3000) + AI 서버(8000)를 함께 켠다. Ctrl+C로 모두 끈다
```

- Windows는 가짜 AI로 켤 때 `run.bat`, 실제 AI로 켤 때 `AI_run.bat`을 더블클릭한다(아래 "한 번에 실행").
- `./dev.sh`와 `AI_run.bat`은 켤 때마다 `ai-server/requirements.txt`에서 빠진 패키지를 설치한다.
- 처음 켤 때 패키지를 설치하고 `frontend/.env.local`을 만든다. 브라우저는 <http://localhost:3000> 이다.
- 이전에 켠 서버가 남아 "포트를 이미 쓰고 있습니다"가 나오면 `./dev.sh stop`.
- **아무 설정 없이도 돈다.** 기본은 H2 파일 DB이고, 시연용 더미 검사·공지·문의가 자동으로 들어간다.

### 3. 설정 파일

가짜 AI로 개발만 하면 만들 것이 없다. 필요할 때 예시 파일을 복사해 값을 채운다. 만든 파일은 git에 올라가지 않는다.

| 만들 파일 | 복사할 예시 | 언제 필요한가 |
| --- | --- | --- |
| `ai-server/.env` | `ai-server/.env.example` | 실제 AI를 쓸 때. **AI 키는 여기에만** 넣는다 |
| `.env`(저장소 맨 위) | `.env.example` | MySQL을 쓰거나 실제 서버에 올릴 때 |
| `frontend/.env.local` | `frontend/.env.example` | 직접 만들지 않아도 된다(실행 파일이 만든다) |

예시 파일은 꼭 채울 것이 위에, 기본값을 바꿀 때만 쓰는 것이 아래에 있다. 앞에 `#`이 붙은 설정은 기본값을 쓰고 있다는 뜻이고, 바꿀 때만 `#`을 지운다.

**무엇을 하려는지에 따라 채울 것**

| 하려는 일 | 채울 것 |
| --- | --- |
| 가짜 AI로 개발 | 없음 |
| 실제 AI로 개발 | `ai-server/.env`의 `AI_PROVIDER`, `AI_REPORT_PROVIDER`, `AI_API_KEY_OPENAI`. `./dev.sh`는 `.env`의 `INKSIGHT_AI_PROVIDER=server`, `INKSIGHT_AI_REPORT_PROVIDER=server`도 필요하다 |
| 내 PC의 MySQL로 개발 | `.env`의 `SPRING_PROFILES_ACTIVE=local`, `DB_PASSWORD` |
| 실제 서버에 올리기 | `.env.example`의 1~3번 칸과 `ai-server/.env.example`의 1~2번 칸 전부. `SPRING_PROFILES_ACTIVE=mysql` |

**알아 둘 것**

- **`.env`를 읽는 곳**: `./dev.sh`, `run.bat`, `AI_run.bat`이 읽어 백엔드에 넘긴다. IntelliJ 등에서 백엔드를 따로 켜면 읽지 않으므로 실행 구성의 환경 변수에 넣고, **이름 앞뒤에 공백이 들어가지 않게** 한다(공백이 있으면 값이 무시된다).
- **DB 주소**: `local`은 `localhost:DB_PORT`, `mysql`은 `localhost:3306`이다. 다른 주소는 `SPRING_DATASOURCE_URL`로 바꾼다.
- **보고서 AI**: `AI_REPORT_PROVIDER`가 없으면 `openai`로 부른다. 비용 없이 시험하려면 `fake`를 넣는다.
- **관리자 가입 키(`INKSIGHT_ADMIN_KEY`)**: 첫 관리자를 만들 때 한 번 입력한다. 실제 서버(`mysql`)는 이 값이 없으면 관리자를 만들 수 없다. 개발용(`h2`, `local`)은 비워 두면 키 없이 만든다.
- **AI 서버 인증(`AI_SERVER_TOKEN`)**: 두 서버의 값이 다르면 AI 서버가 401로 거절한다. `.env`에 넣으면 `./dev.sh`가 두 서버에 함께 넘긴다. 비우면 인증 없이 돌므로, 다른 컴퓨터에서 닿는 곳(`--host 0.0.0.0`, 서버 배포)에서는 반드시 채운다.
- **메일**: Amazon SES로 보낸다. 키 없이 서버(EC2)의 역할 권한을 쓰며, `MAIL_FROM`과 `INKSIGHT_SES_REGION`을 둘 다 넣어야 한다. 내 PC에서는 비워 두면 재설정 링크가 서버 로그에 남는다.
- **AI 횟수(`INKSIGHT_AI_DAILY_LIMIT`)**: 계정마다 하루에 부호 제안과 보고서를 각각 몇 번 할 수 있는지다. 기본 2번이고 0이면 제한하지 않는다. 다 써도 직접 입력으로 검사를 끝까지 할 수 있다.
- **이메일 인증(`INKSIGHT_EMAIL_VERIFICATION`)**: 켜면 가입한 뒤 메일의 링크(24시간)를 눌러야 로그인할 수 있다. SES 샌드박스를 해제하기 전에 켜면 메일이 가지 않아 가입할 수 없다.
- **로그인 쿠키**: 화면과 서버가 서로 다른 도메인이면 `SESSION_COOKIE_SAME_SITE=none`과 `SESSION_COOKIE_SECURE=true`를 함께 넣는다. Safari처럼 제3자 쿠키를 막는 브라우저에서는 그래도 로그인이 안 되므로, 가능하면 같은 도메인의 하위 주소(`app.example.com`, `api.example.com`)를 쓴다. 서버를 HTTP로 시험할 때만 `SESSION_COOKIE_SECURE=false`로 둔다.
- **자동 로그인(`INKSIGHT_REMEMBER_ME_DURATION`)**: 단위가 없으면 밀리초로 읽어 바로 풀린다. 세션 시간(30분)보다 길게 둔다.
- **문의 보관(`INKSIGHT_INQUIRY_RETENTION_DAYS`)**: 기간이 지난 문의는 처리 전이어도 지우며 되살릴 수 없다.
- 키를 채팅, 문서, 커밋에 적지 않는다.

### 4. 데이터와 암호화

- 내담자 기록(`backend/data/`)은 git에 올라가지 않는다. 받으면 빈 상태에서 시작하고, 더미 데이터는 서버가 만든다.
- 검사 반응과 부호화 근거(DB `exam_coding`), 보고서와 평가 이력(DB `exam_report`, `exam_report_judge`), AI 정확도 기록의 반응 글(DB `ai_feedback`), `data/exams/*.json`(요약표)는 AES-256-GCM으로 암호화해 저장한다. 내담자 이름·코드(`exam`), 요약표의 DB 사본(`exam_summary`), 검사 JSON의 파일 이름(내담자 이름이 들어간다)은 **암호화하지 않는다.** 개발용 프로필은 코드에 든 공개 키로 돌므로 **개발 데이터만** 안전하다. 실제 내담자 데이터는 직접 만든 키(`openssl rand -base64 32`)를 `INKSIGHT_CRYPTO_KEY`로 넣어야 하고, 키를 잃으면 데이터를 읽을 수 없다.
- 다른 사람이 만든 암호화 데이터를 읽으려면 (1) 암호화된 파일·DB를 안전한 경로로 받고 (2) **같은 `INKSIGHT_CRYPTO_KEY`**를 별도 경로(비밀번호 관리자 등)로 받아야 한다. 키는 git에 올리지 않는다.
- 예전에 `backend/data`가 git에 올라가 있었다. 이를 끊은 커밋을 받으면 로컬의 `backend/data` 파일이 지워질 수 있으니, **받기 전에 폴더를 복사해 둔다.**

### 5. 백업과 복원

**백엔드를 끈 뒤** 실행한다(Windows는 `python3` 대신 `python`).

```bash
python3 scripts/backup.py                              # backups/ 에 zip 하나를 만든다
python3 scripts/backup.py restore backups/파일이름.zip  # 되살린다
```

- 담는 것: `backend/data` 전체. `SPRING_PROFILES_ACTIVE`가 `local`·`mysql`이면 DB 덤프도 담는다(MySQL의 `mysqldump`, `mysql`이 PATH에 있어야 한다). 루트 `.env`를 읽으므로, IDE 실행 설정에만 넣은 값은 셸 환경 변수로도 넣는다.
- **암호화 키(`INKSIGHT_CRYPTO_KEY`)는 담지 않는다.** 키를 잃으면 백업도 읽을 수 없으니 비밀번호 관리자 등에 따로 보관한다. 백업할 때와 키가 다르면 복원을 거절한다.
- 내담자 이름은 암호화돼 있지 않다. 백업 파일은 데이터 원본처럼 다루고, 같은 디스크가 아닌 곳에도 복사해 둔다.
- 복원은 지금 상태를 먼저 백업하고, 기존 폴더는 `backend/data.before-restore-날짜`로 남긴다. MySQL은 `inksight` DB를 지우고 백업 내용으로 다시 만든다.
- 자동으로 돌지는 않는다. 정기 백업이 필요하면 작업 스케줄러나 cron에 등록한다. 실제 서버는 이 스크립트를 쓰지 않고, 검사 파일을 1시간마다 DB에 따로 복사한다.

## 실행 방법

### 한 번에 실행: `run.bat`·`AI_run.bat`(Windows), `./dev.sh`(Mac)

| 실행 파일 | 켜는 것 | AI |
| --- | --- | --- |
| `run.bat` | 백엔드, 화면 | 항상 가짜 응답(비용 없음). `.env`에 `INKSIGHT_AI_PROVIDER=server`가 있어도 가짜로 켠다 |
| `AI_run.bat` | AI 서버, 백엔드, 화면 | 실제 모델(분석하면 비용이 든다) |
| `./dev.sh` | AI 서버, 백엔드, 화면 | 설정 파일을 따른다 |

- `AI_run.bat`을 쓰려면 Python 3.12를 설치하고, `ai-server/.env.example`을 `ai-server/.env`로 복사해 `AI_PROVIDER`, `AI_REPORT_PROVIDER`와 그 회사의 API 키를 넣는다. 둘 중 하나라도 `fake`면 켜지지 않는다.
- Windows 실행 파일은 창 하나에서 돌고, 준비되면 브라우저에서 <http://localhost:3000> 이 열린다. 끌 때는 그 창에서 Ctrl+C를 누른다(백엔드가 DB를 닫고 스스로 끝난다). 백엔드는 켤 때의 코드로 돌므로 Java 코드를 고치면 껐다 켠다. 다른 실행 파일로 바꿀 때는 먼저 끈다.
- Windows에서 켜지지 않으면 `backend/build/windows-run/`의 로그를 본다.
- 처음 실행할 때는 `.env.local`을 만들고 프런트엔드 패키지를 설치하므로 몇 분 걸릴 수 있다.
- 다른 PC에서 처음 받을 때는 아래 "0. 준비물"(Java, Node.js)을 먼저 갖춘다.

아래는 직접 하나씩 실행하는 방법이다.

### 0. 준비물

- JDK 21(권장), Node.js 20 이상(프런트 `npm test`는 22.22.2 이상)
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
cd backend
./gradlew bootRun
```

- 기본 DB는 H2 파일 DB(`backend/data/db`)다. 설치할 것이 없다. 반응과 부호(`exam_coding`), 보고서(`exam_report`), 평가 이력(`exam_report_judge`)은 DB에, 요약표가 든 검사 JSON은 `backend/data/exams/`에 저장된다. **검사를 열려면 둘 다 있어야 한다.**
- MySQL을 쓸 때(8.4 기준. AWS RDS도 8.4로 만든다): 환경 변수 `DB_USERNAME`, `DB_PASSWORD`를 설정하고 `./gradlew bootRun --args='--spring.profiles.active=mysql'`
  - MySQL에 빈 데이터베이스 `inksight`를 미리 만들어 둔다(utf8mb4, 시간대 Asia/Seoul 권장). 표는 Flyway가 만든다.
  - 서버(AWS 등)에서는 `SPRING_DATASOURCE_URL` 환경 변수로 접속 주소를 바꾼다.
  - H2 주소를 이 변수로 직접 바꿔 쓸 때는 `;MODE=MySQL;WRITE_DELAY=0`을 함께 넣는다. `WRITE_DELAY=0`이 없으면 강제 종료 때 이미 커밋한 내용이 사라질 수 있다.
- 인증서 오류(PKIX)로 Gradle 내려받기가 실패하면 `JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT`를 설정한다.

#### DB 스키마 관리(Flyway)

테이블 구조는 Flyway가 `backend/src/main/resources/db/migration/`의 SQL 파일로 만든다. 서버가 시작될 때 아직 적용하지 않은 파일을 번호 순서대로 실행한다.

- 파일은 아래와 같다. 비어 있는 번호(2~7)는 V1에 합쳤다. H2와 MySQL에서 같은 문장으로 돌아간다. 표·칸 이름은 소문자로 쓴다(RDS는 대소문자를 구분한다).

  | 파일 | 내용 |
  | --- | --- |
  | `V1__init_schema.sql` | 처음 구조(표 8개) |
  | `V8__drop_temp_password.sql` | 임시 비밀번호 칸 삭제 |
  | `V9__exam_coding_codes.sql` | 부호화 결과를 `exam_coding`에 저장 |
  | `V10__alter_fk.sql` | 회원 탈퇴를 위한 외래 키 삭제 규칙 |
  | `V11__exam_report.sql` | 보고서(`exam_report`) |
  | `V12__exam_report_judge.sql` | 보고서 평가 이력(`exam_report_judge`) |
  | `V13__inquiry_image.sql` | 문의에 첨부한 이미지(`inquiry_image`) |
  | `V14__ocr_usage.sql`, `V15__ocr_consent.sql` | 사진 읽기(OCR)용 표와 칸. V21에서 지운다 |
  | `V16__exam_trash.sql` | 휴지통(`exam.deleted_at`) |
  | `V17__terms_agreed.sql` | 약관에 동의한 때(`user.terms_agreed_at`) |
  | `V18__ai_usage.sql` | AI 사용량과 쓸 수 있는 금액(`ai_usage`, `ai_budget`) |
  | `V21__drop_ocr.sql` | 없앤 사진 읽기(OCR)의 데이터와 구조 삭제 |
  | `V22__remember_token.sql` | 자동 로그인을 위한 토큰 테이블 추가(`remember_token`) |
  | `V23__ai_feedback_types.sql` | `ai_feedback`의 부호·모델·프롬프트 버전 칸을 `exam_coding`과 같은 타입으로 맞춤 |
  | `V24__email_pending.sql` | 가입 인증을 아직 하지 않은 계정 표시(`user.email_pending`) |
  | `V25__ai_budget_total.sql` | `ai_budget`의 금액을 이미 쓴 금액까지 더한 총금액으로 바꿈 |

- 시연용 더미데이터는 `db/demo/V19__demo_data.sql`이 넣는다. 시연 계정과 부호화까지 끝난 검사 5건(`DEMO-01`~`DEMO-05`)이다.
  - 개발용 `h2`, `local` 프로필에서만 적용한다. 운영(`mysql`)에는 들어가지 않는다.
  - 시연 계정(개발용): `demo@inksight.test` / `demo657cb1157`
  - 검사 5건의 부호는 더미 AI가 만들었다. 더미 기록은 모델 이름에 `(시연용)`이 붙는다.
  - `V20__demo_usage.sql`은 검사 100건을 분석했다고 가정한 [AI 정확도], [AI 사용량] 기록이다. 토큰, 금액, 칸별 정확도는 실제 시험 기록에 맞췄고 부호와 날짜는 지어냈다.
  - 19번과 20번은 이 파일들이 쓰므로 **다음 구조 변경은 V26부터** 쓴다.
- **구조를 바꿀 때는 이미 있는 파일을 고치지 말고** 다음 번호로 새 파일을 추가한다(적용된 파일을 고치면 서버가 시작되지 않는다). 엔티티(`@Entity`)도 같이 고친다. 팀 레포와 번호가 겹치지 않게 미리 맞춘다. 새 파일을 추가하면 `MigrationChecksumTest`에도 한 줄을 더한다.
- `ddl-auto`는 `validate`다. 엔티티와 DB 구조가 다르면 어느 컬럼인지 알려 주며 서버가 멈춘다. TEXT 칸에는 `@Lob`을 붙이지 않는다(H2에서 타입이 달라 멈춘다).
- 12-22에 V1~V7을 새 V1 하나로 합쳤다. 그 전에 만든 DB로는 서버가 시작되지 않으니 지우고 새로 만든다. H2는 `backend/data/db/` 폴더, MySQL은 `inksight` 데이터베이스를 지운다. 검사 JSON(`backend/data/exams/`, `backend/data/local/`)도 같이 지운다(파일 이름에 검사 번호가 들어가 새 검사와 섞일 수 있다).
- 12-23에 부호화 결과를 검사 JSON에서 DB(`exam_coding`, V9)로 옮겼다. 그 전에 분석한 검사는 부호가 옮겨지지 않아 비어 보인다. 위와 같이 DB와 검사 JSON을 지우고 새로 시작한다.
- MySQL로 옮길 때는 빈 데이터베이스를 만들고 `SPRING_PROFILES_ACTIVE=mysql`로 시작하면 V1부터 자동으로 만들어진다. H2의 기존 데이터는 따로 옮겨야 한다.
- 자동 시험(`./gradlew test`)은 메모리 H2에 같은 SQL을 적용해 돌린다(`test` 프로필). 개발용 H2 파일 DB는 건드리지 않는다.

### 2. 프런트엔드

```powershell
cd frontend
copy .env.example .env.local
npm install
npm run dev
```

브라우저에서 <http://localhost:3000> 을 연다.

### 3. 테스트

PR을 올리면 GitHub Actions가 백엔드·화면·AI 서버 시험과 화면 빌드를 자동으로 돌린다(`.github/workflows/ci.yml`). 내 PC에서는 따로 돌린다.

```powershell
cd backend; ./gradlew test                  # 백엔드
cd frontend; npm test; npm run lint          # 화면
cd ai-server; pip install -r requirements-report-test.txt; python -m pytest -q   # AI 서버
```

- 백엔드 시험은 메모리 H2만 쓴다. MySQL 시험은 시험용 서버의 포트를 `INKSIGHT_TEST_MYSQL_PORT`에 넣었을 때만 돈다(3306은 거부한다).
- H2와 MySQL에서 같은 보고서의 저장과 확정이 겹칠 때 두 처리 순서의 응답 코드, 최종 본문, `COMPLETE` 상태와 확정 표시를 확인한다. MySQL에서는 저장과 확정을 동시에 보내는 시험도 40회 반복한다.
- 구조적 요약 계산을 손으로 채점한 표본 2개(프로젝트 표본, 워크북 예시)와 비교한다. `score-tables.json`이 없으면 이 시험은 건너뛴다.

## 흐름과 역할 나누기

| 단계                       | 누가 정하나                                                    | 화면        |
| -------------------------- | -------------------------------------------------------------- | ----------- |
| 반응영역(W/D/Dd)           | 프로그램: 그린 타원과 영역 다각형이 겹치는 정도(IoU)           | 검사 기록   |
| DQ, 결정인, 내용, 특수점수 | AI 제안(기본은 더미) → 임상심리사가 반응마다 확정              | 부호 검토   |
| 형태질, P, Z               | 프로그램이 표로 다시 확인. AI와 다르면 "규칙 불일치"           | 부호 검토   |
| 구조적 요약                | 프로그램만 계산(AI 사용 안 함). 임상심리사가 값을 고칠 수 있음 | 구조적 요약 |
| 보고서                     | AI 초안(가설 형태, 진단명 없음) → 임상심리사가 고쳐서 확정     | 보고서 작성 |

- 한꺼번에 수락하는 버튼은 두지 않는다. 반응마다 [수락] 또는 [고쳐서 확정]을 누른다.
- [검사 완료]를 누르면 기록이 잠긴다. 고치려면 [기록 고치기]를 눌러 '기록 중'으로 돌아간다. 이미 분석했으면 부호, 요약표, 보고서가 지워진다.
- AI를 쓰지 않으려면 [AI 없이 직접 입력]과 [점수 확정 (보고서 직접 작성)]을 누른다.
- AI 부호 제안은 검사 하나에 앞의 반응 30개까지만 받는다. 그 뒤의 반응은 직접 입력한다.
- AI에는 내담자 이름 칸을 보내지 않는다. 반응에 적힌 이름, 기관명, 연락처는 보내기 전에 가리지만 다 찾지는 못한다.
- AI 정확도 기록: 반응을 확정할 때마다 AI 초안과 확정 부호를 DB `ai_feedback`에 남긴다. 반응 글은 이름과 연락처를 가린 뒤 암호화해 함께 남긴다.
- 감사 기록: 누가 어떤 내담자 검사를 열람·수정·삭제·내려받았는지 `backend/data/audit/audit-날짜.jsonl`에 한 줄씩 남긴다(시각, 로그인 계정 또는 `anonymous`, IP, 동작, 주소, 검사 번호, 결과 코드). 이름·반응 같은 내용은 적지 않는다. 화면이 계속 부르는 상태 확인은 남기지 않고, 자동 저장은 같은 검사에 5분에 한 번만 남긴다. 보존 기간은 기본 730일(2년)이고(`INKSIGHT_AUDIT_RETENTION_DAYS`로 변경, 0이면 지우지 않음), 지난 날짜의 파일은 하루에 한 번 자동으로 지운다. 접속기록 보관 기준(1~2년 이상)은 기관 상황에 맞게 확인한다.

## 주요 API

| 메서드     | 경로                                                             | 설명                                                                                                              |
| ---------- | ---------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| GET        | `/api/exams?q=&state=&page=&size=`                               | 내담자 리스트                                                                                                     |
| POST       | `/api/exams`                                                     | 새 검사                                                                                                           |
| GET        | `/api/exams/suggest?q=&limit=`                                   | 내담자 코드·이름 추천어 |
| PATCH      | `/api/exams/{id}`                                                | 내담자 코드·이름·검사일 고치기 |
| DELETE     | `/api/exams/{id}`                                                | 검사를 휴지통으로 옮기기 |
| GET / POST / DELETE | `/api/trash`, `/api/trash/{id}/restore`, `/api/trash/{id}` | 휴지통 목록 / 되살리기 / 완전히 지우기. 30일이 지나면 자동으로 지운다 |
| GET        | `/api/record?examId=`                                            | 검사 기록 화면용 검사 읽기                                                                                        |
| GET        | `/api/analysis?examId=`                                          | 결과지 분석 화면용 검사 읽기                                                                                      |
| POST       | `/api/record`                                                    | 반응 전체 자동 저장(5초마다)                                                                                      |
| POST       | `/api/record/submit`                                             | 반응 전체 최종 저장(+ 기록 중이면 검사 완료)                                                                      |
| PATCH      | `/api/record/words`                                              | 대체 단어로 반응·질문 답변 바꾸기                                                                                 |
| POST       | `/api/exams/{id}/record/reopen`                                  | 검사 기록을 다시 고치기('기록 중'으로 돌아간다. 부호·요약표·보고서가 있으면 지운다) |
| GET        | `/api/exams/{id}/analysis/status`                                | AI 부호 제안 진행 상황 |
| POST       | `/api/exams/{id}/analysis?force=`                                | AI 부호 제안 받기                                                                                                 |
| GET        | `/api/ai-limit`                                                  | 하루 AI 횟수와 오늘 남은 횟수 |
| POST       | `/api/exams/{id}/analysis/manual`                                | AI 없이 부호 직접 입력 시작                                                                                   |
| PUT / POST | `/api/exams/{id}/responses/{rid}/code`, `/accept`, `/unconfirm`  | 부호 고치기·확정·확정 취소                                                                                        |
| POST       | `/api/exams/{id}/coding/confirm`, `/coding/reopen`               | 부호 확정(요약 계산) / 다시 고치기                                                                                |
| PUT / POST | `/api/exams/{id}/summary`, `/summary/reset`, `/summary/confirm?ai=`, `/summary/reopen` | 요약 값 고치기 / 고친 값을 계산값으로 되돌리기 / 점수 확정(보고서 초안. `ai=false`면 빈 보고서) / 다시 고치기                                                          |
| PUT / POST | `/api/exams/{id}/report`, `/report/confirm`, `/report/reopen`    | 보고서 저장 / 확정 / 다시 고치기                                                                                  |
| POST / GET | `/api/exams/{id}/report/judge`                                   | AI 초안 품질 평가(실제 AI면 유료) / 평가 이력. 아래 "보고서 평가" 참고 |
| GET        | `/api/exams/{id}/report.docx`                                    | Word 내려받기(어느 단계든. 아직 없는 부분은 "아직 작성되지 않음". [검사 완료]를 누르면 자동으로 저장)             |
| GET        | `/api/exams/{id}/report.hwpx`                                    | 한글(.hwpx) 내려받기. docx와 같은 구조. 파일은 AI 서버(`POST /report/hwpx`)가 만들어서 AI 서버가 켜져 있어야 한다 |

### 공지·문의·관리자

| 메서드              | 경로                                       | 누가       | 설명                                                                                                                                                                                |
| ------------------- | ------------------------------------------ | ---------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| GET                 | `/api/notices?page=&size=`                 | 누구나     | 공지 목록(중요도 1 긴급 → 4 참고, 같은 중요도는 최근 것부터)                                                                                                                        |
| GET                 | `/api/notices/latest`, `/api/notices/{id}` | 누구나     | 가장 최근에 쓴 공지 1개(없으면 204, 처음 화면 공지 띠) / 공지 하나                                                                                                                  |
| GET                 | `/api/account/me`                          | 누구나     | 임상심리사 로그인 상태(이메일, 소속 병원)                                                                                                                                           |
| POST                | `/api/account/signup`, `/login`, `/logout` | -          | 임상심리사 회원가입(이메일 인증을 켜면 메일의 링크를 눌러야 로그인된다. 이메일이 아이디, 비밀번호 영문+숫자 8자 이상, 소속 병원 선택, `agreeTerms`·`agreePrivacy` 동의 필수. 가입은 IP당 1시간에 10번) / 로그인 / 로그아웃                                                                               |
| POST                | `/api/account/password/reset`              | -          | 비밀번호 찾기: 가입한 이메일이면 재설정 링크(30분, 한 번만)를 메일로 보낸다. 링크를 누르기 전에는 비밀번호가 바뀌지 않는다(가입 여부와 상관없이 같은 답, 같은 이메일은 1분에 한 번·1시간에 5번, 같은 IP는 1시간에 10번) |
| POST                | `/api/account/password/reset/confirm`      | -          | 메일 링크의 token과 새 비밀번호로 비밀번호를 바꾼다                                                                                                                                 |
| POST                | `/api/account/password`                    | 임상심리사 | 비밀번호 변경(지금 비밀번호 확인)                                                                                                                                                   |
| PUT                 | `/api/account/work`                        | 임상심리사 | 소속 병원 변경(마이페이지). 비우면 소속 없음, 100자 이하. 다른 기기의 로그인은 끊지 않는다                                                                                          |
| DELETE              | `/api/account/withdraw`                    | 임상심리사 | 회원 탈퇴(비밀번호 확인). 검사와 검사 파일도 지운다 |
| GET                 | `/api/inquiries/options`                   | 누구나     | 문의 종류·관련 기능 목록                                                                                                                                                            |
| GET                 | `/api/hospitals?q=&limit=`                 | 누구나     | 소속 병원 찾기(지금은 임시 병원 100곳, `hospital/HospitalDirectory`를 외부 API로 바꿀 자리)                                                                                         |
| POST                | `/api/inquiries`                           | 누구나     | 문의 쓰기. 병원을 비우면 "익명". 이미지는 3장, 합쳐서 10MB까지                                                                                                                                                    |
| GET                 | `/api/auth/csrf`, `/me`, `/signup-open`    | 누구나     | CSRF 토큰 / 로그인 상태 / 첫 관리자 만들기가 열려 있는지(`open`), 가입 키가 필요한지(`keyRequired`)                                                                                                                            |
| POST                | `/api/auth/signup`, `/login`, `/logout`    | -          | 첫 관리자 만들기(관리자가 없을 때만, 서버는 가입 키 `adminKey` 필요) / 로그인 / 로그아웃                                                                                                                            |
| GET / PATCH         | `/api/admin/inquiries`, `/counts`          | 관리자     | 문의 목록 / 상태별 개수 / 상태 바꾸기(대기·처리 중·해결, 번호는 본문의 `id`)                                                                                                                            |
| DELETE              | `/api/admin/inquiries/{id}`                | 관리자     | 문의 삭제(첨부 이미지도 함께, 되살릴 수 없음). 접수 후 365일(`INKSIGHT_INQUIRY_RETENTION_DAYS`, 0이면 끔)이 지난 문의는 자동 삭제 |
| GET                 | `/api/admin/inquiries/images/{imageId}`    | 관리자     | 문의에 첨부한 이미지 보기 |
| POST / PUT / DELETE | `/api/admin/notices[/{id}]`                | 관리자     | 공지 쓰기·고치기·지우기                                                                                                                                                             |
| GET                 | `/api/admin/ai/accuracy`, `/changes`, `/feedback/export` | 관리자   | AI 정확도 통계 / 고친 내역 / 사용 기록 내려받기 |
| GET                 | `/api/admin/usage`, `/requests?status=&page=` | 관리자   | AI 사용량: 토큰, 추정 금액, 남은 금액 / 요청별 성공·실패(화면: `/admin/usage`). 부호화, 보고서, 보고서 평가를 집계 |
| GET                 | `/api/admin/usage/stream`                  | 관리자     | 사용량이 바뀔 때마다 보내는 신호(SSE) |
| PUT                 | `/api/admin/usage/budget`                  | 관리자     | 쓸 수 있는 총금액(달러, 이미 쓴 금액 포함) 고치기 |
| POST                | `/api/admin/users/password`                | 관리자     | 관리자 비밀번호 변경 |
| GET / POST          | `/api/admin/users`                         | 관리자     | 관리자 목록 / 관리자 추가                                                                                                                                                           |
| DELETE              | `/api/admin/users/{id}`                    | 관리자     | 다른 관리자 삭제(자기 계정과 검사가 있는 계정은 안 됨)                                                                                                                              |
| POST                | `/api/admin/users/logout/{loginId}/force`, `/logout/force/all` | 관리자 | 사용자 강제 로그아웃(한 명 / 자신을 뺀 전부) |
| POST / DELETE       | `/api/admin/users/guard/{loginId}`, `/guard` | 관리자 | 정한 시간 동안 새 로그인 막기 / 풀기(한 명 / 임상심리사 전부). 이미 로그인한 상태는 유지된다 |
| GET / POST          | `/api/reference/status`, `/api/admin/reference/reload` | 누구나 / 관리자 | 기준 자료가 있는지 보기 / 자료 다시 읽기 |
| GET                 | `/api/admin/audit?from=&to=&actor=&examId=&action=&page=` | 관리자 | 감사 기록 조회(화면: `/admin/audit`). 기간을 비우면 최근 7일 |

- 관리자 화면은 `http://localhost:3000/admin`. 관리자가 한 명도 없으면 로그인 화면에 [첫 관리자 만들기]가 보인다. `INKSIGHT_ADMIN_KEY`를 정했거나 실제 서버(`mysql`)이면 가입 키를 입력해야 한다. 그 뒤로는 로그인한 관리자만 다른 관리자를 추가한다.
- 로그인은 서버 세션(쿠키) 방식. 비밀번호는 bcrypt로 저장하고, 5번 틀리면 5분 동안 막는다.
- `/api/**`의 POST·PUT·PATCH·DELETE는 모두 CSRF 토큰이 필요하다. `GET /api/account/csrf` 응답의 `token`을 `X-XSRF-TOKEN` 헤더로 보낸다(프런트 `lib/api.js`가 알아서 붙인다). 없으면 403이다.
- 비밀번호 찾기 메일은 Amazon SES로 보낸다. 서버에서만 환경 변수 `INKSIGHT_SES_REGION`(서울은 `ap-northeast-2`)과 `MAIL_FROM`(SES에서 인증한 도메인의 주소)을 넣는다. 액세스 키나 메일 비밀번호는 넣지 않는다. 서버(EC2)에 붙은 역할에 `ses:SendEmail` 권한이 있어야 한다. 메일은 HTML과 일반 텍스트를 함께 보내고 보내는 이름은 `InkSight`다.
- SES 설정이 없으면: 개발용(local)은 재설정 링크를 서버 로그에만 남기고, 서버(mysql)에서는 "지금은 메일을 보낼 수 없습니다"로 알린다. 재설정 링크는 `INKSIGHT_FRONTEND_URL`(없으면 `cors-origins`의 첫 주소) 기준으로 만든다. 메일이 안 가도 기존 비밀번호는 그대로다.
- 임상심리사 계정은 관리자와 같은 `user` 표에 role `USER`로 들어간다(테이블 정의서의 USER/ADMIN). 검사 기능은 로그인해야 쓸 수 있고, **본인이 만든 검사만** 볼 수 있다(관리자도 같다). 남의 검사는 403, 없는 검사는 404, 숫자가 아닌 검사 번호는 400이다.

## 실제 AI 연결

- 부호 제안과 보고서는 Python AI 서버(`ai-server/`)가 맡고 서로 따로 켠다. 백엔드 값이 `dummy`이면 AI 서버를 부르지 않고 가짜 응답을 쓴다.

| 기능 | 백엔드 환경 변수(기본 `dummy`) | AI 서버 환경 변수 |
| --- | --- | --- |
| 부호 제안 | `INKSIGHT_AI_PROVIDER` | `AI_PROVIDER` |
| 보고서 초안 | `INKSIGHT_AI_REPORT_PROVIDER` | `AI_REPORT_PROVIDER` |
| 보고서 평가 | 없음. 요청하면 항상 AI 서버를 부른다 | `AI_JUDGE_PROVIDER` |

- API 키는 `ai-server/.env`의 `AI_API_KEY_OPENAI`·`AI_API_KEY_ANTHROPIC`(회사별)로만 넣는다. 파일이나 채팅에 적지 않는다.

### 보고서 초안

임상심리사가 점수를 확정하면 AI 서버가 구조적 요약표로 보고서 초안을 만든다. 임상심리사가 처음부터 쓰지 않고, 근거가 표시된 초안을 검토하고 고치게 하려는 기능이다. 코드 기본값은 보고서 프롬프트 **v16**, 모델 **`gpt-6.1-terra`**다.

```
확정한 요약표 → 해석 규칙을 5단계로 판정 → 최종 해석과 필수 근거 확정
  → LLM이 글로 작성 → 근거 값·본문 수치 검사 → 저장 → 임상심리사 검토·수정·확정
```

- **서버의 규칙 기반 해석 엔진이 해석 결과와 필수 근거를 결정하고, LLM은 이를 바탕으로 임상 보고서 초안을 구성한다.** 지식은 `ai-server/report_knowledge/control_v2.json`에서 읽는다. v16은 벡터 검색을 쓰지 않으므로 RAG 검색 기반이 아니다(검색은 v7~v11에서만 쓴다). v7~v11은 교재의 5단계 중 1단계만 규칙으로 판정해, 버려야 할 가설도 LLM에 전달했다. 전환 근거와 장단점은 [AI 서버 문서](ai-server/README.md) 14번에 있다.
- 지표를 하나씩 해석하지 않고 Adj D와 CDI, EA와 EB와 Lambda 같은 관계를 규칙으로 판정해 초기 가설을 유지, 제한, 폐기한다. 5단계 소견끼리의 관계는 아직 판정하지 않는다.
- 해석하는 영역은 **통제와 스트레스 내성** 하나다. 나머지 영역은 초안에 나오지 않는다.
- 응답의 근거가 요약표와 값이나 자료형이 다르거나, 필수 근거나 그 수치가 본문에서 빠졌거나, 본문 수치가 다르거나, 내부 필드명이 드러나면 저장하지 않는다. 문장의 뜻은 검사하지 않는다.
- LLM에는 필수 근거와 해석 결과만 보낸다. 내담자 이름과 반응 원문은 보내지 않는다.
- 초안은 임상심리사의 검토를 돕는 글이며 진단이 아니다.
- **실제 서버도 v16과 `gpt-6.1-terra`를 쓴다**(2026-12-31 AI 서버 시작 로그). v17 이후와 서버 조립 방식은 실험 후보이고 `develop`에 코드와 프롬프트가 없다. v21은 후속 실험의 기준 후보이고, v22는 비교 실험을 마친 뒤 채택하지 않았다.

프롬프트 설계와 개선 과정, 지표 간 관계 처리, 버전 구분은 [AI 서버 문서](ai-server/README.md)의 8번과 14번에 있다.

### 보고서 평가(LLM Judge v5)

`POST /api/exams/{id}/report/judge`를 부를 때만 **AI 원본 초안**을 평가해 이력으로 남긴다. 초안을 만들거나 고칠 때 자동으로 부르지 않으며, 아직 화면은 없다.

- v16 초안이 있는 `REPORT`·`COMPLETE` 검사만 평가할 수 있다.
- 평가가 실패해도 이력이 남으면 **HTTP 200에 `succeeded: false`**다. 200만 보고 성공으로 처리하면 안 된다. 200이 아니면 이력이 없다.
- 임상 점수와 문장 품질 점수는 따로 두고 합치지 않는다. 개발용 참고값이며 임상적 타당성을 뜻하지 않는다.
- 평가하는 동안 보고서나 요약표가 바뀌면 결과를 버리고 409를 돌려준다. 버린 평가의 토큰과 예상 비용은 서버 로그에만 남는다.

요청·응답 형식과 오류 코드는 [AI 서버 문서](ai-server/README.md)의 "API 명세"에 있다.

### 비용 없이 실행하기(fake)

AI 서버와 백엔드를 각각 다른 터미널에서 켠다(PowerShell). 여기서 넣은 값이 `ai-server/.env`보다 우선한다.

```powershell
cd ai-server
$env:AI_PROVIDER="fake"
$env:AI_REPORT_PROVIDER="fake"; $env:AI_REPORT_MODEL="fake-report"; $env:AI_JUDGE_PROVIDER="fake"
uvicorn app.main:app --port 8000
```

```powershell
cd backend
$env:INKSIGHT_AI_REPORT_PROVIDER="server"
$env:AI_SERVER_URL="http://localhost:8000"
./gradlew bootRun
```

- AI 서버 시작 로그에서 `보고서 API 준비: provider=fake`와 `보고서 평가 API 준비: provider=fake`를 확인한다.
- **`AI_REPORT_PROVIDER`를 비우면 보고서 생성이 OpenAI를 부른다(유료).** 이때 `AI_JUDGE_PROVIDER`도 비어 있으면 평가까지 유료다. `AI_PROVIDER=fake`는 보고서와 평가에 영향을 주지 않는다.
- `INKSIGHT_AI_REPORT_PROVIDER=dummy`로는 평가를 시험할 수 없다. 더미 초안은 v16이 아니라서 409가 나온다.

### 검사 상태

| 동작 | 상태 변화 | 보고서 |
| --- | --- | --- |
| 검사 완료(반응 1개 이상) | WRITING → EXAMINATION | - |
| AI 부호 제안 | EXAMINATION → ENCODING | - |
| AI 없이 부호 직접 입력 | EXAMINATION → ENCODING | - |
| AI 부호 제안 다시 받기(`force=true`) | ENCODING 이후 → ENCODING | 지운다 |
| 부호 확정(모든 반응을 확정해야 함) | ENCODING → SUMMARY | 남아 있으면 지운다 |
| 점수 확정, 초안 생성 성공 | SUMMARY → REPORT | 새로 만든다 |
| 점수 확정, 초안 생성 실패 | SUMMARY 그대로 | 만들지 않는다 |
| 점수 확정, 보고서 직접 작성 | SUMMARY → REPORT | 빈 보고서로 시작한다 |
| 보고서 저장 | REPORT 그대로 | 글만 바꾼다 |
| 보고서 확정 | REPORT → COMPLETE | 확정 표시 |
| 보고서 다시 고치기 | COMPLETE → REPORT | 확정 취소 |
| 점수 다시 고치기 | REPORT·COMPLETE → SUMMARY | 지운다 |
| 부호 다시 고치기 | SUMMARY 이후 → ENCODING | 확정만 취소하고, 부호를 다시 확정할 때 지운다 |
| 기록 고치기 | EXAMINATION 이후 → WRITING | 있으면 지운다 |
| 보고서 평가 | 바뀌지 않음 | 바꾸지 않는다 |

보고서를 지우면 그 보고서의 평가 이력도 함께 지워진다.

### 보고서 저장과 암호화

- 보고서는 검사당 한 행으로 `exam_report`에, 평가는 할 때마다 새 행으로 `exam_report_judge`에 저장한다. 검사를 지우거나 회원이 탈퇴하면 함께 지워진다.
- 보고서 저장과 확정은 각각 트랜잭션 안에서 해당 검사의 DB 행에 비관적 쓰기 잠금을 건 뒤 상태를 확인한다. 같은 검사에서 저장이 먼저 성공하면 새 글로 확정한다. 확정이 먼저 성공하면 뒤따른 저장 요청에는 HTTP 409를 돌려주고 확정한 글과 `COMPLETE` 상태를 유지한다.
- AI 초안, 고친 글, 근거 값, 평가한 글, 평가 상세 결과, 오류 문구는 암호화한다. 점수, 상태, 모델, 버전, 토큰, 비용, 평가한 글의 SHA-256은 평문이다.
- 요약표 수정 중에는 DB `exam_summary`를, 보고서를 만든 뒤에는 그때 확정한 검사 JSON의 요약표를 쓴다.

### 예전 JSON 보고서 옮기기

예전에 검사 JSON에 저장한 보고서는 서버가 켜질 때 **포트를 열기 전에** DB로 옮긴다. 따로 실행할 것은 없다.

1. 처음 켤 때 DB로 옮기고, JSON 원본은 지우지 않고 옮겼다는 표시(해시)만 남긴다.
2. 다음에 켤 때 DB에 보고서가 있으면 JSON 원본을 지운다. 없으면 원본에서 다시 옮긴다.
3. 그사이 보고서를 고치면 원본도 마지막 저장본으로 바뀌고, 지우면 원본도 지워진다.

- 한 검사를 옮기지 못해도 서버는 켜진다. 그 검사의 파일은 그대로 두고, 보고서를 잃을 수 있는 저장은 409로 막는다. 서버 로그의 `Legacy report`에 검사 번호가 남는다.
- DB와 JSON의 내용이 다르면 둘 다 남기고 저장을 막는다. 어느 쪽이 맞는지 사람이 정해야 한다.
- 올리기 전에 `backend/data`를 복사해 둔다. 예전 JSON을 나중에 손으로 다시 넣으면 지운 보고서도 다시 옮겨진다.

### 보고서 화면의 저장 정책

- 보고서는 자동 저장하지 않는다. [임시 저장]을 눌러야 서버에 반영되고, 저장하지 않은 채 확정하면 먼저 저장한다.
- 다른 탭에서 보고서가 먼저 바뀌었으면 덮어쓰지 않고 409로 막는다.
- 400, 401, 403, 404, 405, 409, 415는 저장되지 않은 것으로 본다. 그 밖의 오류는 저장됐는지 알 수 없는 상태로 두고 서버 상태를 확인한다.
- AI 초안 복원은 화면의 글만 바꾸므로 따로 저장해야 한다.
- 보고서 화면에서 로그인이 만료되면 로그인 화면으로 넘기지 않고 오류를 보여 준다.
- 초안은 DB의 최신 요약표로 만든다. DB에 요약표가 없으면 AI를 부르지 않고 404를 돌려준다.

### 검증 결과(2026-12-31, develop `05020f6`과 같은 코드)

| 대상 | 결과 |
| --- | --- |
| Spring 백엔드 전체(H2) | 통과 |
| 화면 | vitest 90개, node 시험 52개 통과. 린트와 빌드 통과 |
| Python AI 서버 전체 | 4,764개 통과 |

GitHub Actions가 돌린 결과이고 유료 API는 부르지 않았다. MySQL까지 넣은 백엔드 전체 시험(880개)과 실제 프로세스 E2E는 2026-12-24 develop `2a273f9`에서 마지막으로 돌렸고, 그 뒤에는 다시 돌리지 않았다. 과거 결과는 아래 검증 이력 문서에 있다. 테스트 통과는 보고서의 임상적 품질을 뜻하지 않는다.

실제 `gpt-6.1-terra` 호출은 2026-12-23에 합성 사례 4개로 확인했다. 비용은 코드의 단가로 계산한 추정값이다.

| 호출 | 횟수 | 1회 비용(USD) |
| --- | ---: | --- |
| 보고서 v16 | 4 | 0.0011 ~ 0.0035 |
| Judge v5 | 5 | 0.0137 ~ 0.0271 |

이 표는 그날의 일부 기록이다. 개발 기간 전체(12-28 14:25까지)의 유료 API 요청은 704회, 계산 비용은 $7.5559다(실제 청구액은 미확인). 상세 집계는 [사용량과 테스트 이력](tests/report-usage-history.md)에 있다.

### 알려진 제한

**보고서와 평가**
- 지식의 임상 검토가 끝나지 않았다. 해석 영역도 하나뿐이다.
- 연령을 입력받지 않아 해석 규칙 26개 중 연령 규준이 필요한 10개는 적용하지 않는다.
- 필수 해석을 글에서 빠뜨렸거나 뜻을 바꿔 썼는지는 프로그램이 잡지 못한다. 수치와 근거, 내부 정보 노출만 검사한다.
- 소견을 서로 잇는 일은 LLM에 맡기므로 글에서 소견이 나열되거나 연결이 약할 수 있다.
- 시간 초과나 호출 오류로 끝난 평가는 비용이 비어 있다. 실제로는 청구됐을 수 있으니 OpenAI 콘솔에서 확인한다.

**저장**
- 보고서 생성·평가의 중복 차단과 검사 파일 잠금은 서버가 한 대일 때만 맞다.
- 커밋 직전에 강제 종료되면 검사 JSON의 요약표가 DB보다 앞설 수 있다. 같은 작업을 다시 하면 맞춰진다.

**화면**
- 저장하지 않은 글이 있으면 다른 화면으로 옮기거나 창을 닫을 때 경고한다. 강제 종료 때는 보호하지 못한다.
- 저장 요청에 응답이 없으면 편집 잠금이 풀리지 않는다.
- Firefox와 Safari에서는 확인하지 않았다.

### 상세 문서

- [AI 서버와 보고서 AI](ai-server/README.md)
- [프롬프트 변경 이력](ai-server/prompts/CHANGELOG.md)
- [보고서 검증 이력](tests/report-verification-history.md)
- [보고서 AI 사용량과 테스트 이력](tests/report-usage-history.md)
- [보고서 프런트엔드 회귀 테스트](tests/report-frontend/README.md)와 [검증 이력](tests/report-frontend/VERIFICATION_HISTORY.md)
- [요약표 연동 E2E 테스트](tests/report-summary-e2e/README.md)
