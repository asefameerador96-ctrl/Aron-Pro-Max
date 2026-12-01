# Helpers shared by tools/final-move.ps1 and infra/bootstrap-azure.ps1; dot-source it:  . "$PSScriptRoot\ps-json.ps1"
# Works the same in PowerShell 7 and in Windows PowerShell 5.1 (tools/ci/test-ps-json.ps1 proves it in CI under both).
#
# THE 5.1 TRAP these exist for: `gh ... | ConvertFrom-Json | ForEach-Object { ... }` hands a JSON ARRAY to the pipeline as ONE object in Windows
# PowerShell 5.1 (PowerShell 7 unrolls it), so the loop body runs once on the whole array. ConvertFrom-JsonList emits the elements ONE BY ONE, so the
# caller's `@(...)`, `.Count` and pipelines see the real elements in both. An empty array or empty text emits nothing (never a single $null).
function ConvertFrom-JsonList {
  param([string]$Json)
  if ([string]::IsNullOrWhiteSpace($Json)) { return }
  $parsed = ConvertFrom-Json -InputObject $Json
  foreach ($x in @($parsed)) { if ($null -ne $x) { $x } }
}

# The new deploy run: the first run id in $Json (as printed by `gh run list --json databaseId`, newest first) that is NOT in $Before.
# Compares ids, never clocks (5.1 shifts the ISO 'Z' timestamps to local time). Returns the id as a string, or $null while no new run is listed.
function Select-NewRunId {
  param([string[]]$Before = @(), [string]$Json)
  foreach ($r in @(ConvertFrom-JsonList $Json)) {
    $id = [string]$r.databaseId
    if ($id -and ($Before -notcontains $id)) { return $id }
  }
  return $null
}

# The ids of the runs listed in $Json, as strings.
function Get-RunIds {
  param([string]$Json)
  foreach ($r in @(ConvertFrom-JsonList $Json)) { [string]$r.databaseId }
}
