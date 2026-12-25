#!/usr/bin/env python3
"""Generates android-app/src/me/hyunseob/droidpod/OcrTemplates.java: the small neural net of the on-device OCR.

The net (196 inputs, two hidden layers, one byte per weight, about 70 KB) names one glyph. It sees what
OcrEngine.look makes of it: the ink in a 12x16 grid, how high the glyph stands and how large it is, measured
in capital heights. It is trained here on the characters of some 70 open typefaces from Google Fonts (OFL, UFL),
drawn at many sizes, sharp and soft, alone and cut out from between their neighbours, so that it does not fit
one font only. Pairs of letters, parts of letters and Material icons teach it to say "no character". Five
typefaces are kept back to measure it. The app contains no font, only the weights.

Needs numpy, scipy, Pillow and fontTools, about 4 GB of memory and a quarter of an hour; downloads about 40 MB
of fonts into --fonts the first time. Run from the repository root:
    python3 scripts/gen_ocr_templates.py [--fonts DIR]
The result differs in the last digits from one machine to the next. Run ./android-app/test.sh afterwards.
"""
import argparse
import base64
import concurrent.futures
import glob
import json
import multiprocessing
import os
import time
import urllib.parse
import urllib.request

import numpy as np
from fontTools.ttLib import TTFont
from PIL import Image, ImageDraw, ImageFont
from scipy import ndimage

OUT = "android-app/src/me/hyunseob/droidpod/OcrTemplates.java"
FONTS_COMMIT = "ba5b6e57f9ba58c967fbe54dafb5eaa12fcc77c9"  # of github.com/google/fonts
ICONS_TAG = "4.0.0"  # of github.com/google/material-design-icons
FAMILIES = """opensans lato notosans inter sourcesans3 montserrat poppins nunito worksans rubik firasans ibmplexsans karla
mulish dmsans manrope figtree publicsans ubuntu cabin barlow heebo librefranklin raleway ptsans oxygen titilliumweb arimo
tinos merriweather ptserif notoserif lora robotomono jetbrainsmono sourcecodepro courierprime roboto robotocondensed
quicksand notosansdisplay exo2 archivo outfit urbanist sora robotoslab spacegrotesk hindsiliguri redhattext albertsans
plusjakartasans onest lexend assistant zillaslab overpass signika asap varelaround""".split()
ITALICS = ("inter", "notoserif", "opensans", "roboto")
KEPT_BACK = ("AlbertSans", "RedHatText", "PlusJakartaSans", "Assistant", "ZillaSlab")
ICONS = ("MaterialIcons-Regular.ttf", "MaterialIconsOutlined-Regular.otf")

GW, GH = 12, 16
LIGATURES = {"\ufb00": "ff", "\ufb01": "fi", "\ufb02": "fl", "\ufb03": "ffi", "\ufb04": "ffl"}
CHARS = [chr(c) for c in range(33, 127)] + list("²³°€£·×©ÄÖÜäöüßáàâãåæçéèêëíìîïñóòôõøúùûýÁÀÂÅÆÇÉÈÊÍÑÓÔÕØÚÛ¿¡") + list(LIGATURES)
JUNK = len(CHARS)
INDEX = {c: i for i, c in enumerate(CHARS)}
# drawn like another one; the i without its dot is what is left of an i beside an f
SAME = {"–": "-", "—": "-", "−": "-", "’": "'", "‘": "'", "•": "·", "›": ">", "‹": "<", "ı": "i"}
COMMON = set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,:-/")
SMALL = "etaoinshrdlucmfwypvbgkjqxz"
OFTEN = np.array([12, 9, 8, 7.5, 7, 6.7, 6.3, 6, 6, 4.2, 4, 2.7, 2.7, 2.4, 2.2, 2.3, 1.9, 1.9, 1, 1.5, 2, .8, .3, .2, .2, .2])
OFTEN /= OFTEN.sum()
LETTERS = list(SMALL + "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,")
# pairs that can pass for one character, or that are one
LIKE_ONE = ("fi", "fl", "ff", "rn", "vv", "VV", "cl", "ii", "ll", "lI", "II", "Il", "nn", "LI", "11", "ij", "li", "il")
EM, PAD, BASE = 160, 40, 160 * 1.3
PALE = .22  # OcrEngine.PALE


# ---------------------------------------------------------------- fonts

