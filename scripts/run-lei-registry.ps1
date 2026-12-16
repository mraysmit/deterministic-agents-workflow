# ─────────────────────────────────────────────────────────────────
# run-lei-registry.ps1 — Start the demo LEI registry MCP server
# ─────────────────────────────────────────────────────────────────
# A stand-alone MCP server with one tool, registry.lei, on
# http://127.0.0.1:3101/mcp. Start it before running the pipeline with
# the demo config:
#   .\scripts\run-lei-registry.ps1
#   .\scripts\run.ps1 -Config pipeline-lei-registry.yaml   (second terminal)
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

$conn = Get-NetTCPConnection -LocalPort 3101 -ErrorAction SilentlyContinue
if ($conn) {
    $conn | Select-Object -ExpandProperty OwningProcess -Unique | ForEach-Object {
        Stop-Process -Id $_ -Force -ErrorAction SilentlyContinue
    }
    Write-Host "  Freed port 3101" -ForegroundColor Yellow
}

Push-Location $projectRoot
try {
    mvn -q exec:java "-Dexec.mainClass=dev.mars.agent.demo.LeiRegistryMcpServer" -pl agent-app
} finally {
    Pop-Location
}
