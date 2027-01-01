"""Makes the fonts and pictures used by the program and the app. Needs fonttools, brotli and Pillow.

python3 build.py CJK_THIN CJK_TEXT MONA

CJK_THIN and CJK_TEXT are static narrow cuts of Chiron GoRound TC (weights 250 and 380), MONA is the
variable Latin file of Mona Sans. Only the characters that appear in the sources are kept, so run
this again after changing any text.
"""
import io, pathlib, re, sys
from fontTools import subset
from fontTools.merge import Merger
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont
from PIL import Image, ImageDraw, ImageFont

HERE = pathlib.Path(__file__).parent
ROOT = HERE.parent
WEB, RES = ROOT / 'web' / 'a', ROOT / 'android/app/src/main/res'
CREAM, ICE, SKY, STEEL, BLUE, DEEP, NAVY = '#f3ebdc', '#d0e0e6', '#a6c5dd', '#8ca2ca', '#44659c', '#214b70', '#1a2641'


def letters():
    files = [*ROOT.glob('web/*.html'), *ROOT.glob('*.go'), *ROOT.glob('android/app/src/main/java/**/*.java'),
             *ROOT.glob('android/app/src/main/res/values/*.xml'), HERE / 'build.py']
    found = set(''.join(f.read_text('utf8') for f in files))
    return ''.join(sorted(c for c in found if 0x2014 <= ord(c) <= 0x2027 or 0x3000 <= ord(c) <= 0x9fff or 0xff00 <= ord(c) <= 0xff65))


def cut(font, text):
    o = subset.Options()
    o.layout_features = ['kern', 'liga', 'calt', 'ccmp', 'locl', 'mark', 'mkmk', 'tnum', 'palt']
    o.notdef_outline, o.hinting, o.name_IDs = True, False, [0, 13, 14]
    s = subset.Subsetter(o)
    s.populate(text=text)
    s.subset(font)
    return font


def font(name, cjk, mona, weight, width):
    latin = instantiateVariableFont(TTFont(mona), {'wght': weight, 'wdth': width})
    latin = cut(latin, ''.join(map(chr, range(0x20, 0x7f))) + '°×·')
    parts = []
    for f in (latin, cut(TTFont(cjk), letters())):
        for t in ('GDEF', 'GPOS', 'GSUB', 'STAT', 'DSIG', 'vhea', 'vmtx', 'VORG', 'BASE', 'avar', 'HVAR', 'MVAR', 'gasp', 'meta'):
            if t in f:
                del f[t]
        f.flavor = None
        b = io.BytesIO()
        f.save(b)
        b.seek(0)
        parts.append(b)
    out = Merger().merge(parts)
    for i in (1, 3, 4, 16):
        out['name'].setName(name, i, 3, 1, 0x409)
    out['name'].setName(name.replace(' ', ''), 6, 3, 1, 0x409)
    for t, a, d in (('hhea', 'ascent', 'descent'), ('OS/2', 'sTypoAscender', 'sTypoDescender')):
        setattr(out[t], a, 930)
        setattr(out[t], d, -230)
    out['hhea'].lineGap = out['OS/2'].sTypoLineGap = 0
    out['OS/2'].usWinAscent, out['OS/2'].usWinDescent = 930, 230
    return out


