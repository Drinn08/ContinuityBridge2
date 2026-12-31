#!/usr/bin/env python3
"""
Власний піксельний котик для CatPix: сам малює спрайт-лист (без чужих ресурсів).
Тіло з кісток (тулуб, голова, чотири лапи з двох суглобів, хвіст), кожен кадр малюється у
великому розмірі без згладжування, зводиться до пікселів (домінантний колір клітинки), потім
додається темний контур і світла окантовка для темного фону. Колір - лише п'ять умовних відтінків
(палітра), яку програма міняє на шубку (Рудик, Димок, Нічка, Сніжок).

Запуск: python3 tools/gen_cat_sprites.py <папка виходу>
Дає cat.png (лист) і cat.json (назви, кадри, швидкість, крок).
"""
import json
import math
import sys
from PIL import Image, ImageDraw

SS = 8                     # у скільки разів малюємо більше, ніж фінальні пікселі
U = 0.62                   # одиниць малюнка на піксель
W, H = 58, 40              # розмір кадру в пікселях
GX, GY = 28, 34            # де в кадрі стоять лапи (земля)

# Умовні кольори, які програма замінює на шубку
FUR = (243, 162, 79)
STRIPE = (214, 122, 43)
LIGHT = (255, 244, 230)
IRIS = (140, 198, 63)
PINK = (240, 143, 160)
INK = (43, 36, 48)
FAR = (175, 117, 57)       # дальні лапи: темніша шубка
RIM = (255, 255, 255)
PUPIL = (20, 16, 24)

TAU = math.pi


def lerp(a, b, t):
    return a + (b - a) * t


def smooth(t):
    t = max(0.0, min(1.0, t))
    return t * t * (3 - 2 * t)


class Canvas:
    def __init__(self):
        self.im = Image.new("RGBA", (W * SS, H * SS), (0, 0, 0, 0))
        self.d = ImageDraw.Draw(self.im)

    def p(self, x, y):
        return ((GX + x * U) * SS, (GY + y * U) * SS)

    def ellipse(self, cx, cy, rx, ry, rot, color, n=36):
        pts = []
        for i in range(n):
            a = 2 * TAU * i / n
            ex, ey = rx * math.cos(a), ry * math.sin(a)
            x = cx + ex * math.cos(rot) - ey * math.sin(rot)
            y = cy + ex * math.sin(rot) + ey * math.cos(rot)
            pts.append(self.p(x, y))
        self.d.polygon(pts, fill=color)

    def line(self, pts, width, color):
        q = [self.p(x, y) for x, y in pts]
        w = max(1, int(width * U * SS))
        self.d.line(q, fill=color, width=w, joint="curve")
        r = w / 2
        for x, y in (q[0], q[-1]):
            self.d.ellipse([x - r, y - r, x + r, y + r], fill=color)

    def poly(self, pts, color):
        self.d.polygon([self.p(x, y) for x, y in pts], fill=color)

    def circle(self, cx, cy, r, color):
        self.ellipse(cx, cy, r, r, 0, color)


def ik(hx, hy, tx, ty, l1, l2, sgn):
    dx, dy = tx - hx, ty - hy
    d = max(0.001, math.hypot(dx, dy))
    dd = min(max(d, abs(l1 - l2) + 0.05), l1 + l2 - 0.05)
    ux, uy = dx / d, dy / d
    fx, fy = hx + ux * dd, hy + uy * dd
    a = math.acos(max(-1, min(1, (l1 * l1 + dd * dd - l2 * l2) / (2 * l1 * dd)))) * sgn
    ca, sa = math.cos(a), math.sin(a)
    return (hx + (ux * ca - uy * sa) * l1, hy + (ux * sa + uy * ca) * l1), (fx, fy)


