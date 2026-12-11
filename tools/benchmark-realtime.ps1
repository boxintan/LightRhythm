param(
    [Parameter(Mandatory = $true)][string]$JavaHome,
    [Parameter(Mandatory = $true)][string]$DependencyCache,
    [string]$PrivatePhotoDirectory
)

# Desktop JVM benchmark; does not claim Android frame-rate or real-video accuracy.
$ErrorActionPreference = 'Stop'
$repositoryRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
function Find-RealtimeDependency([string]$relativePath) {
    $jar = Get-ChildItem -LiteralPath (Join-Path $DependencyCache $relativePath) -Recurse -File -Filter '*.jar' |
        Where-Object { $_.Name -notmatch '-(sources|javadoc)\.jar$' } | Select-Object -First 1
    if (-not $jar) { throw "Missing cached dependency: $relativePath" }
    return $jar.FullName
}
$compiler = Find-RealtimeDependency 'org.jetbrains.kotlin\kotlin-compiler-embeddable\2.2.10'
$stdlib = Find-RealtimeDependency 'org.jetbrains.kotlin\kotlin-stdlib\2.2.10'
$reflect = Find-RealtimeDependency 'org.jetbrains.kotlin\kotlin-reflect\1.6.10'
$coroutines = Find-RealtimeDependency 'org.jetbrains.kotlinx\kotlinx-coroutines-core-jvm\1.8.0'
$annotations = Find-RealtimeDependency 'org.jetbrains\annotations\13.0'
$javaExecutable = Join-Path $JavaHome 'bin\java.exe'
$compilerClasspath = @($compiler, $stdlib, $reflect, $coroutines, $annotations) -join ';'
$runtimeClasspath = @($stdlib, $annotations) -join ';'
$outputDirectory = Join-Path $repositoryRoot ('build\realtime-benchmark\' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
$mainPackage = Join-Path $repositoryRoot 'app\src\main\java\com\example\lightrhythm'
$sources = @('BandingAnalysis.kt', 'PeriodSearch.kt', 'RealtimeFrameProfiles.kt', 'RealtimeBandingDetector.kt', 'RealtimeColorBanding.kt', 'RealtimeRollingLuma.kt') |
    ForEach-Object { Join-Path (Join-Path $mainPackage 'detection') $_ }
$sources += Get-ChildItem -LiteralPath (Join-Path $mainPackage 'model') -File -Filter '*.kt' | Select-Object -ExpandProperty FullName
$sources += Join-Path $PSScriptRoot 'BenchmarkRealtimeDetection.kt'
& $javaExecutable -cp $compilerClasspath org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 -classpath $runtimeClasspath -d $outputDirectory @sources
if ($LASTEXITCODE -ne 0) { throw 'Realtime benchmark compilation failed' }
$benchmarkArguments = @($outputDirectory)
if ($PrivatePhotoDirectory) { $benchmarkArguments += [IO.Path]::GetFullPath($PrivatePhotoDirectory) }
& $javaExecutable -cp ($outputDirectory + ';' + $runtimeClasspath) com.example.lightrhythm.detection.BenchmarkRealtimeDetectionKt @benchmarkArguments
if ($LASTEXITCODE -ne 0) { throw 'Realtime benchmark failed' }
Write-Output ('Reports: ' + $outputDirectory)
