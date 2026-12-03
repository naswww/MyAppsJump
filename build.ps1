# 我的应用跳板构建脚本（相对路径版，无硬编码个人路径）
# 用法：
#   $env:TV_TOOLCHAIN = '<本机 toolchain 绝对路径>'   # 可选，默认取脚本上级的 toolchain
#   pwsh -File build.ps1
param([string]$Toolchain = $env:TV_TOOLCHAIN)

$ErrorActionPreference = 'Stop'
$SRC = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $Toolchain) { $Toolchain = Join-Path (Split-Path -Parent $SRC) 'toolchain' }

$BT  = Join-Path $Toolchain 'android-sdk\build-tools\34.0.0'
$JAR = Join-Path $Toolchain 'android-sdk\platforms\android-34\android.jar'
$JDK = Join-Path $Toolchain 'jdk-17.0.2'
$OUT = Join-Path $SRC 'build'
$KS  = Join-Path $SRC 'debug.keystore'
$DEST = Join-Path $SRC 'jumpapp-v1.10.0.apk'

foreach ($p in @("$BT\aapt2.exe", "$BT\zipalign.exe", "$BT\lib\d8.jar", "$BT\lib\apksigner.jar", $JAR, "$JDK\bin\javac.exe")) {
  if (-not (Test-Path -LiteralPath $p)) { throw "缺少工具：$p" }
}
if (-not (Test-Path -LiteralPath (Join-Path $SRC 'assets\adbkey'))) {
  throw "缺少 assets/adbkey（本地 adb 私钥，禁止随发布包提供）"
}

Remove-Item -LiteralPath $OUT -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$OUT\classes", "$OUT\dex" | Out-Null

Write-Host "[1/5] aapt2 link"
& "$BT\aapt2.exe" link -o "$OUT\base.apk" -I $JAR --manifest "$SRC\AndroidManifest.xml" `
  -A "$SRC\assets" --min-sdk-version 24 --target-sdk-version 28 `
  --version-code 13 --version-name 1.10.0
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Write-Host "[2/5] javac"
$sources = @(
  'JumpActivity.java','BootReceiver.java','RetryReceiver.java',
  'AdbClient.java','AdbKey.java','MediaCleaner.java'
) | ForEach-Object { Join-Path "$SRC\src\com\tv\home\jump" $_ }
& "$JDK\bin\javac.exe" -encoding UTF-8 --release 8 -nowarn -classpath $JAR -d "$OUT\classes" @sources
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "[3/5] d8"
$classes = (Get-ChildItem -LiteralPath "$OUT\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& "$JDK\bin\java.exe" -cp "$BT\lib\d8.jar" com.android.tools.r8.D8 --min-api 24 --lib $JAR --output "$OUT\dex" @classes
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }
& "$JDK\bin\jar.exe" --update --file "$OUT\base.apk" -C "$OUT\dex" classes.dex

Write-Host "[4/5] zipalign"
& "$BT\zipalign.exe" -f -p 4 "$OUT\base.apk" "$OUT\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

Write-Host "[5/5] sign"
if (-not (Test-Path -LiteralPath $KS)) { throw "缺少签名库：$KS" }
& "$JDK\bin\java.exe" -jar "$BT\lib\apksigner.jar" sign --ks $KS `
  --ks-pass pass:android --key-pass pass:android --out $DEST "$OUT\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "签名失败" }

Write-Host "BUILD OK: $DEST"
