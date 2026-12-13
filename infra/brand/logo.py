"""RizeTune logo: nine equalizer bars whose outline is a kakugan's almond, with the pupil cut out of the middle.

Writes the SVG sources (packages/brand/*.svg, apps/web/assets/logo.svg) and the inline markup used in
apps/web/index.html. Rasters (PNG for web, desktop and Android) come from infra/brand/render.mjs.

    python infra/brand/logo.py
"""
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
INK, HI, LO = '#0b0a0a', '#ff2a44', '#9e0c20'
STEP, W, H, SPAN, PUPIL, N = 50, 26, 150, 232, 56, 4   # bar spacing / width, eye half-height / half-width, pupil radius


def bars():
    """[(x, y1, y2)] in a 512 box: heights follow the eye's lids; bars crossing the pupil are split around it."""
    out, cap = [], W / 2
    for i in range(-N, N + 1):
        dx = i * STEP
        h = H * (1 - (dx / SPAN) ** 2)
        x = 256 + dx
        if abs(dx) < PUPIL:
            yp = math.sqrt(PUPIL * PUPIL - dx * dx)
            out += [(x, 256 - h + cap, 256 - yp - 6 - cap), (x, 256 + yp + 6 + cap, 256 + h - cap)]
        else:
            out.append((x, 256 - h + cap, 256 + h - cap))
    return out


def lines(stroke):
    f = lambda v: f'{v:.1f}'.rstrip('0').rstrip('.')
    return ''.join(f'<line x1="{x}" y1="{f(a)}" x2="{x}" y2="{f(b)}"{stroke}/>' for x, a, b in bars())


GRAD = (f'<linearGradient id="{{id}}" gradientUnits="userSpaceOnUse" x1="0" y1="106" x2="0" y2="406">'
        f'<stop offset="0" stop-color="{HI}"/><stop offset="1" stop-color="{LO}"/></linearGradient>')


def svg(bg=None, rx=0):
    tile = f'<rect width="512" height="512"{f" rx={chr(34)}{rx}{chr(34)}" if rx else ""} fill="{bg}"/>' if bg else ''
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" role="img" aria-label="RizeTune">\n'
            '  <!-- RizeTune: equalizer bars drawing a kakugan, the pupil cut out of the middle -->\n'
            f'  <defs>{GRAD.format(id="rt")}</defs>{tile}\n'
            f'  <g stroke="url(#rt)" stroke-width="{W}" stroke-linecap="round">{lines("")}</g>\n</svg>\n')


def inline(cls, gid):
    """Markup for the app: colors from CSS variables (--logo-hi / --logo-lo), so themes recolor it."""
    g = (f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="0" y1="106" x2="0" y2="406">'
         f'<stop offset="0" class="hi"/><stop offset="1" class="lo"/></linearGradient>')
    return (f'<svg class="{cls}" viewBox="0 0 512 512" aria-hidden="true"><defs>{g}</defs>'
            f'<g class="bars" stroke="url(#{gid})" stroke-width="{W}" stroke-linecap="round">{lines("")}</g></svg>')


if __name__ == '__main__':
    out = {
        'packages/brand/mark.svg': svg(),                 # transparent
        'packages/brand/logo.svg': svg(INK),              # full bleed: OS icon masks round the corners
        'packages/brand/icon.svg': svg(INK, rx=112),      # rounded app tile
        'apps/web/assets/logo.svg': svg(INK),
    }
    for rel, text in out.items():
        (ROOT / rel).write_text(text, encoding='utf-8', newline='\n')
        print('wrote', rel)
    (ROOT / 'packages/brand/inline.html').write_text(inline('rt-logo', 'rt-lg') + '\n', encoding='utf-8', newline='\n')
    print('wrote packages/brand/inline.html')