# Пози: hip, shoulder, стопи LF RF LH RH, хвіст (кут, розмах, вигин)
POSES = {
    "stand": dict(h=(-9, -16.5), s=(9, -16.5), f=[(10, 0), (7, 0), (-8, 0), (-11, 0)], tail=(TAU + 0.75, 0.25, 0.05)),
    "sit": dict(h=(-9, -8), s=(5, -17.5), f=[(8, 0), (11, 0), (-2, 0), (-5, 0)], tail=(TAU - 0.6, 0.15, 0.12)),
    "crouch": dict(h=(-10, -15), s=(8, -8.5), f=[(14, 0), (17, 0), (-7, 0), (-10, 0)], tail=(TAU + 0.1, 0.5, 0.0)),
    "loaf": dict(h=(-10, -8.5), s=(8, -9.5), f=[(15, 0), (18, 0), (-3, 0), (-6, 0)], tail=(TAU - 0.5, 0.08, 0.22)),
    "bow": dict(h=(-10, -21), s=(9, -8), f=[(17, 0), (20, 0), (-9, 0), (-12, 0)], tail=(TAU + 1.1, 0.2, 0.0)),
    "air": dict(h=(-9, -13), s=(9, -13), f=[(15, -6), (18, -4), (-12, -5), (-9, -6)], tail=(TAU + 0.3, 0.1, 0.0)),
    "lunge": dict(h=(-6, -17), s=(14, -14), f=[(22, -2), (18, -6), (-12, -1), (-8, -2)], tail=(TAU + 0.25, 0.2, 0.0)),
    "rise": dict(h=(-11, -17), s=(10, -21), f=[(14, -8), (17, -9), (-9, -3), (-13, -2)], tail=(TAU + 0.5, 0.2, 0.0)),
    "fall": dict(h=(-8, -16), s=(11, -13), f=[(17, -6), (20, -4), (-5, -7), (-9, -6)], tail=(TAU + 0.9, 0.2, 0.0)),
    "reach": dict(h=(-9, -8), s=(6, -19), f=[(8, 0), (11, 0), (-2, 0), (-5, 0)], tail=(TAU - 0.6, 0.15, 0.12)),
}


def blend(a, b, t):
    return dict(
        h=(lerp(a["h"][0], b["h"][0], t), lerp(a["h"][1], b["h"][1], t)),
        s=(lerp(a["s"][0], b["s"][0], t), lerp(a["s"][1], b["s"][1], t)),
        f=[(lerp(a["f"][i][0], b["f"][i][0], t), lerp(a["f"][i][1], b["f"][i][1], t)) for i in range(4)],
        tail=tuple(lerp(a["tail"][i], b["tail"][i], t) for i in range(3)),
    )


ANCHORS = [10, 7, -8, -11]
OFFS = [0.25, 0.75, 0.0, 0.5]


def gait_feet(g, stride, lift, run=False):
    feet = []
    for i in range(4):
        p = (g + OFFS[i]) % 1.0
        stance = 0.6 if not run else 0.42
        if p < stance:
            u = p / stance
            feet.append((ANCHORS[i] + stride * (1 - 2 * u), 0.0))
        else:
            u = (p - stance) / (1 - stance)
            e = smooth(u)
            feet.append((ANCHORS[i] + stride * (-1 + 2 * e), -lift * math.sin(u * TAU)))
    return feet


