#!/bin/bash
# 将 web/src/ 模块化源码合并为 web/index.html 与 app/assets/index.html
set -e
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VERSION_NAME="${1:-1.1.0}"

python3 - "$REPO_ROOT" "$VERSION_NAME" <<'PY'
import sys, os, glob

root, ver = sys.argv[1], sys.argv[2]
src = os.path.join(root, 'web', 'src')
tpl = open(os.path.join(src, 'template.html'), encoding='utf-8').read()
css = open(os.path.join(src, 'styles.css'), encoding='utf-8').read()
js_files = sorted(glob.glob(os.path.join(src, 'js', '*.js')))
js = '\n\n'.join(open(f, encoding='utf-8').read() for f in js_files).replace('__APP_VERSION__', ver)

web_head = '<link rel="manifest" href="manifest.webmanifest">\n<link rel="apple-touch-icon" href="icon-192.png">'
web_sw = "if ('serviceWorker' in navigator && location.protocol.indexOf('http') === 0) navigator.serviceWorker.register('sw.js').catch(() => {});"

web_html = tpl.replace('<!--__HEAD_LINKS__-->', web_head).replace('/*__INLINE_CSS__*/', css).replace('/*__INLINE_JS__*/', js.replace('/*__SW_REGISTER__*/', web_sw))
app_html = tpl.replace('<!--__HEAD_LINKS__-->', '').replace('/*__INLINE_CSS__*/', css).replace('/*__INLINE_JS__*/', js.replace('/*__SW_REGISTER__*/', ''))

open(os.path.join(root, 'web', 'index.html'), 'w', encoding='utf-8').write(web_html)
os.makedirs(os.path.join(root, 'app', 'assets'), exist_ok=True)
open(os.path.join(root, 'app', 'assets', 'index.html'), 'w', encoding='utf-8').write(app_html)
print(f"Bundled web/index.html ({len(web_html)}) & app/assets/index.html ({len(app_html)}) [v{ver}]")
PY

