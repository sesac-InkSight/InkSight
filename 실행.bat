@echo off
chcp 65001 >nul
setlocal
title 로르샤흐 서비스 실행
cd /d "%~dp0"

echo ============================================
echo   로르샤흐 검사 결과지 작성 서비스 실행
echo ============================================
echo.

rem ---- 1. 필요한 프로그램 확인 ----
if not defined JAVA_HOME (
  if exist "%USERPROFILE%\.jdks\temurin-21.0.12.1\bin\java.exe" set "JAVA_HOME=%USERPROFILE%\.jdks\temurin-21.0.12.1"
)
if not defined JAVA_HOME (
  where java >nul 2>nul || (
    echo [오류] Java를 찾지 못했습니다. JDK 21을 설치하거나 JAVA_HOME을 설정해 주세요.
    pause
    exit /b 1
  )
)
where npm >nul 2>nul || (
  echo [오류] Node.js를 찾지 못했습니다. Node.js 20 이상을 설치해 주세요.
  pause
  exit /b 1
)
if not exist "private-data\score-tables.json" (
  echo [안내] private-data 폴더에 기준 자료가 없습니다. 영역 판정, 형태질 확인, 특수지표 계산이 빠집니다.
  echo.
)

rem ---- 2. DB: Docker MySQL ----
where docker >nul 2>nul || (
  echo [오류] Docker를 찾지 못했습니다. Docker Desktop을 설치하고 켠 뒤 다시 실행해 주세요.
  echo        설치: https://www.docker.com/products/docker-desktop/  ^(Windows는 WSL 2가 필요합니다^)
  pause
  exit /b 1
)
if not exist ".env" (
  echo [안내] 처음 실행이라 .env를 만들고 DB 비밀번호를 무작위로 채웁니다. .env는 git에 올리지 않습니다.
  powershell -NoProfile -Command "$r={-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 24 | ForEach-Object {[char]$_})}; $l=(Get-Content -Encoding UTF8 '.env.example') -replace '^DB_PASSWORD=$',('DB_PASSWORD='+(& $r)) -replace '^DB_ROOT_PASSWORD=$',('DB_ROOT_PASSWORD='+(& $r)); [IO.File]::WriteAllLines((Join-Path (Get-Location) '.env'), $l)"
)
echo [DB] MySQL 컨테이너를 켭니다. 처음에는 내려받느라 몇 분 걸릴 수 있습니다.
docker compose up -d --wait || (
  echo [오류] MySQL을 켜지 못했습니다. Docker Desktop이 켜져 있는지 확인한 뒤 다시 실행해 주세요.
  pause
  exit /b 1
)

:backend
rem ---- 3. 백엔드 ----
curl -s -o nul http://localhost:8080/api/reference/status && (
  echo [안내] 백엔드가 이미 켜져 있습니다.
  goto frontend
)
echo [1/3] 백엔드를 켭니다. 새 창이 열립니다. 처음에는 몇 분 걸릴 수 있습니다.
rem Gradle 내려받기 인증서 오류(PKIX)를 막으려고 Windows 인증서 저장소를 쓴다
start "백엔드 8080 - 닫으면 서버가 꺼집니다" /d "%~dp0backend" cmd /k "set JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT&& .\gradlew.bat bootRun"

:frontend
rem ---- 4. 프런트엔드 ----
curl -s -o nul http://localhost:3000 && (
  echo [안내] 프런트엔드가 이미 켜져 있습니다.
  goto wait
)
if not exist "frontend\.env.local" copy "frontend\.env.example" "frontend\.env.local" >nul
if not exist "frontend\node_modules" (
  echo [2/3] 처음 실행이라 프런트엔드 패키지를 설치합니다...
  pushd frontend
  call npm install
  popd
)
echo [2/3] 프런트엔드를 켭니다. 새 창이 열립니다.
start "프런트엔드 3000 - 닫으면 화면이 꺼집니다" /d "%~dp0frontend" cmd /k "npm run dev"

:wait
echo [3/3] 서버가 준비될 때까지 기다립니다...
set /a tries=0
:loop
set /a tries+=1
rem 처음 실행할 때는 Gradle, 라이브러리, JDK를 내려받느라 오래 걸릴 수 있어 10분까지 기다린다
if %tries% gtr 300 (
  echo [오류] 10분이 지나도 서버가 켜지지 않았습니다. 백엔드, 프런트엔드 창의 메시지를 확인해 주세요.
  pause
  exit /b 1
)
ping -n 3 127.0.0.1 >nul
curl -s -o nul http://localhost:8080/api/reference/status || goto loop
curl -s -o nul http://localhost:3000 || goto loop

echo.
echo 준비되었습니다. 브라우저에서 http://localhost:3000 을 엽니다.
start "" http://localhost:3000
echo.
echo 끝낼 때는 '백엔드', '프런트엔드' 두 창을 닫으세요.
ping -n 6 127.0.0.1 >nul
endlocal