def draw_cat(c, pose, t=0.0, look=(0, 0), down=0.0, closed=0.0, ear=0.0, paw=None, breathe=0.0, bodyrot=0.0,
             yoff=0.0, tailphase=0.0, mouth=0.0, flip_body=0.0):
    hx, hy = pose["h"]
    sx, sy = pose["s"]
    hy += yoff
    sy += yoff
    feet = [list(f) for f in pose["f"]]
    for i in range(4):
        feet[i][1] += yoff if feet[i][1] < -0.01 else 0
    if paw:                                  # (індекс лапи, x, y): лапу веде сценка
        feet[paw[0]] = [paw[1], paw[2]]
    # Хвіст
    ang, amp, curl = pose["tail"]
    tx, ty = hx - 6, hy - 1.5
    pts = [(tx, ty)]
    n = 8
    for i in range(n):
        a = ang + i * curl + math.sin(tailphase - i * 0.6) * amp * (0.3 + i / n)
        tx += math.cos(a) * 3.1
        ty += math.sin(a) * 3.1
        pts.append((tx, ty))
    for i in range(n):
        col = STRIPE if (i % 2 == 1 or i == n - 1) else FUR
        c.line([pts[i], pts[i + 1]], 4.6 - i * 0.25, col)

    def leg(i, hipx, hipy, front, col, paw_col):
        k, f = ik(hipx, hipy, feet[i][0], feet[i][1], 7.5 if front else 9, 8.5 if front else 8, 1 if front else -1)
        c.line([(hipx, hipy), k, f], 3.8 if front else 4.4, col)
        c.ellipse(f[0] + 0.4, f[1] - 0.4, 2.7, 1.6, 0, paw_col)

    leg(3, hx + 1.5, hy + 3, False, FAR, FAR)
    leg(1, sx + 0.5, sy + 3, True, FAR, FAR)
    # Тулуб
    mx, my = (hx + sx) / 2, (hy + sy) / 2
    ln = math.hypot(sx - hx, sy - hy)
    rot = math.atan2(sy - hy, sx - hx) + bodyrot
    rx, ry = ln / 2 + 8, 8.2 * (1 + breathe)
    c.ellipse(mx, my, rx, ry, rot, FUR)
    c.ellipse(mx + math.sin(rot) * ry * 0.5 * -1, my + math.cos(rot) * ry * 0.5, rx * 0.78, ry * 0.5, rot, LIGHT)
    for k in range(-2, 3):
        bx = mx + math.cos(rot) * k * 4.4 + math.sin(rot) * ry * 0.95
        by = my + math.sin(rot) * k * 4.4 - math.cos(rot) * ry * 0.95
        ex = bx + math.sin(rot) * 0.0 - math.cos(rot) * 0.0
        c.line([(mx + math.cos(rot) * k * 4.4 + math.sin(rot) * ry * 0.95 * 1.0 * 0 - math.sin(rot) * ry * 0.95,
                 my + math.sin(rot) * k * 4.4 + math.cos(rot) * ry * -0.95),
                (mx + math.cos(rot) * (k * 4.4 + 0.8) - math.sin(rot) * ry * 0.3,
                 my + math.sin(rot) * (k * 4.4 + 0.8) + math.cos(rot) * -ry * 0.3)], 1.6, STRIPE)
    c.circle(hx + 0.8, hy + 1.5, 6.6, FUR)
    c.line([(hx - 3.2, hy - 1.5), (hx - 1.5, hy + 2.5)], 1.5, STRIPE)
    leg(2, hx + 0.5, hy + 3, False, FUR, LIGHT)
    leg(0, sx - 1, sy + 3.2, True, FUR, LIGHT)
    # Шия й голова
    lx, ly = look
    hdx = sx + 8.5 + lx * 1.4
    hdy = sy - 6.5 + down * 7 - ly * 3.4
    c.line([(sx + 1, sy - 1), ((sx + hdx) / 2, (sy + hdy) / 2 + 1), (hdx - 2, hdy + 3)], 8.6, FUR)
    ek = ear
    for e in (0, 1):
        ex = hdx + 2 if e == 0 else hdx - 2.4
        col = FAR if e == 0 else FUR
        c.poly([(ex - 3.4, hdy - 4.2), (ex + (1.6 if e == 0 else -0.4) + ek, hdy - 11.2), (ex + 3.6, hdy - 4.6)], col)
        if e == 1:
            c.poly([(ex - 2, hdy - 5), (ex - 0.2 + ek * 0.6, hdy - 9.2), (ex + 1.9, hdy - 5.2)], PINK)
    c.ellipse(hdx, hdy - 0.1, 7.8, 6.7, 0, FUR)
    for xx, yy, x2, y2 in ((-0.5, -6.6, -0.5, -3.4), (-3.4, -6.2, -2.8, -3.8), (2.4, -6.2, 1.8, -3.8)):
        c.line([(hdx + xx, hdy + yy), (hdx + x2, hdy + y2)], 1.3, STRIPE)
    c.ellipse(hdx + 6.1, hdy + 3.0, 3.5, 2.8, 0, LIGHT)
    c.poly([(hdx + 8.2, hdy + 0.9), (hdx + 10.6, hdy + 1.2), (hdx + 9.4, hdy + 2.8)], PINK)
    if mouth > 0:
        c.ellipse(hdx + 8.2, hdy + 4.4, 2.0, 0.6 + 2.0 * mouth, 0, INK)
    for e in (0, 1):
        ex = hdx + 5.6 if e == 0 else hdx + 1.7
        ey = hdy - 0.9
        if closed > 0.8:
            c.line([(ex - 1.9, ey), (ex, ey + 1.0), (ex + 1.9, ey)], 1.1, INK)
        else:
            ry2 = 2.7 * (1 - closed) + 0.12
            c.ellipse(ex, ey, 2.0, ry2, 0, IRIS)
            c.ellipse(ex + lx * 0.7, ey, 0.9, ry2 * 0.85, 0, PUPIL)


