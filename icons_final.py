"""PassNote 图标最终版：白底 + 蓝色倒置钥匙。

### 形状

参照模板的描边钥匙，上下倒转 180°：

```
      ╷╷        ← 两个齿（在柄的上端）
      ║
      ║         ← 柄
      ║
     ╭─╮
     │ │        ← 圆环（在下）
     ╰─╯
```

### 尺寸适配

16px 以下不用同一套参数——环太小、柄太长、齿太细，缩下来是
一团蓝雾，什么都认不出。所以小尺寸单独一版：

- 环放大（0.46L → 0.58L）
- 柄缩短
- 齿加粗并减到 2 个更宽的（避免 1px 线）

### 配色

白底 + `#1A73E8`（浅色主题的 accent）。这个蓝是 Material 的标准蓝，
在白色背景上对比度 4.6:1，够用。
"""
import os
from PIL import Image, ImageDraw

BG = (0xFF, 0xFF, 0xFF, 255)
BLUE = (0x1A, 0x73, 0xE8, 255)

# 相对脚本所在目录，不写死本机路径。
# 这样别人 clone 下来直接 python icons_final.py 就能跑。
_ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(_ROOT, "build-assets", "icons")
os.makedirs(OUT, exist_ok=True)


def draw_key(size: int, with_bg: bool = True, tiny: bool = False,
             margin: float = 0.15) -> Image.Image:
    SS = 12 if size <= 32 else 10
    S = size * SS
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    if with_bg:
        d.rounded_rectangle([0, 0, S - 1, S - 1],
                            radius=int(S * 0.22), fill=BG)

    L = S * (1 - 2 * margin)

    if tiny:
        # ---- 小尺寸：环大、柄短、齿粗 ----
        # 小尺寸同理：环细一点。但 16px 下太细会消失，
        # 所以只从 0.150 收到 0.128（保留可辨识度）。
        ring_d = L * 0.60
        ring_stroke = L * 0.128
        shaft_w = L * 0.132
        shaft_len = L * 0.40
        tooth_w = L * 0.135
        tooth_h = L * 0.090
        tooth_fracs = (0.04, 0.42)
    else:
        # 环描边从 0.098 收到 0.078：原来环像一个实心甜甜圈，
        # 视觉上「脚重」。细一点之后重心往上，和长柄平衡。
        ring_d = L * 0.46
        ring_stroke = L * 0.078
        shaft_w = L * 0.088      # 柄略加粗，避免看起来头重
        shaft_len = L * 0.54
        tooth_w = L * 0.090
        tooth_h = L * 0.054
        tooth_fracs = (0.06, 0.28)

    R = ring_d / 2
    r_in = R - ring_stroke
    cx = S / 2

    total_h = shaft_len + ring_d
    top = (S - total_h) / 2
    cy_head = top + shaft_len + R

    # 柄
    d.rectangle([cx - shaft_w / 2, top, cx + shaft_w / 2, cy_head], fill=BLUE)

    # 齿（柄上端，右侧）
    for frac in tooth_fracs:
        ty = top + shaft_len * frac
        d.rectangle([cx + shaft_w / 2 - 1, ty,
                     cx + shaft_w / 2 + tooth_w, ty + tooth_h], fill=BLUE)

    # 环
    d.ellipse([cx - R, cy_head - R, cx + R, cy_head + R], fill=BLUE)
    d.ellipse([cx - r_in, cy_head - r_in, cx + r_in, cy_head + r_in],
              fill=BG if with_bg else (0, 0, 0, 0))

    return img.resize((size, size), Image.LANCZOS)


def key_pixel(size: int) -> Image.Image:
    """
    16/24px 专用：按**整数像素网格**直接画，不用超采样。

    为什么：0.078L 的环描边在 16px 画布上只有 0.86 个像素，
    任何插值都会把它糊成一团蓝雾。直接画成 2px 宽的硬边反而清楚。
    """
    img = Image.new("RGBA", (size, size), BG)
    d = ImageDraw.Draw(img)

    if size == 16:
        # 上下各留 1px，总高 14
        d.ellipse([3, 6, 11, 14], fill=BLUE)      # 环外圈
        d.ellipse([5, 8, 9, 12], fill=BG)         # 挖空
        d.rectangle([6, 1, 7, 8], fill=BLUE)      # 柄
        d.rectangle([8, 2, 9, 3], fill=BLUE)      # 齿
    else:  # 24
        d.ellipse([4, 9, 20, 23], fill=BLUE)
        d.ellipse([7, 12, 17, 21], fill=BG)
        d.rectangle([10, 0, 13, 12], fill=BLUE)
        d.rectangle([14, 1, 17, 4], fill=BLUE)
        d.rectangle([14, 6, 17, 9], fill=BLUE)

    return img


