param(
    [Parameter(Mandatory = $true)][string]$JavaHome,
    [Parameter(Mandatory = $true)][string]$DependencyCache,
    [Parameter(Mandatory = $true)][string]$Manifest,
    [string]$Region,
    [switch]$NeutralBackground
)

$ErrorActionPreference = 'Stop'
$repositoryRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
function Find-ReplayDependency([string]$relativePath) {
    $jar = Get-ChildItem -LiteralPath (Join-Path $DependencyCache $relativePath) -Recurse -File -Filter '*.jar' |
        Where-Object { $_.Name -notmatch '-(sources|javadoc)\.jar$' } | Select-Object -First 1
    if (-not $jar) { throw "Missing cached dependency: $relativePath" }
    return $jar.FullName
}
$compiler = Find-ReplayDependency 'org.jetbrains.kotlin\kotlin-compiler-embeddable\2.2.10'
$stdlib = Find-ReplayDependency 'org.jetbrains.kotlin\kotlin-stdlib\2.2.10'
$reflect = Find-ReplayDependency 'org.jetbrains.kotlin\kotlin-reflect\1.6.10'
$coroutines = Find-ReplayDependency 'org.jetbrains.kotlinx\kotlinx-coroutines-core-jvm\1.8.0'
$annotations = Find-ReplayDependency 'org.jetbrains\annotations\13.0'
$javaExecutable = Join-Path $JavaHome 'bin\java.exe'
$compilerClasspath = @($compiler, $stdlib, $reflect, $coroutines, $annotations) -join ';'
$runtimeClasspath = @($stdlib, $annotations) -join ';'
$output = Join-Path $repositoryRoot ('build\realtime-replay\' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $output -Force | Out-Null
$mainPackage = Join-Path $repositoryRoot 'app\src\main\java\com\example\lightrhythm'
$sources = @('BandingAnalysis.kt', 'PeriodSearch.kt', 'RealtimeFrameProfiles.kt', 'RealtimeBandingDetector.kt', 'RealtimeColorBanding.kt', 'RealtimeRollingLuma.kt') |
    ForEach-Object { Join-Path (Join-Path $mainPackage 'detection') $_ }
$sources += Get-ChildItem -LiteralPath (Join-Path $mainPackage 'model') -File -Filter '*.kt' | Select-Object -ExpandProperty FullName
$sources += Join-Path $PSScriptRoot 'ReplayRealtimeDetection.kt'
& $javaExecutable -cp $compilerClasspath org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 -classpath $runtimeClasspath -d $output @sources
if ($LASTEXITCODE -ne 0) { throw 'Replay compilation failed' }
$arguments = @([IO.Path]::GetFullPath($Manifest), (Join-Path $output 'report'))
if ($Region) { $arguments += $Region } else { $arguments += '-' }
if ($NeutralBackground) { $arguments += 'neutral' }
& $javaExecutable -cp ($output + ';' + $runtimeClasspath) com.example.lightrhythm.detection.ReplayRealtimeDetectionKt @arguments
if ($LASTEXITCODE -ne 0) { throw 'Replay evaluation failed' }
Write-Output ('Reports: ' + (Join-Path $output 'report'))
