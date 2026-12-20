<#
.SYNOPSIS
  Deploys the shared ASAA edge (Caddy + Let's Encrypt) to the Oracle Cloud Always Free VM from the Windows laptop.

.DESCRIPTION
  Copies ops/oracle to the VM, runs bootstrap.sh (Docker, host firewall, asaa-edge network, unattended upgrades),
  renders and validates the Caddyfile for the VM's public IP, starts or reloads Caddy, then checks from here that
  https://jarvis.<ip-with-dashes>.sslip.io and https://config.<ip-with-dashes>.sslip.io answer over TLS.
  A 502 at that point only means the app behind the edge is not deployed yet.
  Needs the Windows OpenSSH client (ssh, scp) and curl.exe, both part of Windows 10/11.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File ops\oracle\deploy.ps1 -Ip 203.0.113.7
.EXAMPLE
  .\deploy.ps1 -Ip 203.0.113.7 -Email ops@example.org -SkipBootstrap
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Ip,
    [string]$User = "ubuntu",
    [string]$KeyPath = (Join-Path $HOME ".ssh\asaa1229_oracle"),
    [string]$Email = "",
    [switch]$WithCloud,
    [switch]$SkipBootstrap,
    [int]$CheckTimeoutSeconds = 180
)
$ErrorActionPreference = "Stop"

$parsed = $null
if (-not [System.Net.IPAddress]::TryParse($Ip, [ref]$parsed) -or $parsed.AddressFamily -ne "InterNetwork" -or $Ip.Split(".").Count -ne 4) {
    throw "Not an IPv4 address: $Ip"
}
if (-not (Test-Path $KeyPath)) { throw "SSH private key not found: $KeyPath" }
foreach ($tool in "ssh", "scp", "curl.exe") {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw "$tool not found (install the Windows OpenSSH client)" }
}

$kit = $PSScriptRoot
$suffix = ($Ip -replace "\.", "-") + ".sslip.io"
$target = "$User@$Ip"
$sshOpts = @("-i", $KeyPath, "-o", "StrictHostKeyChecking=accept-new", "-o", "BatchMode=yes", "-o", "ConnectTimeout=20")
$remoteKit = "asaa-edge-kit"

function Invoke-Native {
    param([string]$Exe, [string[]]$Arguments)
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe exited with $LASTEXITCODE" }
}

Write-Host "== Copy the kit to ${target}:~/$remoteKit"
Invoke-Native ssh ($sshOpts + @($target, "mkdir -p ~/$remoteKit"))
$files = "bootstrap.sh", "render-caddyfile.sh", "remote-deploy.sh", "compose.yaml" | ForEach-Object { Join-Path $kit $_ }
Invoke-Native scp ($sshOpts + $files + @("${target}:~/$remoteKit/"))

Write-Host "== Run the VM-side deployment"
$remoteArgs = "--ip $Ip"
if ($Email) {
    if ($Email -notmatch '^[^\s@''"]+@[^\s@''"]+\.[^\s@''"]+$') { throw "Invalid -Email" }
    $remoteArgs += " --email '$Email'"
}
if ($WithCloud) { $remoteArgs += " --with-cloud" }
if ($SkipBootstrap) { $remoteArgs += " --skip-bootstrap" }
# Strip CR in case the files were checked out with CRLF endings despite .gitattributes.
Invoke-Native ssh ($sshOpts + @($target, "cd ~/$remoteKit && sed -i 's/\r$//' *.sh *.yaml && bash remote-deploy.sh $remoteArgs"))

Write-Host "== Check HTTPS from this machine (certificates can take a minute on first deploy)"
$hosts = @("jarvis.$suffix", "config.$suffix")
if ($WithCloud) { $hosts += "cloud.$suffix" }
$failed = @()
foreach ($h in $hosts) {
    $deadline = (Get-Date).AddSeconds($CheckTimeoutSeconds)
    $code = "000"
    while ((Get-Date) -lt $deadline) {
        $code = (& curl.exe -s -o NUL -w "%{http_code}" --max-time 15 "https://$h/") | Out-String
        $code = $code.Trim()
        if ($code -ne "000") { break }
        Start-Sleep -Seconds 5
    }
    $redirect = ((& curl.exe -s -o NUL -w "%{http_code} %{redirect_url}" --max-time 15 "http://$h/") | Out-String).Trim()
    if ($code -eq "000") {
        Write-Host "FAIL  https://$h/  no TLS answer within $CheckTimeoutSeconds s" -ForegroundColor Red
        $failed += $h
    } elseif ($code -eq "502" -or $code -eq "503") {
        Write-Host "OK    https://$h/  TLS valid, HTTP $code (app behind it not deployed or not healthy yet); http -> $redirect" -ForegroundColor Yellow
    } else {
        Write-Host "OK    https://$h/  TLS valid, HTTP $code; http -> $redirect" -ForegroundColor Green
    }
}
if ($failed.Count -gt 0) {
    throw "Edge not reachable over HTTPS: $($failed -join ', '). Check the VCN security list (ingress TCP 80/443) and: ssh $target 'sudo docker compose -f /opt/asaa/edge/compose.yaml logs caddy'"
}
Write-Host "== PASS: edge deployed. Apps join it with their deploy/oracle/compose.yaml (see ops/oracle/README.md)."
