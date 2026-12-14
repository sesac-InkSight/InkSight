#!/bin/zsh
# 백엔드(8080) + 프런트엔드(3000) + AI 서버(8000)를 한 터미널에서 함께 켠다. Ctrl+C 한 번이면 모두 꺼진다.
# 사용: ./dev.sh        (처음 한 번: chmod +x dev.sh)
# - 프런트엔드(next dev)와 AI 서버(uvicorn --reload)는 코드를 고치면 저절로 다시 읽는다.
# - 백엔드는 spring-boot-devtools가 있어서, IDE에서 다시 빌드(Cmd+F9)하면 저절로 다시 시작한다.
# - DB는 기본 H2 파일 DB다(SPRING_PROFILES_ACTIVE=mysql이면 내 PC의 MySQL). 백엔드는 INKSIGHT_AI_OCR_PROVIDER=server로 켠다(바꾸려면 앞에 환경 변수를 붙인다).
cd "${0:A:h}" || exit 1

for p in 8080 3000 8000; do
  lsof -ti :$p >/dev/null 2>&1 && { echo "[오류] 포트 $p를 이미 쓰고 있습니다. 먼저 끄고 다시 실행해 주세요."; exit 1; }
done

if [ ! -d ai-server/.venv ]; then
  echo "[준비] AI 서버 패키지를 설치합니다(처음 한 번)..."
  python3 -m venv ai-server/.venv && ai-server/.venv/bin/pip install -q -r ai-server/requirements.txt || exit 1
fi
[ -d frontend/node_modules ] || { echo "[준비] 프런트엔드 패키지를 설치합니다(처음 한 번)..."; (cd frontend && npm install) || exit 1; }
[ -f frontend/.env.local ] || [ ! -f frontend/.env.example ] || cp frontend/.env.example frontend/.env.local

# 기본은 H2 파일 DB라 따로 켤 것이 없다. MySQL을 쓰려면 SPRING_PROFILES_ACTIVE=mysql과 .env(DB_USERNAME, DB_PASSWORD)가 필요하다.
if [ "$SPRING_PROFILES_ACTIVE" = "mysql" ]; then
  [ -f .env ] || { echo "[오류] .env가 없습니다. .env.example을 복사해 DB_PASSWORD를 채워 주세요."; exit 1; }
  nc -z localhost 3306 2>/dev/null || { echo "[오류] MySQL(3306)에 연결할 수 없습니다. MySQL을 켜 주세요."; exit 1; }
fi

# 각 줄 앞에 이름을 붙여 한 화면에서 구분한다
tag() { awk -v t="$1" '{ print "[" t "] " $0; fflush() }'; }

trap 'trap - INT TERM EXIT; echo; echo "모두 끕니다..."; kill 0' INT TERM EXIT

(cd ai-server && .venv/bin/uvicorn app.main:app --port 8000 --reload 2>&1 | tag ai) &
(cd backend && INKSIGHT_AI_OCR_PROVIDER=${INKSIGHT_AI_OCR_PROVIDER:-server} sh gradlew bootRun 2>&1 | tag backend) &
(cd frontend && npm run dev 2>&1 | tag front) &

echo "실행 중: 화면 http://localhost:3000 · 백엔드 :8080 · AI 서버 :8000 (끄기: Ctrl+C)"
wait
