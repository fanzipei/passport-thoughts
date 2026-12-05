param([string]$BindAddress, [int]$Port = 8770)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if (-not $BindAddress) {
    $network = Get-NetIPConfiguration | Where-Object {
        $_.IPv4DefaultGateway -and $_.IPv4Address -and $_.NetAdapter.Status -eq 'Up'
    } | Select-Object -First 1
    $BindAddress = $network.IPv4Address[0].IPAddress
    if (-not $BindAddress) { throw 'No active LAN IPv4 address. Set -BindAddress explicitly.' }
}
$python = Join-Path $root 'build/voice-companion-env/Scripts/python.exe'
if (-not (Test-Path -LiteralPath $python)) { throw 'Install the voice companion dependencies first.' }
& $python (Join-Path $PSScriptRoot 'study_server.py') --bind $BindAddress --port $Port
exit $LASTEXITCODE
