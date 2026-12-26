#!/bin/zsh
# 백엔드(8080) + 프런트엔드(3000) + AI 서버(8000)를 한 터미널에서 함께 켠다. Ctrl+C 한 번이면 모두 꺼진다.
# 사용: ./dev.sh        (처음 한 번: chmod +x dev.sh)
#       ./dev.sh stop   (이전에 켠 서버가 남아 포트 오류가 날 때 정리)
# - 프런트엔드(next dev)와 AI 서버(uvicorn --reload)는 코드를 고치면 저절로 다시 읽는다.
# - 백엔드는 spring-boot-devtools가 있어서, IDE에서 다시 빌드(Cmd+F9)하면 저절로 다시 시작한다.
# - DB는 기본 H2 파일 DB다(SPRING_PROFILES_ACTIVE=local이면 내 PC의 MySQL, mysql이면 서버 MySQL). 백엔드는 INKSIGHT_AI_OCR_PROVIDER=server로 고정해 켠다(셸에 남은 옛 값은 무시한다).
cd "${0:A:h}" || exit 1

# 포트를 "듣고 있는(LISTEN)" 프로세스만 센다. -sTCP:LISTEN 없이 찾으면 그 포트로 접속했던 브라우저의 닫힌 연결까지 잡혀서,
# 아무것도 켜져 있지 않은데도 "이미 쓰고 있다"고 나온다.
PORTS="8080 3000 8000"
listeners() { lsof -ti :"$1" -sTCP:LISTEN 2>/dev/null; }

# 이 스크립트가 켠 서버를 끈다. 먼저 정상 종료를 요청하고, 5초 안에 안 꺼지면 강제로 끈다.
free_ports() {
  local p pids i
  for p in $PORTS; do
    pids=$(listeners "$p")
    [ -n "$pids" ] && kill $pids 2>/dev/null
  done
  for i in 1 2 3 4 5 6 7 8 9 10; do
    local busy=""
    for p in $PORTS; do [ -n "$(listeners "$p")" ] && busy=1; done
    [ -z "$busy" ] && return 0
    sleep 0.5
  done
  for p in $PORTS; do
    pids=$(listeners "$p")
    [ -n "$pids" ] && kill -9 $pids 2>/dev/null
  done
}

# ./dev.sh stop : 이전에 켠 서버가 남아 있을 때(터미널을 그냥 닫았을 때 등) 8080·3000·8000을 정리한다.
if [ "$1" = "stop" ]; then
  for p in $PORTS; do
    for pid in $(listeners "$p"); do echo "포트 $p: $(ps -o comm= -p "$pid" | xargs basename 2>/dev/null) (pid $pid)를 끕니다"; done
  done
  free_ports
  echo "정리했습니다."
  exit 0
fi

for p in $PORTS; do
  if [ -n "$(listeners "$p")" ]; then
    echo "[오류] 포트 $p를 이미 쓰고 있습니다(pid $(listeners "$p" | tr '\n' ' ')). './dev.sh stop'으로 정리한 뒤 다시 실행해 주세요."
    exit 1
  fi
done

[ -x ai-server/.venv/bin/pip ] || python3 -m venv ai-server/.venv || exit 1
# 켤 때마다 확인한다. 이미 있는 패키지는 건너뛰므로(인터넷도 안 쓴다) requirements.txt에 새로 추가된 것만 설치된다.
echo "[준비] AI 서버 패키지를 확인합니다(처음이거나 새 패키지가 있으면 설치합니다)..."
ai-server/.venv/bin/pip install -q --disable-pip-version-check -r ai-server/requirements.txt || { echo "[오류] AI 서버 패키지를 설치하지 못했습니다. 위 메시지와 인터넷 연결을 확인해 주세요."; exit 1; }
[ -d frontend/node_modules ] || { echo "[준비] 프런트엔드 패키지를 설치합니다(처음 한 번)..."; (cd frontend && npm install) || exit 1; }
[ -f frontend/.env.local ] || [ ! -f frontend/.env.example ] || cp frontend/.env.example frontend/.env.local

# 루트 .env가 있으면 읽어서 백엔드에 넘긴다(.env.example 참고). 값이 빈 줄은 건너뛰어 기본값이 그대로 쓰이게 한다.
if [ -f .env ]; then
  while IFS='=' read -r k v; do
    case "$k" in ''|\#*) continue ;; esac
    [ -n "$v" ] && export "$k=$v"
  done < .env
fi

# 기본은 H2 파일 DB라 따로 켤 것이 없다. MySQL을 쓰려면 SPRING_PROFILES_ACTIVE=local(내 PC) 또는 mysql(서버)과 .env(DB_USERNAME, DB_PASSWORD)가 필요하다.
if [ "$SPRING_PROFILES_ACTIVE" = "mysql" ] || [ "$SPRING_PROFILES_ACTIVE" = "local" ]; then
  [ -f .env ] || { echo "[오류] .env가 없습니다. .env.example을 복사해 DB_PASSWORD를 채워 주세요."; exit 1; }
  nc -z localhost 3306 2>/dev/null || { echo "[오류] MySQL(3306)에 연결할 수 없습니다. MySQL을 켜 주세요."; exit 1; }
fi

# AI 서버는 AI_PROVIDER가 없으면 시작하지 않는다. 설정 파일 없이 개발할 때만 가짜 AI를 명시해서 켠다.
if [ -z "$AI_PROVIDER" ] && [ ! -f ai-server/.env ]; then
  export AI_PROVIDER=fake
  echo "[알림] ai-server/.env가 없어 가짜 AI(fake)로 켭니다. 부호 제안은 실제 값이 아닙니다."
fi

# 각 줄 앞에 이름을 붙여 한 화면에서 구분한다
tag() { awk -v t="$1" '{ print "[" t "] " $0; fflush() }'; }

# 끌 때: 백엔드는 Gradle 데몬이 띄운 별도 프로세스라 kill 0(같은 그룹)으로는 안 꺼질 수 있어, 포트를 잡은 서버를 직접 끈 뒤 나머지를 정리한다.
trap 'trap - INT TERM EXIT; echo; echo "모두 끕니다..."; free_ports; kill 0' INT TERM EXIT

(cd ai-server && .venv/bin/uvicorn app.main:app --host 127.0.0.1 --port 8000 --reload 2>&1 | tag ai) &
# 사진 읽기는 AI 서버(server)로 고정한다. 터미널에 옛 값(INKSIGHT_AI_OCR_PROVIDER=claude)이 남아 있어도 덮어쓴다.
(cd backend && INKSIGHT_AI_OCR_PROVIDER=server sh gradlew bootRun 2>&1 | tag backend) &
(cd frontend && npm run dev 2>&1 | tag front) &

echo "실행 중: 화면 http://localhost:3000 · 백엔드 :8080 · AI 서버 :8000 (끄기: Ctrl+C)"
wait