def make(size: int, with_bg: bool = True) -> Image.Image:
    if size <= 24 and with_bg:
        return key_pixel(size)
    if size <= 24:
        return draw_key(size, with_bg, tiny=True, margin=0.11)
    if size <= 48:
        return draw_key(size, with_bg, tiny=True, margin=0.13)
    return draw_key(size, with_bg, margin=0.15)


def centered_foreground(size: int) -> Image.Image:
    """Android 自适应前景：透明底、按实际不透明区域精确居中。

    ### margin 0.25 是用户看图选的（第四档）

    手机上图标实际是 48dp 显示，比 PC 任务栏里那个 16px 大得多。
    大尺寸下钥匙太满会显得"顶到边"，需要更多留白透气。

    试过的档位和实测占比：
        PC 图标：      70.3%   ← 参照，不可照搬
        margin 0.19：  61%     ← 太大，用户否掉
        margin 0.21：  57%
        margin 0.23：  53%
        margin 0.25：  49%     ← 采用
        margin 0.27：  45%     ← 备选，再不行就用这个

    用户原话：「先应用第四个，如果不行再应用第五个」。

    ### 会不会被裁

    验证过：圆形裁切后钥匙上下余量充足。自适应图标的安全区是
    66/108，margin 0.19 时钥匙高度约 56%，远离裁切线。
    """
    img = draw_key(size, with_bg=False, margin=0.25)
    bbox = img.getbbox()
    if bbox is None:
        return img
    dx = size / 2 - (bbox[0] + bbox[2]) / 2
    dy = size / 2 - (bbox[1] + bbox[3]) / 2
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (int(round(dx)), int(round(dy))), img)
    return out


if __name__ == "__main__":
    # ---- Windows .ico ----
    ICO_SIZES = [16, 24, 32, 48, 64, 128, 256]
    frames = [make(s) for s in ICO_SIZES]
    frames[-1].save(os.path.join(OUT, "PassNote.ico"), format="ICO",
                    sizes=[(s, s) for s in ICO_SIZES])
    for s, f in zip(ICO_SIZES, frames):
        f.save(os.path.join(OUT, f"win-{s}.png"))
    print(f"  Windows: {ICO_SIZES}")

    # ---- Android ----
    DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96,
                 "xxhdpi": 144, "xxxhdpi": 192}
    RES = os.path.join(_ROOT, "android", "src", "main", "res")

    for density, size in DENSITIES.items():
        dd = os.path.join(RES, f"mipmap-{density}")
        os.makedirs(dd, exist_ok=True)

        make(size).save(os.path.join(dd, "ic_launcher.png"))

        circle = make(size)
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse([0, 0, size - 1, size - 1], fill=255)
        rounded = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        rounded.paste(circle, (0, 0), mask)
        rounded.save(os.path.join(dd, "ic_launcher_round.png"))

        centered_foreground(int(size * 108 / 48)).save(
            os.path.join(dd, "ic_launcher_foreground.png"))
    print(f"  Android: 5 个密度")

    # ---- 桌面窗口图标 ----
    desk = os.path.join(_ROOT, "desktop", "src", "main", "resources")
    os.makedirs(desk, exist_ok=True)
    make(256).save(os.path.join(desk, "icon.png"))
    print(f"  桌面: icon.png")

    # ---- 预览 ----
    fg = Image.open(os.path.join(RES, "mipmap-xxxhdpi",
                                 "ic_launcher_foreground.png")).convert("RGBA")
    S = fg.size[0]
    comp = Image.alpha_composite(Image.new("RGBA", (S, S), BG), fg)
    for name, shape in [("circle", "c"), ("square", "s")]:
        m = Image.new("L", (S, S), 0)
        if shape == "c":
            ImageDraw.Draw(m).ellipse([0, 0, S - 1, S - 1], fill=255)
        else:
            ImageDraw.Draw(m).rounded_rectangle(
                [0, 0, S - 1, S - 1], radius=int(S * 0.24), fill=255)
        p = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        p.paste(comp, (0, 0), m)
        p.save(os.path.join(OUT, f"android-{name}-preview.png"))
    print("  预览已生成")