# ===== Переведення у пікселі, контур, окантовка =====
def to_pixels(hi):
    out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    px = hi.load()
    o = out.load()
    for y in range(H):
        for x in range(W):
            cnt = {}
            for yy in range(SS):
                for xx in range(SS):
                    r, g, b, a = px[x * SS + xx, y * SS + yy]
                    if a > 128:
                        cnt[(r, g, b)] = cnt.get((r, g, b), 0) + 1
            if not cnt:
                continue
            total = sum(cnt.values())
            if total < SS * SS * 0.42:
                continue
            # Дрібні деталі (смужки, очі, ніс) мають перевагу над фоном шубки, якщо займають частину клітинки
            best = max(cnt.items(), key=lambda kv: kv[1])[0]
            for col in (PUPIL, IRIS, PINK, INK, STRIPE):
                if cnt.get(col, 0) >= SS * SS * 0.3:
                    best = col
                    break
            o[x, y] = best + (255,)
    return out


def outline(im):
    w, h = im.size
    src = im.load()
    res = im.copy()
    r = res.load()
    for y in range(h):
        for x in range(w):
            if src[x, y][3]:
                continue
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                nx, ny = x + dx, y + dy
                if 0 <= nx < w and 0 <= ny < h and src[nx, ny][3] and src[nx, ny][:3] != RIM:
                    r[x, y] = INK + (255,)
                    break
    # Світла окантовка зовні контуру, щоб котика було видно на темному
    res2 = res.copy()
    r2 = res2.load()
    for y in range(h):
        for x in range(w):
            if r[x, y][3]:
                continue
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (-1, -1), (1, -1), (-1, 1)):
                nx, ny = x + dx, y + dy
                if 0 <= nx < w and 0 <= ny < h and r[nx, ny][:3] == INK and r[nx, ny][3]:
                    r2[x, y] = RIM + (200,)
                    break
    return res2


def frame(pose, **kw):
    c = Canvas()
    draw_cat(c, pose, **kw)
    return outline(to_pixels(c.im))


# ===== Анімації =====
ANIMS = {}


def anim(name, fps, loop, frames, stride=0.0):
    ANIMS[name] = dict(fps=fps, loop=loop, frames=frames, stride=stride)


def walk_frames(n, stridelen, lift, run=False, bobamp=0.8):
    fr = []
    for i in range(n):
        g = i / n
        pose = dict(POSES["stand"])
        pose = blend(POSES["stand"], POSES["stand"], 0)
        bob = math.sin(g * TAU * 2) * bobamp
        if run:
            pose = blend(pose, dict(h=(-12, -15), s=(11, -16), f=pose["f"], tail=(TAU + 0.35, 0.3, 0.02)), 0.8)
        pose["f"] = gait_feet(g, stridelen, lift, run)
        fr.append(frame(pose, yoff=bob, breathe=0.0, tailphase=g * TAU * 2, look=(0.2, 0)))
    return fr


# Хода: крок 12 одиниць тулуба за цикл 20 одиниць; у пікселях це 20*U
anim("walk", 12, True, walk_frames(8, 8, 4.6), stride=2 * 8 / 0.6 * U)
anim("run", 14, True, walk_frames(6, 10, 7.5, run=True, bobamp=2.0), stride=2 * 10 / 0.42 * U)


def idle_frames():
    fr = []
    for i in range(4):
        fr.append(frame(POSES["sit"], breathe=0.03 * math.sin(i / 4 * TAU), tailphase=i / 4 * TAU,
                        closed=1 if i == 3 else 0, look=(0, 0)))
    return fr


anim("sit", 4, True, idle_frames())


def look_frames():
    fr = []
    for i, lx in enumerate((-0.8, -0.3, 0.4, 0.9, 0.3, -0.4)):
        fr.append(frame(POSES["sit"], look=(lx, 0.1), tailphase=i, ear=2.0 if i == 3 else 0))
    return fr


anim("look", 5, True, look_frames())


def groom_frames():
    fr = []
    for i in range(8):
        lick = math.sin(i / 8 * TAU * 2)
        fr.append(frame(POSES["sit"], down=0.7 + 0.1 * lick, look=(0.2, -0.2), closed=0.6 if i % 4 < 2 else 0.2,
                        paw=(0, 13.3 + 0.3 * lick, -17.6 + 1.2 * lick), tailphase=i))
    return fr


anim("groom", 8, True, groom_frames())