def fetch(folder):
    os.makedirs(folder, exist_ok=True)
    if len(glob.glob(folder + "/*.?tf")) > 80:
        return

    def get(url):
        return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "font-fetch"}), timeout=60).read()

    tree = json.loads(get("https://api.github.com/repos/google/fonts/git/trees/%s?recursive=1" % FONTS_COMMIT))["tree"]
    want = []
    for family in FAMILIES:
        paths = [t["path"] for t in tree if t["path"].endswith(".ttf") and t["path"].split("/")[1:-1] == [family]]
        variable = [p for p in paths if "[" in p and ("Italic" not in p or family in ITALICS)]
        want += variable or [p for p in paths if p.endswith(("-Regular.ttf", "-Medium.ttf", "-Bold.ttf"))]
    urls = ["https://raw.githubusercontent.com/google/fonts/%s/%s" % (FONTS_COMMIT, urllib.parse.quote(p)) for p in want]
    urls += ["https://raw.githubusercontent.com/google/material-design-icons/%s/font/%s" % (ICONS_TAG, i) for i in ICONS]

    def save(url):
        data = get(url)
        with open(os.path.join(folder, urllib.parse.unquote(url.split("/")[-1])), "wb") as f:
            f.write(data)

    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        list(pool.map(save, urls))


def faces(folder, kept_back=False):
    """Every typeface with the weights it is drawn in."""
    out = []
    for path in sorted(glob.glob(folder + "/*.?tf")):
        name = os.path.basename(path)
        if name in ICONS or name.startswith(KEPT_BACK) != kept_back:
            continue
        weights = [0] if "[" not in name else [400, 600] if "Italic" in name else [400, 500, 700]
        out += [(path, w) for w in weights]
    return out


def load(path, weight):
    font = ImageFont.truetype(path, EM, layout_engine=ImageFont.Layout.BASIC)
    if weight:
        values = []
        for axis in font.get_variation_axes():
            is_weight = axis["name"].decode().lower().startswith("weight")
            values.append(min(max(weight, axis["minimum"]), axis["maximum"]) if is_weight else axis["default"])
        font.set_variation_by_axes(values)
    return font


def draw(font, text):
    """A large drawing of a text, 0 to 1; it begins at PAD and its base line is at BASE."""
    image = Image.new("L", (int(font.getlength(text)) + 2 * PAD + 40, EM * 2), 0)
    ImageDraw.Draw(image).text((PAD, BASE), text, fill=255, font=font, anchor="ls")
    return np.asarray(image, np.float32) / 255


# ---------------------------------------------------------------- samples

