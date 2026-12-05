param(
    [string]$BuildTools,
    [string]$AndroidJar,
    [string]$JavaHome,
    [switch]$LocalProvisioning
)
$ErrorActionPreference = 'Stop'
$project = $PSScriptRoot
$root = (Resolve-Path (Join-Path $project '../..')).Path
$output = Join-Path $root 'build/android-companion'
$tools = Join-Path $root 'build/android-tools'
if (-not $BuildTools) { $BuildTools = Join-Path $tools 'sdk/android-15' }
if (-not $AndroidJar) { $AndroidJar = Join-Path $tools 'sdk/android-35/android.jar' }
if (-not $JavaHome) {
    $JavaHome = (Get-ChildItem (Join-Path $tools 'jdk') -Directory | Select-Object -First 1).FullName
}
$javaBin = Join-Path $JavaHome 'bin'
$classes = Join-Path $output 'classes'
$dex = Join-Path $output 'dex'
$generated = Join-Path $output 'generated'
New-Item -ItemType Directory -Force $output,$classes,$dex,$generated | Out-Null
Get-ChildItem -LiteralPath $classes -Recurse -File -Filter '*.class' | ForEach-Object { Remove-Item -LiteralPath $_.FullName }
Get-ChildItem -LiteralPath $dex -File -Filter '*.dex' | ForEach-Object { Remove-Item -LiteralPath $_.FullName }

function Invoke-Tool([string]$Executable, [string[]]$ToolArgs) {
    & $Executable @ToolArgs
    if ($LASTEXITCODE) { throw "$Executable failed (exit $LASTEXITCODE)" }
}

$apkResources = Join-Path $output 'resources.apk'
$compiledResources = Join-Path $output 'compiled-res.zip'
$studyResources = Join-Path $output 'compiled-study-res.zip'
$bytecodeJar = Join-Path $output 'classes.jar'
$unsigned = Join-Path $output 'unsigned.apk'
$aligned = Join-Path $output 'aligned.apk'
$apkName = if ($LocalProvisioning) { 'Passport-Thoughts-Provisioning.apk' } else { 'Passport-Thoughts.apk' }
$apk = Join-Path $output $apkName
$keystore = Join-Path $output 'local-debug.jks'
$java = Join-Path $javaBin 'java.exe'
$aapt = Join-Path $BuildTools 'aapt2.exe'
$sources = @(Get-ChildItem (Join-Path $project 'src') -Recurse -File -Filter '*.java' | ForEach-Object FullName)
$staging = Join-Path $output 'research-resources'
Invoke-Tool 'python' @((Join-Path $project 'study_assets.py'),$staging)
$linkOptions = @()
if ($LocalProvisioning) { $linkOptions += '--debug-mode' }

Invoke-Tool $aapt @('compile','--dir',(Join-Path $project 'res'),'-o',$compiledResources)
Invoke-Tool $aapt @('compile','--dir',(Join-Path $staging 'res'),'-o',$studyResources)
Invoke-Tool $aapt (@('link','-I',$AndroidJar,'--manifest',(Join-Path $project 'AndroidManifest.xml'),'--java',$generated,
    '-o',$apkResources,$compiledResources,$studyResources) + $linkOptions)
$sources += (Join-Path $generated 'io/github/passportlink/test/R.java')
Invoke-Tool (Join-Path $javaBin 'javac.exe') (@('--release','8','-encoding','UTF-8',
    '-cp',$AndroidJar,'-d',$classes) + $sources)
Invoke-Tool (Join-Path $javaBin 'jar.exe') @('--create','--file',$bytecodeJar,'-C',$classes,'.')
Invoke-Tool $java (@('-cp',(Join-Path $BuildTools 'lib/d8.jar'),'com.android.tools.r8.D8',
    '--release','--min-api','26','--lib',$AndroidJar,'--output',$dex,$bytecodeJar))
Copy-Item -LiteralPath $apkResources -Destination $unsigned -Force
Invoke-Tool 'python' @((Join-Path $project 'study_assets.py'),'--append-apk',$unsigned,$dex)
Invoke-Tool (Join-Path $BuildTools 'zipalign.exe') @('-P','16','-f','4',$unsigned,$aligned)
if (-not (Test-Path -LiteralPath $keystore)) {
    # This key is generated in the ignored build directory for local debug installs.
    Invoke-Tool (Join-Path $javaBin 'keytool.exe') @('-genkeypair','-keystore',$keystore,
        '-storepass','android','-keypass','android','-alias','androiddebugkey','-keyalg','RSA',
        '-keysize','2048','-validity','3650','-dname','CN=Passport Link Local Test')
}
$signer = Join-Path $BuildTools 'lib/apksigner.jar'
Invoke-Tool $java @('-jar',$signer,'sign','--ks',$keystore,'--ks-key-alias','androiddebugkey',
    '--ks-pass','pass:android','--key-pass','pass:android','--out',$apk,$aligned)
Invoke-Tool $java @('-jar',$signer,'verify','--verbose',$apk)
Invoke-Tool (Join-Path $BuildTools 'zipalign.exe') @('-P','16','-c','4',$apk)
Write-Output $apk
