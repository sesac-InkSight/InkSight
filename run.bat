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

rem ---- 2. AI 서버 파이썬 패키지 ----
rem 이미 있는 패키지는 건너뛰므로 requirements.txt에 새로 추가된 것만 설치된다. AI 서버는 따로 켠다.
rem requirements.txt의 한글 주석을 cp949로 읽다 실패하지 않게 UTF-8로 고정한다
set "PYTHONUTF8=1"
if not exist "ai-server\.venv\Scripts\python.exe" (
  where python >nul 2>nul && python -m venv ai-server\.venv
)
if exist "ai-server\.venv\Scripts\python.exe" (
  echo [준비] AI 서버 패키지를 확인합니다...
  "ai-server\.venv\Scripts\python.exe" -m pip install -q --disable-pip-version-check -r "ai-server\requirements.txt" || echo [경고] AI 서버 패키지를 설치하지 못했습니다. 백엔드와 화면은 그대로 켭니다.
) else (
  echo [안내] Python을 찾지 못해 AI 서버 패키지를 설치하지 못했습니다. Python 3.12를 설치해 주세요.
)
echo.

:backend
rem ---- 3. 백엔드 ----
rem 루트 .env가 있으면 읽어서 백엔드에 넘긴다(dev.sh와 같이 #로 시작하는 줄과 빈 값은 건너뛴다)
if exist ".env" for /f "usebackq eol=# tokens=1* delims==" %%k in (".env") do if not "%%l"=="" set "%%k=%%l"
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