def sleep_frames():
    fr = []
    for i in range(6):
        fr.append(frame(POSES["loaf"], closed=1, down=0.35, breathe=0.045 * math.sin(i / 6 * TAU),
                        tailphase=i / 6 * TAU, ear=1.5 if i == 4 else 0))
    return fr


anim("sleep", 4, True, sleep_frames())


def lie_down_frames():
    fr = []
    for i in range(6):
        t = i / 5
        fr.append(frame(blend(POSES["sit"], POSES["loaf"], smooth(t)), closed=smooth(max(0, t * 2 - 1)), down=0.35 * t))
    return fr


anim("lie_down", 8, False, lie_down_frames())


def stretch_frames():
    fr = []
    seq = [("sit", 0), ("stand", 0), ("crouch", 0.3), ("bow", 0.8), ("bow", 1.0), ("bow", 1.0), ("bow", 0.8), ("stand", 0)]
    prev = POSES["sit"]
    for name, mouth in seq:
        fr.append(frame(POSES[name], mouth=mouth, closed=0.9 if mouth > 0.5 else 0, look=(0, 0.3)))
    return fr


anim("stretch", 8, False, stretch_frames())


def jump_frames():
    seq = [("crouch", 0), ("crouch", 0), ("rise", 0), ("rise", 0), ("air", 0), ("fall", 0), ("fall", 0), ("crouch", 0), ("stand", 0)]
    fr = []
    for name, _ in seq:
        yo = {"rise": -3, "air": -6, "fall": -3}.get(name, 0)
        fr.append(frame(POSES[name], yoff=yo, look=(0, 0.3 if name in ("rise", "air") else 0)))
    return fr


anim("jump", 10, False, jump_frames())


def swat_frames():
    fr = []
    seq = [(8, -11), (6, -14), (24, -3), (25, -2), (14, -6), (10, -2)]
    for i, (px, py) in enumerate(seq):
        fr.append(frame(POSES["sit"], paw=(0, px, py), look=(0.5, -0.2), down=0.2))
    return fr


anim("swat", 10, False, swat_frames())


def reach_frames():
    fr = []
    for i in range(6):
        tap = max(0, math.sin(i / 6 * TAU * 1.5 + 0.4))
        fr.append(frame(POSES["reach"], paw=(0, 15 + tap * 4, -27 - tap * 2), look=(-0.4, 1.0), tailphase=i))
    return fr


anim("reach", 8, True, reach_frames())


def pounce_frames():
    fr = []
    for i in range(3):
        fr.append(frame(POSES["crouch"], yoff=0, tailphase=i * 3, look=(0.9, -0.4), down=0.4))
    for i in range(3):
        fr.append(frame(POSES["lunge"], paw=(0, 24 if i else 8, -3 if i else -11), look=(0.9, -0.4), down=0.3))
    fr.append(frame(POSES["stand"], paw=(0, 18, -4), look=(0.9, 0)))
    return fr


anim("pounce", 10, False, pounce_frames())


def wiggle_frames():
    fr = []
    for i in range(6):
        p = blend(POSES["crouch"], POSES["crouch"], 0)
        p["h"] = (POSES["crouch"]["h"][0] + 1.3 * math.sin(i / 6 * TAU * 2), POSES["crouch"]["h"][1])
        fr.append(frame(p, tailphase=i * 2, look=(0.9, -0.4), down=0.4))
    return fr


anim("wiggle", 10, True, wiggle_frames())


def turn_frames():
    fr = []
    for name in ("stand", "crouch", "stand"):
        fr.append(frame(POSES[name], look=(-0.8, 0)))
    return fr


anim("turn", 10, False, turn_frames())


