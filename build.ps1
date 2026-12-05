param(
  [string]$VersionName = "1.1.0",
  [int]$VersionCode = 76
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$RepoRoot = $PSScriptRoot
Push-Location $RepoRoot
try {
  $WorkspaceToolchain = "..\.toolchain"

  $Javac = Get-Command javac.exe -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source -First 1
  if (-not $Javac -and (Test-Path "$WorkspaceToolchain\jdk")) {
    $Javac = Get-ChildItem "$WorkspaceToolchain\jdk" -Recurse -Filter "javac.exe" | Select-Object -ExpandProperty FullName -First 1
  }
  if (-not $Javac) { throw "javac.exe not found. Install JDK 17 or place under ..\.toolchain\jdk" }
  $JdkBin = Split-Path -Parent $Javac
  $Java = Join-Path $JdkBin "java.exe"
  $Keytool = Join-Path $JdkBin "keytool.exe"

  $BtDir = $null
  if ($env:ANDROID_HOME -and (Test-Path (Join-Path $env:ANDROID_HOME "build-tools"))) {
    $BtDir = Get-ChildItem (Join-Path $env:ANDROID_HOME "build-tools") -Directory | Sort-Object Name -Descending | Select-Object -ExpandProperty FullName -First 1
  }
  if (-not $BtDir -and (Test-Path "$WorkspaceToolchain\bt")) {
    $BtDir = Get-ChildItem "$WorkspaceToolchain\bt" -Recurse -Filter "aapt2.exe" | Select-Object -First 1 | ForEach-Object { $_.Directory.FullName }
  }
  if (-not $BtDir) { throw "Android build-tools (aapt2.exe) not found" }

  $AndroidJarRel = $null
  if ($env:ANDROID_HOME -and (Test-Path (Join-Path $env:ANDROID_HOME "platforms"))) {
    $AndroidJarRel = Get-ChildItem (Join-Path $env:ANDROID_HOME "platforms") -Recurse -Filter "android.jar" | Sort-Object FullName -Descending | Select-Object -ExpandProperty FullName -First 1
  }
  if (-not $AndroidJarRel -and (Test-Path "$WorkspaceToolchain\pf\android-34\android.jar")) {
    $AndroidJarRel = "$WorkspaceToolchain\pf\android-34\android.jar"
  }
  if (-not $AndroidJarRel -and (Test-Path "$WorkspaceToolchain\pf")) {
    $foundJar = Get-ChildItem "$WorkspaceToolchain\pf" -Recurse -Filter "android.jar" | Select-Object -First 1
    if ($foundJar) { $AndroidJarRel = Resolve-Path -Relative $foundJar.FullName }
  }
  if (-not $AndroidJarRel) { throw "android.jar (Android Platform SDK) not found" }

  $Aapt2 = Join-Path $BtDir "aapt2.exe"
  $Zipalign = Join-Path $BtDir "zipalign.exe"
  $D8Jar = Join-Path $BtDir "lib\d8.jar"
  $ApkSignerJar = Join-Path $BtDir "lib\apksigner.jar"

  Write-Output "[0/7] Bundling modular frontend (v$VersionName)"
  & powershell -ExecutionPolicy Bypass -File "scripts\bundle-web.ps1" -VersionName $VersionName
  if ($LASTEXITCODE -ne 0) { throw "Frontend bundle failed" }

  if (Test-Path "out") { Remove-Item -Recurse -Force "out" }
  New-Item -ItemType Directory -Force -Path "out\classes", "out\dex", "out\compiled" | Out-Null

  Write-Output "[1/7] Compiling Android resources (aapt2)"
  & $Aapt2 compile --dir "app\res" -o "out\compiled\res.zip"
  if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

  Write-Output "[2/7] Linking APK manifest & assets"
  $manifestRaw = [System.IO.File]::ReadAllText((Join-Path $RepoRoot "app\AndroidManifest.xml"), [System.Text.Encoding]::UTF8)
  $manifestUpdated = [regex]::Replace($manifestRaw, 'android:versionCode="[0-9]+"', "android:versionCode=`"$VersionCode`"")
  $manifestUpdated = [regex]::Replace($manifestUpdated, 'android:versionName="[^"]+"', "android:versionName=`"$VersionName`"")
  $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
  [System.IO.File]::WriteAllText((Join-Path $RepoRoot "out\AndroidManifest.xml"), $manifestUpdated, $utf8NoBom)

  & $Aapt2 link `
    -o "out\base.apk" `
    -I $AndroidJarRel `
    --manifest "out\AndroidManifest.xml" `
    -A "app\assets" `
    --min-sdk-version 24 `
    --target-sdk-version 34 `
    --version-code "$VersionCode" `
    --version-name "$VersionName" `
    "out\compiled\res.zip"
  if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

  Write-Output "[3/7] Compiling Java sources (javac)"
  $javaFiles = Get-ChildItem "app\src" -Recurse -Filter "*.java" | ForEach-Object { Resolve-Path -Relative $_.FullName }
  & $Javac -encoding UTF-8 -source 1.8 -target 1.8 -Xlint:-options -nowarn -classpath $AndroidJarRel -d "out\classes" $javaFiles
  if ($LASTEXITCODE -ne 0) { throw "javac failed" }

  Write-Output "[4/7] Compiling bytecode to DEX (D8)"
  $classFiles = Get-ChildItem "out\classes" -Recurse -Filter "*.class" | ForEach-Object { Resolve-Path -Relative $_.FullName }
  & $Java -Xmx512m -cp $D8Jar com.android.tools.r8.D8 --release --min-api 24 --lib $AndroidJarRel --output "out\dex" $classFiles
  if ($LASTEXITCODE -ne 0) { throw "D8 failed" }

  Write-Output "[5/7] Injecting classes.dex into APK"
  $baseApkAbs = Join-Path $RepoRoot "out\base.apk"
  $dexAbs = Join-Path $RepoRoot "out\dex\classes.dex"
  $zip = [System.IO.Compression.ZipFile]::Open($baseApkAbs, [System.IO.Compression.ZipArchiveMode]::Update)
  try {
    $existing = $zip.GetEntry("classes.dex")
    if ($existing) { $existing.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dexAbs, "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
  } finally {
    $zip.Dispose()
  }

  Write-Output "[6/7] Aligning APK (zipalign)"
  & $Zipalign -f -p 4 "out\base.apk" "out\aligned.apk"
  if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

  Write-Output "[7/7] Signing & verifying APK (apksigner)"
  New-Item -ItemType Directory -Force -Path ".keystore" | Out-Null
  $KsRel = ".keystore\huikebiao.keystore"
  if (-not (Test-Path $KsRel)) {
    Write-Output "   Generating persistent local keystore: $KsRel"
    & $Keytool -genkeypair -keystore $KsRel -alias huikebiao -keyalg RSA `
      -keysize 2048 -validity 10000 -storepass android -keypass android `
      -dname "CN=HuiKeBiao, OU=CSUFT, O=HuiKeBiao, L=Changsha, ST=Hunan, C=CN" | Out-Null
  }

  $SignedAscii = "out\huikebiao-v$VersionName.apk"
  & $Java -jar $ApkSignerJar sign `
    --ks $KsRel --ks-key-alias huikebiao --ks-pass pass:android --key-pass pass:android `
    --out $SignedAscii "out\aligned.apk"
  if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

  & $Java -jar $ApkSignerJar verify --print-certs $SignedAscii | Select-Object -First 3
  & $Aapt2 dump badging $SignedAscii | Select-Object -First 2

  $CnPrefix = [string]([char]0x7ED8) + [char]0x8BFE + [char]0x8868
  $FinalCnApk = Join-Path $RepoRoot "out\$CnPrefix-v$VersionName.apk"
  $WorkspaceCopy = Join-Path (Split-Path -Parent $RepoRoot) "$CnPrefix-v$VersionName.apk"
  Copy-Item -Force $SignedAscii $FinalCnApk
  Copy-Item -Force $SignedAscii $WorkspaceCopy
  $sizeKB = [Math]::Round((Get-Item $FinalCnApk).Length / 1024, 1)
  Write-Output "Build succeeded: $FinalCnApk ($sizeKB KB)"
  Write-Output "Workspace copy:  $WorkspaceCopy"
} finally {
  Pop-Location
}
