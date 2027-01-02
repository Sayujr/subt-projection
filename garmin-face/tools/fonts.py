"""Makes the face's bitmap fonts out of Chakra Petch (SIL Open Font License, see resources/fonts/OFL.txt).
Use: python3 tools/fonts.py ChakraPetch-Bold.ttf ChakraPetch-SemiBold.ttf"""
import sys, os
from PIL import Image, ImageDraw, ImageFont
BOLD, SEMI = sys.argv[1:3]
TXT = ''.join(chr(c) for c in range(32, 127)) + '°×'
DIG = '0123456789'
here = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')

def make(out, name, ttf, px, chars, cell=None):
    f = ImageFont.truetype(ttf, 200); asc, desc = f.getmetrics(); S = px / 200.0
    line = round((asc + desc) * S); gl = []
    for ch in chars:
        adv = f.getlength(ch); W = int(adv) + 80
        im = Image.new('L', (W, asc + desc), 0); ImageDraw.Draw(im).text((40, 0), ch, font=f, fill=255)
        if cell:   # every digit gets the same room, so the time never jumps
            bb = im.getbbox(); g = im.crop((bb[0], 0, bb[2], asc + desc)); w = bb[2] - bb[0]; to = min(cell * 0.9, w * S * 1.06) if ch != '1' else w * S * 1.06
            g = g.resize((max(1, round(to)), line), Image.LANCZOS); gl.append((ch, g, round((cell - g.width) / 2), round(cell)))
        else:
            g = im.resize((max(1, round(W * S)), line), Image.LANCZOS); bb = g.getbbox()
            if bb is None: gl.append((ch, Image.new('L', (1, line), 0), 0, round(adv * S))); continue
            gl.append((ch, g.crop((bb[0], 0, bb[2], line)), bb[0] - round(40 * S), round(adv * S)))
    wide = 512 if px > 40 else 256; x = y = 0; pos = []
    for ch, g, xo, a in gl:
        if x + g.width + 1 > wide: x = 0; y += line + 1
        pos.append((x, y)); x += g.width + 1
    sheet = Image.new('L', (wide, y + line + 1), 0)
    for (ch, g, xo, a), p in zip(gl, pos): sheet.paste(g, p)
    d = os.path.join(here, out, 'fonts'); os.makedirs(d, exist_ok=True); sheet.save(os.path.join(d, name + '.png'))
    with open(os.path.join(d, name + '.fnt'), 'w') as o:
        o.write(f'info face="{name}" size={round(px)} bold=0 italic=0 charset="" unicode=1 stretchH=100 smooth=1 aa=1 padding=0,0,0,0 spacing=1,1 outline=0\n')
        o.write(f'common lineHeight={line} base={round(asc * S)} scaleW={sheet.width} scaleH={sheet.height} pages=1 packed=0 alphaChnl=0 redChnl=0 greenChnl=0 blueChnl=0\n')
        o.write(f'page id=0 file="{name}.png"\nchars count={len(gl)}\n')
        for (ch, g, xo, a), (px_, py) in zip(gl, pos):
            o.write(f'char id={ord(ch)} x={px_} y={py} width={g.width} height={line} xoffset={xo} yoffset=0 xadvance={a} page=0 chnl=15\n')

for out, W in (('resources', 454), ('resources-fenix843mm', 416)):
    k = W / 860 * 0.79
    make(out, 'big', BOLD, 212 * k, DIG, 117 * k); make(out, 'mid', SEMI, 70 * k, DIG)
    make(out, 'small', BOLD, 43 * k, TXT); make(out, 'slot', SEMI, 40 * k, TXT)
