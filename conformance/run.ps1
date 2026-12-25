param(
    [string]$Suite = 'all',
    [string]$ServerUrl = 'http://localhost:8080',
    [string]$Out = "$env:TEMP\opencode\conf_run.txt",
    [string]$Filter = '',
    # Address at which the adapter (running in Docker) reaches this machine, where the suite serves
    # its agent profile (port 8285) and receives webhooks (port 8284).
    [string]$HostFromServer = 'host.docker.internal'
)
# Runs the official UCP conformance suite (cloned at ..\..\ucp-conformance) against this adapter.
# A relative -Out is resolved against the caller's directory, before the suite directory is entered.
if (-not [System.IO.Path]::IsPathRooted($Out)) { $Out = Join-Path (Get-Location).Path $Out }
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$suiteDir = Join-Path $here '..\..\ucp-conformance' | Resolve-Path
$env:PYTHONIOENCODING = 'utf-8'
$suiteArgs = @("--server_url=$ServerUrl", "--suite=$Suite",
    "--conformance_input=$here\conformance_input.json",
    "--fixture_config=$here\test_fixtures.json",
    "--test_data_dir=$here\data",
    "--agent_profile_url=http://${HostFromServer}:8285/profiles/agent.json",
    "--webhook_base_url=http://${HostFromServer}:8284")
if ($Filter) { $suiteArgs += "--filter=$Filter" }
Push-Location $suiteDir
try {
    & .\.venv\Scripts\ucp-conformance.exe @suiteArgs 2>&1 | Out-File -Encoding utf8 $Out
} finally { Pop-Location }
Get-Content $Out | Select-Object -Last 11
