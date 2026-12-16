"""사이드런처 앱 아이콘: 가로로 긴 화면, 오른쪽 1/3 칸에 단순한 계기판.
python tools/make_icon.py  -> app/res/drawable-*dpi/ic_launcher.png"""
import math, os
from PIL import Image, ImageDraw

S = 1024  # draw big, then downscale for smooth edges
TEAL, FRAME, LEFT, PANEL, WHITE = (47, 211, 196), (138, 150, 163), (24, 31, 40), (14, 20, 27), (232, 237, 242)

def draw():
    im = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    w, h = int(S * 0.94), int(S * 0.60)              # screen ~1.8:1 (1920x720 squashed to stay readable)
    x0, y0 = (S - w) // 2, (S - h) // 2
    x1, y1 = x0 + w, y0 + h
    r = int(S * 0.07)
    d.rounded_rectangle((x0, y0, x1, y1), r, fill=PANEL, outline=FRAME, width=int(S * 0.035))
    pad = int(S * 0.045)
    split = x0 + int(w * 2 / 3)
    # left 2/3: the phone screen (Android Auto), a plain area
    d.rounded_rectangle((x0 + pad, y0 + pad, split - pad // 2, y1 - pad), int(r * 0.6), fill=(44, 54, 66))
    # right 1/3: the side panel with a gauge
    cx, cy = (split + x1) / 2, (y0 + y1) / 2 + S * 0.02
    rad = min(x1 - split, h) * 0.40
    box = (cx - rad, cy - rad, cx + rad, cy + rad)
    lw = int(S * 0.055)
    d.arc(box, 135, 405, fill=(58, 68, 80), width=lw)
    d.arc(box, 135, 300, fill=TEAL, width=lw)
    a = math.radians(300)
    d.line([(cx, cy), (cx + rad * 0.78 * math.cos(a), cy + rad * 0.78 * math.sin(a))], fill=WHITE, width=int(S * 0.028))
    hub = S * 0.026
    d.ellipse((cx - hub, cy - hub, cx + hub, cy + hub), fill=WHITE)
    return im

if __name__ == "__main__":
    root = os.path.join(os.path.dirname(__file__), "..", "app", "res")
    big = draw()
    for q, px in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144)):
        out = os.path.join(root, "drawable-" + q)
        os.makedirs(out, exist_ok=True)
        big.resize((px, px), Image.LANCZOS).save(os.path.join(out, "ic_launcher.png"), optimize=True)
    big.resize((256, 256), Image.LANCZOS).save("/tmp/sidelauncher_icon_preview.png")
    print("ok")
