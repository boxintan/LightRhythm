param(
    [Parameter(Mandatory = $true)][string]$JavaHome,
    [Parameter(Mandatory = $true)][string]$DependencyCache,
    [Parameter(Mandatory = $true)][string]$AndroidJar,
    [string]$Manifest,
    [string]$PrivatePhotoDirectory
)
$ErrorActionPreference='Stop'
$root=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
function Find-MoireDependency([string]$path) {
    $jar=Get-ChildItem -LiteralPath (Join-Path $DependencyCache $path) -Recurse -Filter '*.jar' -File |
        Where-Object {$_.Name -notmatch '-(sources|javadoc)\.jar$'} | Select-Object -First 1
    if(-not $jar) {throw "Missing cached dependency: $path"}
    $jar.FullName
}
$compiler=Find-MoireDependency 'org.jetbrains.kotlin/kotlin-compiler-embeddable/2.2.10'
$stdlib=Find-MoireDependency 'org.jetbrains.kotlin/kotlin-stdlib/2.2.10'
$reflect=Find-MoireDependency 'org.jetbrains.kotlin/kotlin-reflect/1.6.10'
$coroutines=Find-MoireDependency 'org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.8.0'
$annotations=Find-MoireDependency 'org.jetbrains/annotations/13.0'
$java=Join-Path $JavaHome 'bin/java.exe'
$base=Join-Path $root 'app/src/main/java/com/example/lightrhythm'
$sources=@('BandingAnalysis.kt','PeriodSearch.kt','RealtimeFrameProfiles.kt','RealtimeColorBanding.kt',
    'MoireDetector.kt','MoireRecurrence.kt','MoirePairCache.kt','MoireSpectrum.kt','PixelTiles.kt','RealtimeMoireMonitor.kt') |
    ForEach-Object {Join-Path (Join-Path $base 'detection') $_}
$sources+=Get-ChildItem -LiteralPath (Join-Path $base 'model') -Filter '*.kt' -File | Select-Object -ExpandProperty FullName
$sources+=Join-Path $PSScriptRoot 'BenchmarkRealtimeMoire.kt'
$output=Join-Path $root ('build/realtime-moire/'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $output -Force | Out-Null
$runtime=@($stdlib,$annotations,$AndroidJar)-join ';'
& $java -cp (@($compiler,$stdlib,$reflect,$coroutines,$annotations)-join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 -classpath $runtime -d $output @sources
if($LASTEXITCODE -ne 0) {throw 'Realtime moire compilation failed'}
$arguments=@((Join-Path $output 'report'))
if($Manifest) {$arguments+=@('--manifest',[IO.Path]::GetFullPath($Manifest))}
if($PrivatePhotoDirectory) {$arguments+=@('--photos',[IO.Path]::GetFullPath($PrivatePhotoDirectory))}
& $java -cp ($output+';'+$runtime) com.example.lightrhythm.detection.BenchmarkRealtimeMoireKt @arguments
if($LASTEXITCODE -ne 0) {throw 'Realtime moire evaluation failed'}
Write-Output ('Reports: '+(Join-Path $output 'report'))
