# ─────────────────────────────────────────────────────────────────
# run-demo-mcp-servers.ps1 — Start the demo MCP servers
# ─────────────────────────────────────────────────────────────────
# Two MCP servers, one tool each: the LEI registry (registry.lei) on
# http://127.0.0.1:3101/mcp and the SSI database (ssi.lookup) on
# http://127.0.0.1:3102/mcp. Start them before the pipeline with the demo
# config:
#   .\scripts\run-demo-mcp-servers.ps1
#   .\scripts\run.ps1 -Config pipeline-demo-mcp.yaml   (second terminal)
#
# Build first (run.ps1 does, or: mvn install -DskipTests).
# ─────────────────────────────────────────────────────────────────

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot

# mcp-vertx 0.3.0 is compiled for release 27
$java27 = "$env:USERPROFILE\.jdks\openjdk-27"
if (Test-Path $java27) {
    $env:JAVA_HOME = $java27
    $env:PATH = "$java27\bin;" + $env:PATH
}

foreach ($port in @(3101, 3102)) {
    $conn = Get-NetTCPConnection -LocalPort $port -ErrorAction SilentlyContinue
    if ($conn) {
        $conn | Select-Object -ExpandProperty OwningProcess -Unique | ForEach-Object {
            Stop-Process -Id $_ -Force -ErrorAction SilentlyContinue
        }
        Write-Host "  Freed port $port" -ForegroundColor Yellow
    }
}

Push-Location $projectRoot
try {
    mvn -q exec:java "-Dexec.mainClass=dev.mars.agent.demo.DemoMcpServers" -pl agent-app
} finally {
    Pop-Location
}