def look(cover, ink, base, cap):
    """What OcrEngine.trace and OcrEngine.look see of a glyph: cover 0 to 1, ink the threshold, base the row of the base line."""
    on = cover >= ink
    ys, xs = np.flatnonzero(on.any(1)), np.flatnonzero(on.any(0))
    if not len(ys) or on.sum() < 2:
        return None
    l, r, t, b = xs[0], xs[-1], ys[0], ys[-1]
    room = max(1, (b - t + 1) * 2 // 5)  # pale rows above and below belong to it
    first, last = max(0, t - room), min(len(cover) - 1, b + room)
    while t > first and cover[t - 1, l:r + 1].max() >= PALE:
        t -= 1
    while b < last and cover[b + 1, l:r + 1].max() >= PALE:
        b += 1
    a = np.pad(cover, 1)
    l, r, t, b = l + 1, r + 1, t + 1, b + 1
    col, row = a[t:b + 1].max(0), a[:, l:r + 1].max(1)
    left, right = l + 1 - min(1, col[l]) - col[l - 1], r + min(1, col[r]) + col[r + 1]
    top, bottom = t + 1 - min(1, row[t]) - row[t - 1], b + min(1, row[b]) + row[b + 1]
    w, h = right - left, bottom - top
    place = [(base + 1 - top) / cap, (base + 1 - bottom) / cap, w / cap, h / cap]
    if w < .35 * h:
        left, right = (left + right) / 2 - .175 * h, (left + right) / 2 + .175 * h
    if h < .35 * w:
        top, bottom = (top + bottom) / 2 - .175 * w, (top + bottom) / 2 + .175 * w

    def share(start, end, cells, n):
        edge = start + (end - start) * np.arange(cells + 1) / cells
        low = np.arange(n)
        return np.clip(np.minimum(edge[1:, None], low + 1) - np.maximum(edge[:-1, None], low), 0, None) / ((end - start) / cells)

    own = np.zeros_like(a)
    own[t - 1:b + 2, l - 1:r + 2] = a[t - 1:b + 2, l - 1:r + 2]
    return np.concatenate([(share(top, bottom, GH, a.shape[0]) @ own @ share(left, right, GW, a.shape[1]).T).ravel(), place]).astype(np.float32)


def sample(big, cap, rng, part=None, window=None):
    """A drawing at a random size with random softness. part: only what is left or right of a place in it.
    window: only the letter between these two columns, cut where the ink is thinnest, as the engine does."""
    small = rng.random() < (.85 if window else .55)
    size = float(np.exp(rng.uniform(np.log(7.5), np.log(17 if small else 46))))
    scale = size / cap
    ys, xs = np.flatnonzero(big.any(1)), np.flatnonzero(big.any(0))
    if not len(ys):
        return None
    big = big[ys[0]:ys[-1] + 1, xs[0]:xs[-1] + 1]
    zoom = rng.uniform(1.1, 2) if rng.random() < (.45 if size < 17 else .25) else 1
    scale /= zoom
    oy, ox = rng.uniform(2, 3), rng.uniform(2, 3)
    h, w = int(big.shape[0] * scale + 6), int(big.shape[1] * scale + 6)

    def shrink(n, off, m):
        edge = np.clip((np.arange(m + 1) - off) / scale, 0, n)
        low = np.arange(n)
        return np.clip(np.minimum(edge[1:, None], low + 1) - np.maximum(edge[:-1, None], low), 0, None) * scale

    a = shrink(big.shape[0], oy, h) @ big @ shrink(big.shape[1], ox, w).T
    if zoom > 1:  # a picture or a canvas that the browser scales up
        def grow(n, off, m):
            p = np.clip((np.arange(m) + off) / zoom - .5, 0, n - 1.001)
            i = p.astype(int)
            f = np.zeros((m, n), np.float32)
            f[np.arange(m), i] = 1 - (p - i)
            f[np.arange(m), np.minimum(i + 1, n - 1)] += p - i
            return f

        dy, dx = rng.random(2)
        a = grow(h, dy, int(h * zoom)) @ a @ grow(w, dx, int(w * zoom)).T
        oy, ox, scale = oy * zoom - dy, ox * zoom - dx, scale * zoom
    elif rng.random() < .45:
        k = rng.uniform(0, .27)
        a[1:-1] = (1 - 2 * k) * a[1:-1] + k * (a[2:] + a[:-2])
        k = rng.uniform(0, .27) if rng.random() < .3 else k
        a[:, 1:-1] = (1 - 2 * k) * a[:, 1:-1] + k * (a[:, 2:] + a[:, :-2])
    a = np.clip(a, 0, 1) ** rng.uniform(.7, 1.35)
    if rng.random() < .3:
        a = np.clip(a + rng.normal(0, .03, a.shape), 0, 1)
    peak = np.sort(a.ravel())[-2]
    if peak <= 0:
        return None
    a = np.clip(a / peak, 0, 1)
    a[a < .04] = 0
    if part is not None:
        at = int(ox + part[0] * big.shape[1] * scale)
        if part[1]:
            a[:, :at] = 0
        else:
            a[:, at:] = 0
        if a.max() <= 0:
            return None
    if window:
        col, cuts = a.sum(0), []
        for x in window:
            c = ox + (x - xs[0]) * scale - .5
            lo, hi = max(0, int(np.floor(c - 1.3))), min(len(col), int(np.ceil(c + 1.3)) + 1)
            if hi <= lo:
                return None
            cuts.append(lo + int(col[lo:hi].argmin()))
        keep = int(rng.random() < .5)
        a[:, :cuts[0] + keep] = 0
        a[:, cuts[1] + keep:] = 0
        if a.max() < .5:
            return None
    base = oy + (BASE - ys[0]) * scale - 1
    return look(a, rng.uniform(.4, .55), base + rng.normal(0, .02 * size + .15), size * rng.normal(1.015, .03) + rng.normal(0, .15))


def face_samples(job):
    (path, weight), n, seed = job
    rng, font = np.random.default_rng(seed), load(path, weight)
    cap = -font.getbbox("H", anchor="ls")[1]
    missing, drawn, xs, ys = draw(font, "\ue123"), {}, [], []

    def get(c):
        if c not in drawn:
            a = draw(font, c)
            drawn[c] = None if a.shape == missing.shape and np.array_equal(a, missing) and c not in "Il|" else a
        return drawn[c]

    def put(x, y):
        if x is not None:
            xs.append(x)
            ys.append(y)

    for c in CHARS + list(SAME):
        a = get(c)
        if c in LIGATURES and (a is None or rng.random() < .5):
            a = draw(font, LIGATURES[c])
            if ndimage.label(a > .4, np.ones((3, 3)))[1] != 1:
                continue
        if a is None:
            continue
        for _ in range(n if c in COMMON else max(2, n // 2) if c in INDEX and ord(c) < 127 else max(2, n // 3)):
            put(sample(a, cap, rng), INDEX[SAME.get(c, c)])
    for _ in range(n * 14):  # two letters that touch, or a part of one: no character
        if rng.random() < .6:
            pair = "".join(rng.choice(list(SMALL), 2, p=OFTEN) if rng.random() < .7 else rng.choice(LETTERS, 2))
            if pair not in LIKE_ONE:
                put(sample(draw(font, pair), cap, rng), JUNK)
        else:
            put(sample(get(str(rng.choice(list("mwMWNHUOQGDBCKRAnhudbgpqoae@%&08469")))), cap, rng, part=(rng.uniform(.3, .7), rng.random() < .5)), JUNK)
    middle = [c for c in CHARS if ord(c) < 127 and c.isalnum()] + list(SMALL)
    for _ in range(n * 56):  # a letter that has to be cut out from between its neighbours
        left, right = [str(rng.choice(list(SMALL), p=OFTEN) if rng.random() < .8 else rng.choice(LETTERS)) for _ in range(2)]
        c = str(rng.choice(middle))
        if rng.random() < .06:
            left, c = "f", str(rng.choice(list("iiilltfo")))
        window = PAD + font.getlength(left), PAD + font.getlength(left + c)
        put(sample(draw(font, left + c + right), cap, rng, window=window), INDEX[c])
    return np.array(xs, np.float32), np.array(ys, np.uint8)


def icon_samples(folder, n=9000):
    rng, xs = np.random.default_rng(5), []
    for name in ICONS:
        path = os.path.join(folder, name)
        font, codes = load(path, 0), [c for c in TTFont(path).getBestCmap() if c > 0xe000]
        for _ in range(n // 2):
            a = draw(font, chr(int(rng.choice(codes))))
            for _ in range(2):
                x = sample(a, rng.uniform(70, 170), rng)
                if x is not None:
                    x[-4] += rng.uniform(-.3, .3)
                    xs.append(x)
    return np.array(xs, np.float32), np.full(len(xs), JUNK, np.uint8)


def samples(folder, n, seed, kept_back=False):
    some = faces(folder, kept_back)
    if not kept_back:  # Android's own typeface counts four times
        some += [f for f in some if "Roboto[" in f[0]] * 3
    with multiprocessing.Pool(min(8, os.cpu_count())) as pool:
        parts = pool.map(face_samples, [(f, n, seed * 1000 + i) for i, f in enumerate(some)], chunksize=1)
    if not kept_back:
        parts.append(icon_samples(folder))
    return np.concatenate([p[0] for p in parts]), np.concatenate([p[1] for p in parts]).astype(np.int64)


# ---------------------------------------------------------------- the net

def run(net, x):
    steps = [x]
    for i, (w, b) in enumerate(net):
        z = steps[-1] @ w + b
        steps.append(np.maximum(z, 0) if i < len(net) - 1 else z)
    return steps


def train(x, y, hidden, epochs, batch=256, rate=2e-3):
    rng = np.random.default_rng(0)
    sizes = [x.shape[1], *hidden, JUNK + 1]
    net = [[(rng.normal(0, 1, (a, b)) * np.sqrt(2 / a)).astype(np.float32), np.zeros(b, np.float32)] for a, b in zip(sizes, sizes[1:])]
    mean = [[np.zeros_like(q) for q in p] for p in net]
    square = [[np.zeros_like(q) for q in p] for p in net]
    step, last, begin = 0, epochs * (len(x) // batch), time.time()
    for epoch in range(epochs):
        order, loss = rng.permutation(len(x)), 0
        for i in range(0, len(x) - batch + 1, batch):
            pick = order[i:i + batch]
            steps = run(net, x[pick])
            p = np.exp(steps[-1] - steps[-1].max(1, keepdims=True))
            p /= p.sum(1, keepdims=True)
            loss -= np.log(p[np.arange(batch), y[pick]] + 1e-9).sum()
            p[np.arange(batch), y[pick]] -= 1
            d = p / batch
            step += 1
            r = rate * min(1, step / 500) * .5 * (1 + np.cos(np.pi * step / last)) + 1e-6
            for k in range(len(net) - 1, -1, -1):
                grads = steps[k].T @ d + 1e-5 * net[k][0], d.sum(0)
                if k:
                    d = (d @ net[k][0].T) * (steps[k] > 0)
                for q, g in enumerate(grads):
                    mean[k][q] += .1 * (g - mean[k][q])
                    square[k][q] += .001 * (g * g - square[k][q])
                    net[k][q] -= (r * (mean[k][q] / (1 - .9 ** step)) / (np.sqrt(square[k][q] / (1 - .999 ** step)) + 1e-8)).astype(np.float32)
        print("epoch", epoch + 1, "loss %.4f" % (loss / len(x)), round(time.time() - begin), "s", flush=True)
    return net


# ---------------------------------------------------------------- output

def edges(folder):
    """The room left and right of every character, its top and its bottom, in hundredths of the capitals' height."""
    found = {c: [] for c in CHARS}
    for path, weight in faces(folder):
        if any(k in path for k in ("Mono", "Courier", "CodePro")):
            continue
        font = load(path, weight)
        rows = np.flatnonzero(draw(font, "H").max(1) > .4)
        cap = rows[-1] - rows[0] + 1
        for c in CHARS:
            on = draw(font, c) > .4
            x, y = np.flatnonzero(on.any(0)), np.flatnonzero(on.any(1))
            if len(x):
                room = x[0] - PAD, font.getlength(c) - (x[-1] + 1 - PAD)
                found[c].append(np.array([*room, BASE - y[0], BASE - y[-1] - 1]) / cap)
    return [int(round(100 * v)) for c in CHARS for v in np.median(np.array(found[c]), 0)]


def java(text):
    return "".join("\\" + c if c in '\\"' else c if 32 <= ord(c) < 127 else "\\u%04x" % ord(c) for c in text)


def write(net, places):
    raw, scale = b"", []
    for q in [q for layer in net for q in layer]:
        s = float(np.abs(q).max()) / 127
        raw += np.clip(np.round(q / s), -127, 127).astype(np.int8).tobytes()
        scale.append("%.6gf" % s)
    data = base64.b64encode(raw).decode("ascii")
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write("package me.hyunseob.droidpod;\n\n")
        f.write("/** The net that OcrEngine asks. Generated by scripts/gen_ocr_templates.py. Do not edit by hand. */\n")
        f.write("final class OcrTemplates {\n")
        f.write("    static final int GRID_W = %d;\n    static final int GRID_H = %d;\n" % (GW, GH))
        f.write('    static final String CHARS = "%s";\n' % java("".join(CHARS)))
        f.write("    /** The room left and right of every character, its top and its bottom over the base line, in hundredths of the capitals' height plus 64. */\n")
        f.write('    static final String EDGES = "%s";\n' % java("".join(chr(64 + max(-60, min(160, v))) for v in places)))
        f.write("    static final int[] LAYERS = {%s};\n" % ", ".join(map(str, [net[0][0].shape[0]] + [w.shape[1] for w, _ in net])))
        f.write("    static final float[] SCALE = {%s};\n" % ", ".join(scale))
        f.write("    static final String[] CHUNKS = {\n")
        for i in range(0, len(data), 100):
            f.write('        "%s",\n' % data[i:i + 100])
        f.write("    };\n}\n")
    print("weights:", len(raw), "base64 chars:", len(data))


def main():
    args = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    args.add_argument("--fonts", default="android-app/build/ocr-fonts")
    folder = args.parse_args().fonts
    fetch(folder)
    x, y = samples(folder, 28, 1)
    print("samples:", len(x), flush=True)
    net = train(x, y, (192, 96), 11)
    x, y = samples(folder, 6, 7, kept_back=True)
    said = run(net, x)[-1].argmax(1)
    print("typefaces it never saw: %.1f%% of the characters right" % (100 * (said == y)[y != JUNK].mean()))
    write(net, edges(folder))


if __name__ == "__main__":
    main()