def lines(size, figure, ground, ink, pitch, zoom=1.0, at=(.5, .5), put=(.5, .5), wash=.2, over=3, shade=False, iris=None):
    """A sculpture drawn in horizontal lines: thick where the light falls, or with shade where it does not."""
    w, h = (v * over for v in size)
    p = pitch * over
    src = Image.open(HERE / 'figures' / figure).convert('L')
    k = max(w / src.width, h / src.height) * zoom
    big = src.resize((round(src.width * k), round(src.height * k)), Image.LANCZOS)
    plate = Image.new('L', (w, h))
    plate.paste(big, (round(w * put[0] - big.width * at[0]), round(h * put[1] - big.height * at[1])))
    if iris:  # the stone eye gets a pupil, or it is hard to read when small
        x, y, r = w * put[0], h * put[1], w * iris
        e = ImageDraw.Draw(plate)
        e.ellipse((x - r, y - r, x + r, y + r), fill=70)
        e.ellipse((x - r * .5, y - r * .5, x + r * .5, y + r * .5), fill=0)
        e.ellipse((x - r * .55, y - r * .7, x - r * .1, y - r * .25), fill=255)
    if shade:  # dark ink on a light block
        plate = plate.point(lambda v: 0 if v < 10 else int((1 - (v / 255) ** .8) * 235 + 8))
    out = Image.new('RGB', (w, h), ground)
    out.paste(Image.new('RGB', (w, h), ink), mask=plate.point(lambda v: int(v * wash)))
    d = ImageDraw.Draw(out)
    step = max(1, p // 2)
    small = plate.resize((w // step + 2, h // p + 1), Image.BOX)
    for r in range(small.height):
        y = (r + .5) * p
        half = [max(.02, small.getpixel((c, r)) / 255) * p * .46 for c in range(small.width)]
        d.polygon([(c * step, y - v) for c, v in enumerate(half)] + [(c * step, y + v) for c, v in reversed(list(enumerate(half)))], fill=ink)
    return out.resize(size, Image.LANCZOS)


def card(thin, head, figure, ground, ink, word, side, tone):
    """What other programs show while there is no live picture. Flat blocks with a cream gap."""
    im = Image.new('RGB', (1280, 720), CREAM)
    im.paste(lines((812, 720), figure, ground, ink, 8, **head), (0, 0))
    im.paste(side, (820, 0))
    d = ImageDraw.Draw(im)
    d.rectangle((820, 428, 1280, 720), fill=tone)
    d.text((1050, 566), word, font=ImageFont.truetype(thin, 118), fill=NAVY if tone != NAVY else CREAM, anchor='mm')
    return im


def icon(size, radius=.18):
    im = lines((size, size), 'eyes.webp', BLUE, CREAM, size // 24, zoom=3.6, at=(.376, .5157), wash=.45, over=4, iris=.145).convert('RGBA')
    d = ImageDraw.Draw(im)
    mask = Image.new('L', (size * 4, size * 4))
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size * 4 - 1, size * 4 - 1), size * 4 * radius, fill=255)
    im.putalpha(mask.resize((size, size), Image.LANCZOS))
    return im


if __name__ == '__main__':
    thin, text, mona = sys.argv[1:]
    for name, file, cjk, weight, width in (('PhoneCam Thin', 'thin', thin, 250, 75), ('PhoneCam Text', 'text', text, 430, 84)):
        f = font(name, cjk, mona, weight, width)
        f.save(RES / f'font/{file}.ttf')
        f.flavor = 'woff2'
        f.save(WEB / f'{file}.woff2')
    ttf = str(RES / 'font/thin.ttf')
    brow = lines((460, 420), 'hand.webp', ICE, BLUE, 8, zoom=.92, wash=.3, shade=True)
    card(ttf, dict(zoom=1.05, at=(.5, .46)), 'medusa.webp', BLUE, CREAM, '等待手機', brow, SKY).save(ROOT / 'assets/waiting.jpg', quality=92, subsampling=2)
    rest = lines((460, 420), 'hand.webp', STEEL, NAVY, 8, zoom=.92, wash=.3, shade=True)
    card(ttf, dict(zoom=1.0, at=(.5, .27)), 'mourner.webp', NAVY, '#9fb6da', '已暫停', rest, ICE).save(ROOT / 'assets/paused.jpg', quality=92, subsampling=2)
    icon(256).save(ROOT / 'assets/icon.png')
    icon(256).save(ROOT / 'winres/icon.png')
    lines((432, 432), 'eyes.webp', BLUE, CREAM, 12, zoom=2.5, at=(.376, .5157), wash=.45, iris=.1).save(RES / 'drawable-xxxhdpi/front.png')
    for n in ('eyes', 'eyes-lid', 'hand', 'brow'):
        (WEB / f'{n}.webp').write_bytes((HERE / f'figures/{n}.webp').read_bytes())
    (RES / 'drawable-nodpi/head.webp').write_bytes((HERE / 'figures/archaic.webp').read_bytes())
