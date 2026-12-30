param(
    [Parameter(Mandatory)]
    [ValidateSet('Local', 'AI')]
    [string]$Mode,
    [switch]$CheckOnly
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $root 'backend'
$frontend = Join-Path $root 'frontend'
$ai = Join-Path $root 'ai-server'
$logs = Join-Path $backend 'build\windows-run'
$started = @()
$backendProcess = $null

function Test-LocalPort([int]$Port) {
    $socket = New-Object Net.Sockets.TcpClient
    try {
        $connection = $socket.ConnectAsync('127.0.0.1', $Port)
        return ($connection.Wait(300) -and $socket.Connected)
    } catch {
        return $false
    } finally {
        $socket.Dispose()
    }
}

function Start-ServiceProcess([string]$Name, [string]$Directory, [string]$Command) {
    return Start-Process -FilePath $env:ComSpec -ArgumentList "/d /c $Command" `
        -WorkingDirectory $Directory -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $logs "$Name.log") `
        -RedirectStandardError (Join-Path $logs "$Name.error.log")
}

function Wait-Service([string]$Name, [string]$Url, [Diagnostics.Process]$Process) {
    $deadline = (Get-Date).AddMinutes(10)
    do {
        if ($Process.HasExited) { throw "$Name stopped. See $logs\$Name.error.log and $logs\$Name.log." }
        try {
            $response = Invoke-WebRequest -UseBasicParsing -Uri $Url -TimeoutSec 2
            if ($response.StatusCode -eq 200) { return }
        } catch {
            Start-Sleep -Seconds 1
        }
    } while ((Get-Date) -lt $deadline)
    throw "$Name did not become ready. See $logs."
}

# Send Ctrl+C to the hidden console of the backend so that it closes the database before it exits.
function Stop-Backend([Diagnostics.Process]$Process) {
    $console = Add-Type -PassThru -Namespace InkSight -Name Console -MemberDefinition @'
[DllImport("kernel32.dll")] public static extern bool FreeConsole();
[DllImport("kernel32.dll")] public static extern bool AttachConsole(uint processId);
[DllImport("kernel32.dll")] public static extern bool SetConsoleCtrlHandler(IntPtr handler, bool add);
[DllImport("kernel32.dll")] public static extern bool GenerateConsoleCtrlEvent(uint ctrlEvent, uint groupId);
'@
    $console::SetConsoleCtrlHandler([IntPtr]::Zero, $true) | Out-Null
    $console::FreeConsole() | Out-Null
    if ($console::AttachConsole($Process.Id)) {
        $console::GenerateConsoleCtrlEvent(0, 0) | Out-Null
        $Process.WaitForExit(20000) | Out-Null
        $console::FreeConsole() | Out-Null
    }
    $console::AttachConsole([uint32]::MaxValue) | Out-Null
}

try {
    $rootEnv = Join-Path $root '.env'
    if (Test-Path -LiteralPath $rootEnv) {
        foreach ($line in Get-Content -LiteralPath $rootEnv -Encoding UTF8) {
            if ($line -match '^\s*([A-Z_][A-Z0-9_]*)\s*=\s*(.*?)\s*$') {
                $name = $Matches[1]
                $value = $Matches[2]
                if ($value -match '^"(.*)"(?:\s+#.*)?$' -or $value -match "^'(.*)'(?:\s+#.*)?$") {
                    $value = $Matches[1]
                } else {
                    $value = $value -replace '\s+#.*$', ''
                }
                if ($value) { [Environment]::SetEnvironmentVariable($name, $value, 'Process') }
            }
        }
    }

    $provider = 'dummy'
    if ($Mode -eq 'AI') { $provider = 'server' }
    $env:INKSIGHT_AI_PROVIDER = $provider
    $env:INKSIGHT_AI_REPORT_PROVIDER = $provider

    if (!$env:JAVA_HOME -and !(Get-Command java.exe -ErrorAction SilentlyContinue)) {
        $knownJdk = Join-Path $env:USERPROFILE '.jdks\temurin-21.0.12.1'
        if (!(Test-Path -LiteralPath (Join-Path $knownJdk 'bin\java.exe'))) {
            throw 'Install JDK 21 or set JAVA_HOME.'
        }
        $env:JAVA_HOME = $knownJdk
    }
    if ($env:JAVA_HOME -and !(Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        throw 'JAVA_HOME does not point to a JDK.'
    }
    if (!(Get-Command npm.cmd -ErrorAction SilentlyContinue)) { throw 'Install Node.js 20 or newer.' }
    if (!(Test-Path -LiteralPath (Join-Path $root 'private-data\score-tables.json'))) {
        Write-Host '[Notice] private-data is missing. Location, form quality and special index checks are limited.' -ForegroundColor Yellow
    }

    if ($Mode -eq 'AI') {
        $env:PYTHONUTF8 = '1'
        $dotenv = Join-Path $ai '.env'
        if (!(Test-Path -LiteralPath $dotenv)) {
            throw 'Copy ai-server/.env.example to ai-server/.env and configure real providers and API keys.'
        }
        $python = Join-Path $ai '.venv\Scripts\python.exe'
        if (!(Test-Path -LiteralPath $python)) {
            if (Get-Command py.exe -ErrorAction SilentlyContinue) {
                & py.exe -3.12 -m venv (Join-Path $ai '.venv')
            } elseif (Get-Command python.exe -ErrorAction SilentlyContinue) {
                & python.exe -m venv (Join-Path $ai '.venv')
            } else {
                throw 'Install Python 3.12.'
            }
            if ($LASTEXITCODE -ne 0) { throw 'Could not create ai-server/.venv.' }
        }
        if (!$CheckOnly) {
            & $python -m pip install -q --disable-pip-version-check -r (Join-Path $ai 'requirements.txt')
            if ($LASTEXITCODE -ne 0) { throw 'Could not install AI server dependencies.' }
        }
        Push-Location -LiteralPath $ai
        try {
            $token = & $python -c "from dotenv import dotenv_values; print(dotenv_values('.env').get('AI_SERVER_TOKEN') or '')"
            if ($LASTEXITCODE -ne 0) { throw 'Could not read ai-server/.env.' }
            if (!$env:AI_SERVER_TOKEN -and $token) { $env:AI_SERVER_TOKEN = $token }
            $validateAi = @'
from app.config import load_settings
from app.llm import make_client
from app.report import make_report_client, report_settings

coding = load_settings()
report = report_settings()
if coding.provider == "fake" or report.provider == "fake":
    raise SystemExit("Set real providers for coding and reports in ai-server/.env.")
make_client(coding)
make_report_client(report)
'@
            $validateAi | & $python -
            if ($LASTEXITCODE -ne 0) { throw 'Review the AI providers and API keys in ai-server/.env.' }
        } finally {
            Pop-Location
        }
        $env:AI_SERVER_URL = 'http://127.0.0.1:8000'
    }

    if ($CheckOnly) {
        Write-Host "Configuration is ready for $Mode mode."
        exit 0
    }

    $ports = @(8080, 3000)
    if ($Mode -eq 'AI') { $ports += 8000 }
    foreach ($port in $ports) {
        if (Test-LocalPort $port) { throw "Port $port is occupied. Close the previous launcher or server before switching modes." }
    }

    if (!(Test-Path -LiteralPath (Join-Path $frontend '.env.local'))) {
        Copy-Item -LiteralPath (Join-Path $frontend '.env.example') -Destination (Join-Path $frontend '.env.local')
    }
    if (!(Test-Path -LiteralPath (Join-Path $frontend 'node_modules\.bin\next.cmd'))) {
        Push-Location -LiteralPath $frontend
        try {
            & npm.cmd install
            if ($LASTEXITCODE -ne 0) { throw 'Could not install front-end dependencies.' }
        } finally {
            Pop-Location
        }
    }

    New-Item -ItemType Directory -Force -Path $logs | Out-Null
    Write-Host "Starting InkSight ($Mode). Logs: $logs"
    $env:JAVA_TOOL_OPTIONS = "$env:JAVA_TOOL_OPTIONS -Djavax.net.ssl.trustStoreType=Windows-ROOT".Trim()
    if ($Mode -eq 'AI') {
        $aiProcess = Start-ServiceProcess 'ai' $ai '.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000'
        $started += $aiProcess
        Wait-Service 'ai' 'http://127.0.0.1:8000/health' $aiProcess
    }
    # Gradle bootRun kills the backend on Ctrl+C, so build the jar and run it with java directly.
    Push-Location -LiteralPath $backend
    try {
        & .\gradlew.bat --no-daemon -q bootJar
        if ($LASTEXITCODE -ne 0) { throw 'Could not build the backend.' }
    } finally {
        Pop-Location
    }
    Copy-Item -Path (Join-Path $backend 'build\libs\inksight-*.jar') -Exclude '*-plain.jar' -Destination (Join-Path $logs 'backend.jar')
    if ($env:JAVA_HOME) { $env:Path = "$env:JAVA_HOME\bin;$env:Path" }
    $backendProcess = Start-ServiceProcess 'backend' $backend 'java.exe -jar build\windows-run\backend.jar'
    $started += $backendProcess
    Wait-Service 'backend' 'http://localhost:8080/api/account/me' $backendProcess
    $frontendProcess = Start-ServiceProcess 'frontend' $frontend 'npm.cmd run dev -- --port 3000'
    $started += $frontendProcess
    Wait-Service 'frontend' 'http://localhost:3000/login' $frontendProcess

    Write-Host 'InkSight is ready at http://localhost:3000. Press Ctrl+C to stop.'
    Start-Process 'http://localhost:3000'
    while ($true) {
        if ($started | Where-Object { $_.HasExited }) { throw "A service stopped. See $logs." }
        Start-Sleep -Seconds 1
    }
} catch {
    Write-Host "[Error] $_" -ForegroundColor Red
    exit 1
} finally {
    if ($backendProcess -and !$backendProcess.HasExited) { Stop-Backend $backendProcess }
    foreach ($process in $started) {
        if (!$process.HasExited) { & taskkill.exe /PID $process.Id /T /F 2>$null | Out-Null }
    }
}
