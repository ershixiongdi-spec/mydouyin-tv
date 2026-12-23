$ErrorActionPreference = 'Stop'
# 豆音TV+ (v2)：新版 MyDouyin 核心(12 模式, linux/arm 静态 musl) + 自写 API19 界面
$root   = 'C:\b860build'
$proj   = "$root\tv2"
$tools  = "$root\tools"
$jdkk   = "$tools\jdk\jdk-17.0.9+8"
$bt     = "$tools\bt\android-14"
$ajar   = "$tools\plat\android-4.4.2\android.jar"
$ks     = "$root\b860.keystore"
$outDir = "$proj\build"
$assets = "$proj\assets"
$artDir = 'C:\Users\Administrator\Doubao\chats\2026-12-21\new-chat'

New-Item -ItemType Directory -Force -Path $outDir,"$outDir\gen","$outDir\classes","$outDir\dex",$assets | Out-Null
$env:JAVA_HOME = $jdkk
$env:PATH = "$jdkk\bin;$env:PATH"

Write-Host '[1/4] 检查核心 ...' -ForegroundColor Cyan
$core = "$assets\tvbridged"
if (-not (Test-Path $core)) { throw "缺少 $core（用 zig 交叉编译产物 tvbridged-ca）" }
Write-Host ("      核心 {0:N1} MB" -f ((Get-Item $core).Length/1MB)) -ForegroundColor Green

Write-Host '[2/4] 编译资源 ...' -ForegroundColor Cyan
& "$bt\aapt2.exe" compile --dir "$proj\res" -o "$outDir\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile 失败' }

Write-Host '[3/4] 链接资源/清单/assets ...' -ForegroundColor Cyan
& "$bt\aapt2.exe" link -o "$outDir\base.apk" -I $ajar --manifest "$proj\AndroidManifest.xml" `
    -A $assets -R "$outDir\res.zip" --java "$outDir\gen" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link 失败' }

Write-Host '[4/4] Java -> dex -> 签名 ...' -ForegroundColor Cyan
$javaFiles = Get-ChildItem "$proj\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$rFile = Get-ChildItem "$outDir\gen" -Recurse -Filter R.java | ForEach-Object { $_.FullName }
& "$jdkk\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -nowarn `
    -bootclasspath $ajar -classpath $ajar -d "$outDir\classes" $javaFiles $rFile 2>&1 |
    Where-Object { $_ -notmatch 'bootstrap class path|source value 8|target value 8|已过时|deprecat' }
if (-not (Test-Path "$outDir\classes\com\b860\tv2\MainActivity.class")) { throw 'javac 编译失败' }
if (Test-Path "$outDir\dex") { Remove-Item "$outDir\dex\*" -Force -Recurse }
# 类一多，d8 的命令行就超 Windows 上限（"The command line is too long"），先打成 jar 再交给 d8
$classJar = "$outDir\classes.jar"
if (Test-Path $classJar) { Remove-Item $classJar -Force }
& "$jdkk\bin\jar.exe" cf $classJar -C "$outDir\classes" .
& "$bt\d8.bat" --min-api 19 --lib $ajar --output "$outDir\dex" $classJar
if (-not (Test-Path "$outDir\dex\classes.dex")) { throw 'd8 失败' }

$unsigned = "$outDir\unsigned.apk"
Copy-Item "$outDir\base.apk" $unsigned -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($unsigned, 'Update')
$old = $zip.GetEntry('classes.dex'); if ($old) { $old.Delete() }
$e = $zip.CreateEntry('classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
$s = $e.Open(); $fs = [IO.File]::OpenRead("$outDir\dex\classes.dex"); $fs.CopyTo($s); $fs.Close(); $s.Close()
$zip.Dispose()

& "$bt\zipalign.exe" -p -f 4 $unsigned "$outDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'zipalign 失败' }
$final = "$artDir\mydouyin.apk"
& "$bt\apksigner.bat" sign --ks $ks --ks-key-alias b860 --ks-pass pass:android --key-pass pass:android `
    --min-sdk-version 19 --out $final "$outDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner 失败' }

& "$bt\aapt2.exe" dump badging $final 2>&1 | Select-String 'package:|sdkVersion|application-label:'
Write-Host ("完成: {0}  ({1:N2} MB)" -f $final, ((Get-Item $final).Length/1MB)) -ForegroundColor Green

