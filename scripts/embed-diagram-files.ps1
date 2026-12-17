# ─────────────────────────────────────────────────────────────────
# embed-diagram-files.ps1 — Refresh the file copies in docs/pipeline-flow.html
# ─────────────────────────────────────────────────────────────────
# The diagram's notes link to real files in this repository (pipeline.yaml,
# the agent definitions, the skills, the hooks, the eval script). A page
# opened from disk cannot read other local files, so the page carries a copy
# of each in its <script id="files"> block.
#
# The files to copy are the data-f attributes of the page's links: add a
# link, run this script, and the copy appears. PipelineDiagramFilesTest
# fails the build when a copy no longer matches its file.
#
#   .\scripts\embed-diagram-files.ps1
# ─────────────────────────────────────────────────────────────────
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$page = Join-Path $root "docs\pipeline-flow.html"
$utf8 = New-Object System.Text.UTF8Encoding $false

$html = [System.IO.File]::ReadAllText($page, $utf8)
$paths = [regex]::Matches($html, 'data-f="([^"]+)"') | ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique

$files = [ordered]@{}
foreach ($path in $paths) {
    $file = Join-Path $root $path
    if (-not (Test-Path $file)) { throw "The page links to $path, which does not exist." }
    $files[$path] = [System.IO.File]::ReadAllText($file, $utf8) -replace "`r`n", "`n"
}

# "</" is escaped so a file's text cannot close the <script> element early.
$json = ($files | ConvertTo-Json -Compress) -replace '</', '<\/'

$pattern = '(?s)(<script id="files" type="application/json">).*?(</script>)'
if (-not [regex]::IsMatch($html, $pattern)) { throw "No <script id=""files""> block in $page." }
$evaluator = [System.Text.RegularExpressions.MatchEvaluator] { param($m) $m.Groups[1].Value + $json + $m.Groups[2].Value }
$updated = [regex]::Replace($html, $pattern, $evaluator)

[System.IO.File]::WriteAllText($page, $updated, $utf8)
Write-Host "Embedded $($files.Count) files in docs\pipeline-flow.html"
