param(
  [Parameter(Mandatory)]
  [string]$SourceDirectory
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'LiveCosmos.Common.ps1')
$reportDirectory = Join-Path $SourceDirectory `
  'multiclouddb-conformance/target/surefire-reports'

$total = 0
$failed = 0
$skipped = 0
$problems = [Collections.Generic.List[string]]::new()
foreach ($testClass in (Get-LiveCosmosTestCases).GetEnumerator()) {
  $className = $testClass.Key
  $report = Join-Path $reportDirectory "TEST-$className.xml"
  if (-not (Test-Path -LiteralPath $report -PathType Leaf)) {
    $problems.Add("The required report was not produced: $className.")
    continue
  }

  [xml]$result = Get-Content -LiteralPath $report -Raw
  $cases = @($result.SelectNodes('/testsuite/testcase'))
  $expectedMethods = $testClass.Value
  if ($cases.Count -ne $expectedMethods.Count) {
    $problems.Add("$className must report exactly $($expectedMethods.Count) cases; got $($cases.Count).")
  }
  foreach ($method in $expectedMethods) {
    $matchingCases = @($cases | Where-Object {
      $_.GetAttribute('classname') -ceq $className -and
        $_.GetAttribute('name') -cin @($method, "$method()")
    })
    if ($matchingCases.Count -ne 1) {
      $problems.Add("$className#$method must appear exactly once; got $($matchingCases.Count).")
    }
  }
  foreach ($case in $cases) {
    $total++
    if ($null -ne $case.SelectSingleNode('./failure | ./error')) {
      $failed++
    } elseif ($null -ne $case.SelectSingleNode('./skipped')) {
      $skipped++
    }
  }
}

$passed = $total - $failed - $skipped
Write-Host "total=$total passed=$passed failed=$failed skipped=$skipped"
if ($problems.Count -ne 0 -or $failed -ne 0 -or $skipped -ne 0) {
  throw ("Every expected live Cosmos case must pass exactly once, with no failed or skipped cases.`n" +
    ($problems -join "`n"))
}