def props(outdir):
    """Клубок (4 кадри обертання) і метелик (2 кадри), 12x12 пікселів кожен"""
    sheet = Image.new("RGBA", (12 * 6, 12), (0, 0, 0, 0))
    RED, PALE = (229, 86, 107), (255, 196, 204)
    for i in range(4):
        im = Image.new("RGBA", (12, 12), (0, 0, 0, 0))
        d = ImageDraw.Draw(im)
        d.ellipse([2, 3, 9, 10], fill=RED + (255,), outline=INK + (255,))
        # смужки ниток обертаються
        for k, (x0, y0, x1, y1) in enumerate(((3, 6, 8, 6), (4, 4, 8, 8), (4, 8, 8, 4), (6, 4, 6, 9))):
            if k == i:
                d.line([x0, y0, x1, y1], fill=PALE + (255,))
        im.putpixel((9, 7), INK + (255,))
        sheet.paste(im, (i * 12, 0))
    BLUE, DARK = (120, 200, 255), (60, 120, 200)
    for i in range(2):
        im = Image.new("RGBA", (12, 12), (0, 0, 0, 0))
        d = ImageDraw.Draw(im)
        d.line([6, 4, 6, 8], fill=INK + (255,))
        if i == 0:
            d.polygon([(6, 5), (1, 1), (2, 6)], fill=BLUE + (255,), outline=DARK + (255,))
            d.polygon([(6, 5), (11, 1), (10, 6)], fill=BLUE + (255,), outline=DARK + (255,))
        else:
            d.polygon([(6, 6), (1, 7), (3, 10)], fill=BLUE + (255,), outline=DARK + (255,))
            d.polygon([(6, 6), (11, 7), (9, 10)], fill=BLUE + (255,), outline=DARK + (255,))
        sheet.paste(im, ((4 + i) * 12, 0))
    sheet.save(f"{outdir}/props.png")


def sit_down_frames():
    return [frame(blend(POSES["stand"], POSES["sit"], smooth(t)), yoff=0.0, tailphase=i)
            for i, t in enumerate((0.0, 0.35, 0.7, 1.0))]


def stand_up_frames():
    return [frame(blend(POSES["sit"], POSES["stand"], smooth(t)), tailphase=i, look=(0.2, 0))
            for i, t in enumerate((0.0, 0.4, 0.8, 1.0))]


def wake_frames():
    fr = []
    for i, t in enumerate((0.0, 0.3, 0.6, 1.0)):
        fr.append(frame(blend(POSES["loaf"], POSES["sit"], smooth(t)), closed=max(0, 1 - t * 2.2), down=0.35 * (1 - t),
                        mouth=0.5 if i == 1 else 0, look=(0, 0.2)))
    return fr


anim("sit_down", 10, False, sit_down_frames())
anim("stand_up", 10, False, stand_up_frames())
anim("wake", 8, False, wake_frames())


def build(outdir):
    names = list(ANIMS)
    maxf = max(len(ANIMS[n]["frames"]) for n in names)
    sheet = Image.new("RGBA", (maxf * W, len(names) * H), (0, 0, 0, 0))
    meta = dict(w=W, h=H, gx=GX, gy=GY, anims={})
    for r, n in enumerate(names):
        a = ANIMS[n]
        for i, f in enumerate(a["frames"]):
            sheet.paste(f, (i * W, r * H))
        meta["anims"][n] = dict(row=r, frames=len(a["frames"]), fps=a["fps"], loop=a["loop"], stride=round(a["stride"], 2))
    sheet.save(f"{outdir}/cat.png")
    json.dump(meta, open(f"{outdir}/cat.json", "w"), indent=1)
    return sheet, meta


def previews(outdir, sheet, meta):
    # Збільшений лист на сірому й темному фоні, гіфка ходи й бігу
    for bgname, bg in (("light", (240, 240, 245)), ("dark", (24, 24, 30))):
        big = Image.new("RGBA", sheet.size, bg + (255,))
        big.alpha_composite(sheet)
        big = big.resize((sheet.width * 3, sheet.height * 3), Image.NEAREST)
        big.convert("RGB").save(f"{outdir}/preview-sheet-{bgname}.png")
    frames = []
    for name, loops in (("walk", 4), ("run", 6), ("jump", 1), ("groom", 2)):
        a = meta["anims"][name]
        row = a["row"]
        for _ in range(loops):
            for i in range(a["frames"]):
                f = sheet.crop((i * W, row * H, (i + 1) * W, (row + 1) * H))
                bg = Image.new("RGBA", (W, H), (240, 240, 245, 255))
                bg.alpha_composite(f)
                frames.append(bg.resize((W * 5, H * 5), Image.NEAREST).convert("P", palette=Image.ADAPTIVE))
    frames[0].save(f"{outdir}/preview.gif", save_all=True, append_images=frames[1:], duration=100, loop=0)


if __name__ == "__main__":
    out = sys.argv[1]
    sh, mt = build(out)
    props(out)
    previews(out, sh, mt)
    print("ok", len(mt["anims"]), "анімацій")
