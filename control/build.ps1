# 构建独立版 CarPropertyCtl（javac -> d8 -> jar(classes.dex)）
# 依赖：JDK 17、Android SDK android.jar、d8.jar（默认从 carwith-bridge-tools 缓存目录取，可用 -ToolsRoot 指定）
param(
  [string]$ToolsRoot = (Join-Path $env:USERPROFILE '.cache\carwith-bridge-tools')
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jdk = Get-ChildItem (Join-Path $ToolsRoot 'jdk17') -Directory | Select-Object -First 1
if (-not $jdk) { throw "未找到 JDK：$ToolsRoot\jdk17" }
$java = Join-Path $jdk.FullName 'bin\java.exe'
$javac = Join-Path $jdk.FullName 'bin\javac.exe'
$jar = Join-Path $jdk.FullName 'bin\jar.exe'
$android = Join-Path $ToolsRoot 'platform35\android-35\android.jar'
$d8 = Join-Path $ToolsRoot 'buildtools35\android-15\lib\d8.jar'
if (-not (Test-Path $android)) { throw "未找到 android.jar：$android" }
if (-not (Test-Path $d8)) { throw "未找到 d8.jar：$d8" }

$build = Join-Path $root 'build'
$classes = Join-Path $build 'classes'
$dex = Join-Path $build 'dex'
$dist = Join-Path $root 'dist'
Remove-Item $build -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $classes, $dex, $dist | Out-Null

$sources = @(Get-ChildItem (Join-Path $root 'src') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$javacArgs = @('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options', '-classpath', $android, '-d', $classes) + $sources
& $javac @javacArgs
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

$classJar = Join-Path $build 'classes.jar'
& $jar '--create' '--file' $classJar '-C' $classes '.'
if ($LASTEXITCODE -ne 0) { throw "jar 失败" }

& $java '-cp' $d8 'com.android.tools.r8.D8' '--lib' $android '--min-api' '28' '--output' $dex $classJar
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

$outJar = Join-Path $dist 'adb-car-control.jar'
Remove-Item $outJar -Force -ErrorAction SilentlyContinue
& $jar '--create' '--file' $outJar '-C' $dex 'classes.dex'
if ($LASTEXITCODE -ne 0) { throw "打包 jar 失败" }
Write-Host "OK: $outJar"
Get-FileHash $outJar -Algorithm SHA256 | ForEach-Object { "SHA256: $($_.Hash.ToLower())" }

