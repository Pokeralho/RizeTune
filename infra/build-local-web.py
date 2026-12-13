"""Generate the RizeTune Local (web) page from the main index.html, so both editions share one UI.
Run after changing apps/web/index.html and commit the result:
    python infra/build-local-web.py            -> apps/web/local/index.html + manifest.webmanifest
    python infra/build-local-web.py OUT_DIR    -> writes the two files into OUT_DIR instead (used by desktop builds)"""
import json, pathlib, re, sys

WEB = pathlib.Path(__file__).resolve().parent.parent / 'apps' / 'web'
DESCRIPTION = 'Sua rádio com as músicas do seu aparelho: sem conta, sem servidor.'


def render(html: str) -> str:
    html = html.replace('<title>RizeTune</title>', f'<title>RizeTune Local</title>\n<meta name="description" content="{DESCRIPTION}">')
    html = html.replace('<link rel="manifest" href="/manifest.webmanifest">', '<link rel="manifest" href="/local/manifest.webmanifest">')
    # social tabs need the shared server
    html = re.sub(r'\s*<a href="#/(chat|people)"[^\n]*</a>', '', html)
    # the social hub (Anteiku) only keeps Rize Recap offline
    html = re.sub(r'<span>(Estação|Anteiku)</span>', '<span>Recap</span>', html)
    html = re.sub(r'</svg>(Estação|Anteiku)</a>', '</svg>Recap</a>', html)
    # a page may carry a cache-buster (?v=…) on app.js
    html = re.sub(r'<script src="/js/app\.js(\?v=\d+)?" type="module"></script>',
                  lambda m: '<script src="/local/shim.js"></script>\n' + m.group(0), html, count=1)
    assert '/local/shim.js' in html and '#/chat' not in html, 'apps/web/index.html changed shape: update infra/build-local-web.py'
    return html


MANIFEST = {
    'name': 'RizeTune Local', 'short_name': 'RizeTune Local', 'id': '/local/', 'start_url': '/local/', 'scope': '/local/',
    'description': DESCRIPTION, 'display': 'standalone', 'background_color': '#0b0a0a', 'theme_color': '#0b0a0a',
    'icons': [{'src': '/assets/icon-192.png', 'sizes': '192x192', 'type': 'image/png'},
              {'src': '/assets/icon-512-maskable.png', 'sizes': '512x512', 'type': 'image/png', 'purpose': 'maskable any'}],
}


def build(out: pathlib.Path) -> None:
    out.mkdir(parents=True, exist_ok=True)
    (out / 'index.html').write_text(render((WEB / 'index.html').read_text(encoding='utf-8')), encoding='utf-8', newline='\n')
    (out / 'manifest.webmanifest').write_text(json.dumps(MANIFEST, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


if __name__ == '__main__':
    target = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else WEB / 'local'
    build(target)
    print('built', target / 'index.html')
