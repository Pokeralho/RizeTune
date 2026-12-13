"""Prepare the files of a GitHub release from the CI build artifacts (run by .github/workflows/release.yml).

  python .github/scripts/release-manifests.py --version 0.1.0 --tag v0.1.0 --repo Pokeralho/RizeTune --dir dist

- renames the desktop bundles to URL-friendly names ("RizeTune Local_0.1.0_x64-setup.exe" -> "RizeTune-Local_0.1.0_x64-setup.exe")
- writes the Tauri updater manifests polled by the desktop apps:
    latest.json        (RizeTune, thin client)     latest-local.json  (RizeTune Local)
- removes .sig files that no updater manifest uses (e.g. .deb.sig)
The Android feeds (android.json / android-local.json) are written by the Android build job itself."""
import argparse, datetime, json, pathlib, sys

ap = argparse.ArgumentParser()
ap.add_argument('--version', required=True)
ap.add_argument('--tag', required=True)
ap.add_argument('--repo', required=True)
ap.add_argument('--dir', required=True)
ap.add_argument('--notes', default='')
a = ap.parse_args()

d = pathlib.Path(a.dir)
# the desktop artifacts keep their bundle folders (nsis/, appimage/, deb/): bring every file to the top level
for f in sorted(d.rglob('*')):
    if f.is_file() and f.parent != d:
        if (d / f.name).exists():
            sys.exit(f'duplicate release file name: {f.name}')
        f.rename(d / f.name)
for sub in sorted((x for x in d.rglob('*') if x.is_dir()), key=lambda x: len(x.parts), reverse=True):
    sub.rmdir()
base = f'https://github.com/{a.repo}/releases/download/{a.tag}/'
# one naming scheme on every OS: Windows keeps the product name ("RizeTune Local_…"), Linux slugs it ("rize-tune-local_…")
PREFIXES = {'RizeTune Local_': 'RizeTune-Local_', 'rize-tune-local_': 'RizeTune-Local_', 'rize-tune_': 'RizeTune_', 'rizetune_': 'RizeTune_'}
for f in list(d.iterdir()):
    for old, new in PREFIXES.items():
        if f.name.startswith(old):
            f.rename(f.with_name(new + f.name[len(old):]))
            break

now = datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
used_sigs = set()
for local, manifest in ((False, 'latest.json'), (True, 'latest-local.json')):
    platforms = {}
    for platform, suffix in (('windows-x86_64', '_x64-setup.exe'), ('linux-x86_64', '_amd64.AppImage')):
        name = f'RizeTune{"-Local" if local else ""}_{a.version}{suffix}'
        bundle, sig = d / name, d / (name + '.sig')
        if not bundle.exists() or not sig.exists():
            print(f'warning: {name} (or its .sig) missing: {platform} left out of {manifest}', file=sys.stderr)
            continue
        platforms[platform] = {'signature': sig.read_text(encoding='utf-8').strip(), 'url': base + name}
        used_sigs.add(sig.name)
    if not platforms:
        sys.exit(f'no signed desktop bundles found for {manifest}')
    (d / manifest).write_text(json.dumps({'version': a.version, 'notes': a.notes, 'pub_date': now, 'platforms': platforms},
                                         ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(manifest, sorted(platforms))

for f in d.glob('*.sig'):
    if f.name not in used_sigs:
        f.unlink()
print('\n'.join(sorted(p.name for p in d.iterdir())))
