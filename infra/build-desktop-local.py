"""Assemble apps/desktop/dist-local: the RizeTune Local web app bundled inside the desktop app (works offline,
no server). The web sources are copied as they are; the Local page is generated into the copy, so apps/web is
never modified. Then, in apps/desktop:
    RM_LOCAL=1 npx tauri build --config src-tauri/tauri.local.conf.json
(PowerShell: $env:RM_LOCAL = "1"; npx tauri build --config src-tauri/tauri.local.conf.json)"""
import importlib.util, pathlib, shutil

root = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location('build_local_web', root / 'infra' / 'build-local-web.py')
blw = importlib.util.module_from_spec(spec)
spec.loader.exec_module(blw)

web, out = root / 'apps' / 'web', root / 'apps' / 'desktop' / 'dist-local'
shutil.rmtree(out, ignore_errors=True)
shutil.copytree(web, out, ignore=shutil.ignore_patterns('downloads', 'node_modules', '*.apk', '*.exe', '*.AppImage', '*.deb'))
blw.build(out / 'local')
# the desktop app opens index.html: serve the Local page there
(out / 'index.html').write_text((out / 'local' / 'index.html').read_text(encoding='utf-8'), encoding='utf-8', newline='\n')
shutil.copy(root / 'packages' / 'design-tokens' / 'tokens.css', out / 'tokens.css')
print('assembled', out, sum(1 for _ in out.rglob('*')), 'files')
