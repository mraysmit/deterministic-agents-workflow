# ─────────────────────────────────────────────────────────────────
# eval-scenarios.ps1 — Score the live agent against the intended outcomes
# ─────────────────────────────────────────────────────────────────
# Sends each agent scenario from webroot/scenarios.json to a running
# pipeline, -Runs times, and scores every run against
# trades/expected-outcomes.json:
#   category, severity   the latest successful case.classify
#   team, channel        a successful comms.notify
#   event                exactly one events.publish, of the expected type
#   ticket               a case.raiseTicket that succeeded
#   lookups (-Demo)      the remote tools the demo agent definition requires
#
# The model decides at run time, so read the result as a pass rate, not a
# guarantee. Every run is a billable model call (about 6 turns).
#
#   .\scripts\run.ps1                                   # or -Config pipeline-demo-mcp.yaml
#   .\scripts\eval-scenarios.ps1 -Runs 3                # second terminal
#   .\scripts\eval-scenarios.ps1 -Runs 3 -Demo          # with the demo MCP servers
#   .\scripts\eval-scenarios.ps1 -TradeIds T-300,T-500  # a subset
# ─────────────────────────────────────────────────────────────────
param(
    [int]$Runs = 3,
    [string[]]$TradeIds = @(),
    [switch]$Demo,
    [string]$Url = "http://localhost:8080/trade/failures"
)

$ErrorActionPreference = "Stop"
$resources = Join-Path (Split-Path -Parent $PSScriptRoot) "agent-app\src\main\resources"
$scenarios = Get-Content (Join-Path $resources "webroot\scenarios.json") -Raw | ConvertFrom-Json
$expected  = Get-Content (Join-Path $resources "trades\expected-outcomes.json") -Raw | ConvertFrom-Json

$cases = @($scenarios.PSObject.Properties.Value |
    Where-Object { $expected.PSObject.Properties.Name -contains $_.tradeId } |
    Where-Object { $TradeIds.Count -eq 0 -or $TradeIds -contains $_.tradeId })
if ($cases.Count -eq 0) { throw "No agent scenarios match: $($TradeIds -join ', ')" }

function Get-Calls($trail, $tool) {
    @($trail | Where-Object {
        $_.command.intent -eq 'CALL_TOOL' -and $_.command.tool -eq $tool -and
        $_.toolResult -and -not $_.toolResult.isError })
}

function Test-Run($run, $want) {
    $problems = @()
    if ($run.status -ne 'ok') { return @("status $($run.status): $($run.reason)") }
    $trail = $run.trail

    $classify = Get-Calls $trail 'case.classify' | Select-Object -Last 1
    $got = if ($classify) { "$($classify.command.args.category)/$($classify.command.args.severity)" } else { "none" }
    if ($got -ne "$($want.category)/$($want.severity)") { $problems += "classified $got" }

    $notify = Get-Calls $trail 'comms.notify'
    if (-not ($notify | Where-Object { $_.command.args.team -eq $want.team -and $_.command.args.channel -eq $want.channel })) {
        $sent = ($notify | ForEach-Object { "$($_.command.args.team)/$($_.command.args.channel)" }) -join ','
        $problems += "notified [$sent]"
    }

    $events = @(Get-Calls $trail 'events.publish' | ForEach-Object { $_.command.args.type })
    if ($events.Count -ne 1 -or $events[0] -ne $want.event) { $problems += "events [$($events -join ',')]" }

    if ((Get-Calls $trail 'case.raiseTicket').Count -eq 0) { $problems += "no ticket" }

    if ($Demo) {
        foreach ($tool in $want.demoTools) {
            if ((Get-Calls $trail $tool).Count -eq 0) { $problems += "no $tool" }
        }
    }
    $refused = @($trail | Where-Object { $_.toolResult.error -like 'Refused:*' }).Count
    $blocked = @($trail | Where-Object { $_.stopBlocked }).Count
    if ($refused -or $blocked) { $problems += "(hooks: $refused refused, $blocked stop blocked)" }
    return $problems
}

$summary = @()
foreach ($case in $cases) {
    $want = $expected.($case.tradeId)
    $body = $case | Select-Object tradeId, reason, counterparty, instrument, notional, currency,
        settlementDate, book | ConvertTo-Json -Compress
    $passed = 0
    $notes = @()
    for ($i = 1; $i -le $Runs; $i++) {
        try {
            $run = Invoke-RestMethod -Method Post $Url -ContentType 'application/json' -Body $body -TimeoutSec 120
            $problems = @(Test-Run $run $want)
        } catch {
            $problems = @("request failed: $($_.Exception.Message)")
        }
        $failed = @($problems | Where-Object { $_ -notlike '(hooks:*' })
        if ($failed.Count -eq 0) { $passed++ }
        if ($problems.Count) { $notes += "run ${i}: $($problems -join '; ')" }
        Write-Host ("  {0,-7} run {1}: {2}" -f $case.tradeId, $i,
            $(if ($failed.Count -eq 0) { "pass $($problems -join ' ')" } else { "FAIL $($problems -join '; ')" }))
    }
    $summary += [pscustomobject]@{
        Trade    = $case.tradeId
        Expected = "$($want.category)/$($want.severity) -> $($want.team) via $($want.channel), $($want.event)"
        Passed   = "$passed/$Runs"
    }
}

Write-Host ""
$summary | Format-Table -AutoSize | Out-String -Width 200 | Write-Host
$total = ($summary | ForEach-Object { [int]($_.Passed -split '/')[0] } | Measure-Object -Sum).Sum
Write-Host ("Passed {0} of {1} runs" -f $total, ($cases.Count * $Runs))
