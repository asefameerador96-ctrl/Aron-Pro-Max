#Requires -Version 5.1
<#
.SYNOPSIS
  Self-test of tools/ps-json.ps1 (no Pester): CI runs it under PowerShell 7 (ubuntu) AND Windows PowerShell 5.1 (windows), because the bug it guards
  against (a JSON array arriving in a pipeline as ONE object) exists only in 5.1. Exits 1 on the first failed expectation.
#>
$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'ps-json.ps1')
$script:failed = 0
function Expect($what, $actual, $expected) {
  if ("$actual" -ne "$expected") { Write-Host "FAIL $what : expected [$expected] got [$actual]"; $script:failed++ } else { Write-Host "ok   $what" }
}
function Runs([int[]]$ids) { if ($ids.Count -eq 0) { return '[]' }; '[' + (($ids | ForEach-Object { '{"databaseId":' + $_ + '}' }) -join ',') + ']' }
Write-Host ("PowerShell " + $PSVersionTable.PSVersion)

# ConvertFrom-JsonList: element counts (the 5.1 bug returned 1 for any array)
Expect 'list of 0 has 0 elements' (@(ConvertFrom-JsonList '[]')).Count 0
Expect 'empty text has 0 elements' (@(ConvertFrom-JsonList '')).Count 0
Expect 'list of 1 has 1 element' (@(ConvertFrom-JsonList (Runs @(7)))).Count 1
Expect 'list of 3 has 3 elements' (@(ConvertFrom-JsonList (Runs @(9, 8, 7)))).Count 3
Expect 'a single object counts 1' (@(ConvertFrom-JsonList '{"databaseId":5}')).Count 1
Expect 'pipeline runs once per element' (@(ConvertFrom-JsonList (Runs @(9, 8, 7)) | ForEach-Object { 'x' }).Count) 3

# Get-RunIds
$ids = @(Get-RunIds (Runs @(30, 20, 10)))
Expect 'three old ids' $ids.Count 3
Expect 'ids are strings in order' ($ids -join ',') '30,20,10'
Expect 'no ids' (@(Get-RunIds '[]')).Count 0

# Select-NewRunId: 0, 1 and 3 old runs plus one new (newest first, as gh prints them)
Expect '0 old + 1 new' (Select-NewRunId -Before @() -Json (Runs @(100))) '100'
Expect '1 old + 1 new' (Select-NewRunId -Before @('90') -Json (Runs @(100, 90))) '100'
Expect '3 old + 1 new' (Select-NewRunId -Before @('90', '80', '70') -Json (Runs @(100, 90, 80, 70))) '100'
Expect '3 old, none new' (Select-NewRunId -Before @('90', '80', '70') -Json (Runs @(90, 80, 70))) ''
Expect '0 old, none listed' (Select-NewRunId -Before @() -Json '[]') ''
Expect 'before taken from the same call (the 5.1 trap: one joined string would pass the newest old run)' (Select-NewRunId -Before @(Get-RunIds (Runs @(90, 80, 70))) -Json (Runs @(90, 80, 70))) ''
Expect 'before taken from the call, then one new' (Select-NewRunId -Before @(Get-RunIds (Runs @(90, 80, 70))) -Json (Runs @(100, 90, 80, 70))) '100'
Expect 'a new run is found even when older than the others by number' (Select-NewRunId -Before @('90') -Json (Runs @(90, 5))) '5'

if ($script:failed -gt 0) { Write-Host "test-ps-json: $($script:failed) expectation(s) failed"; exit 1 }
Write-Host 'test-ps-json: all expectations hold'
