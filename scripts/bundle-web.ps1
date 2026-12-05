param(
  [string]$VersionName = "1.1.0"
)
$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$SrcDir = Join-Path $RepoRoot "web\src"

$tpl = [System.IO.File]::ReadAllText((Join-Path $SrcDir "template.html"), [System.Text.Encoding]::UTF8)
$css = [System.IO.File]::ReadAllText((Join-Path $SrcDir "styles.css"), [System.Text.Encoding]::UTF8)

$jsParts = Get-ChildItem (Join-Path $SrcDir "js") -Filter "*.js" | Sort-Object Name | ForEach-Object {
  [System.IO.File]::ReadAllText($_.FullName, [System.Text.Encoding]::UTF8)
}
$js = ($jsParts -join "`n`n").Replace("__APP_VERSION__", $VersionName)

$webHead = '<link rel="manifest" href="manifest.webmanifest">' + "`n" + '<link rel="apple-touch-icon" href="icon-192.png">'
$webSw = "if ('serviceWorker' in navigator && location.protocol.indexOf('http') === 0) navigator.serviceWorker.register('sw.js').catch(() => {});"
$webHtml = $tpl.Replace("<!--__HEAD_LINKS__-->", $webHead).Replace("/*__INLINE_CSS__*/", $css).Replace("/*__INLINE_JS__*/", $js.Replace("/*__SW_REGISTER__*/", $webSw))

$appHtml = $tpl.Replace("<!--__HEAD_LINKS__-->", "").Replace("/*__INLINE_CSS__*/", $css).Replace("/*__INLINE_JS__*/", $js.Replace("/*__SW_REGISTER__*/", ""))

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$webOut = Join-Path $RepoRoot "web\index.html"
$appAssetsDir = Join-Path $RepoRoot "app\assets"
New-Item -ItemType Directory -Force -Path $appAssetsDir | Out-Null
$appOut = Join-Path $appAssetsDir "index.html"

[System.IO.File]::WriteAllText($webOut, $webHtml, $utf8NoBom)
[System.IO.File]::WriteAllText($appOut, $appHtml, $utf8NoBom)

Write-Output "Bundled web/index.html ($($webHtml.Length) chars) & app/assets/index.html ($($appHtml.Length) chars) [v$VersionName]"
