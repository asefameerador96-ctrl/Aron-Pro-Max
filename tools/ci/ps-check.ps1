#Requires -Version 5.1
<#
.SYNOPSIS
  CI gate: every tracked PowerShell script of this repository must PARSE, and PSScriptAnalyzer must report no Error-severity finding.
  Nothing is executed: ParseFile only reads. The vendored agent skills under .claude/skills/ are third-party files pinned by
  scripts/update-agent-skills.sh and are left out (they are not ours to fix; the owner's laptop never runs them).
  Run in CI by the "Infra validation" job (pwsh on ubuntu); locally: pwsh -File tools/ci/ps-check.ps1
#>
[CmdletBinding()]
param(
  # Parse only (no PSScriptAnalyzer): used on the Windows PowerShell 5.1 job, which parses with the 5.1 grammar.
  [switch]$ParseOnly
)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$files = @(git ls-files '*.ps1' | Where-Object { $_ -notlike '.claude/skills/*' })
if ($files.Count -eq 0) { throw 'no tracked .ps1 files found: the gate would pass on nothing' }
$bad = 0
foreach ($f in $files) {
  $tokens = $null; $errs = $null
  [void][System.Management.Automation.Language.Parser]::ParseFile((Resolve-Path $f).Path, [ref]$tokens, [ref]$errs)
  if ($errs -and $errs.Count -gt 0) {
    foreach ($e in $errs) { Write-Host "PARSE ERROR $f`:$($e.Extent.StartLineNumber): $($e.Message)"; $bad++ }
  } else { Write-Host "parsed   $f" }
}
if (-not $ParseOnly) { foreach ($f in $files) {
  $found = @(Invoke-ScriptAnalyzer -Path $f -Severity Error)
  foreach ($r in $found) { Write-Host "ANALYZER $f`:$($r.Line): $($r.RuleName): $($r.Message)"; $bad++ }
} }
if ($bad -gt 0) { Write-Host "ps-check: $bad problem(s) in $($files.Count) file(s)"; exit 1 }
Write-Host "ps-check: $($files.Count) file(s) parse and have no Error-severity analyzer finding"
