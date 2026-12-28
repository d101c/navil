#!/usr/bin/env python3
"""Generate crisp, supersampled RGBA landscape sprites for Mi Band (VelaOS QuickApp).

Sprites are stored rotated 90 deg CW relative to upright reading orientation so
they render upright when the 192x490 band is held horizontally (top edge left).
Equivalently: stored.rotate(+90, expand=True) -> upright.
"""

from __future__ import annotations

import os
from pathlib import Path
from typing import Dict, List, Tuple

from PIL import Image, ImageDraw, ImageFont

REPO_ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = REPO_ROOT / "band-app" / "src" / "common" / "sprites"

FONT_CANDIDATES_BOLD = [
    "/usr/share/fonts/TTF/Roboto-Bold.ttf",
    "/usr/share/fonts/truetype/roboto/Roboto-Bold.ttf",
    "/usr/share/fonts/liberation/LiberationSans-Bold.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
]

FONT_CANDIDATES_MEDIUM = [
    "/usr/share/fonts/TTF/Roboto-Medium.ttf",
    "/usr/share/fonts/TTF/Roboto-Regular.ttf",
    "/usr/share/fonts/liberation/LiberationSans-Regular.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]

SCALE = 4
MIN_MARGIN_PX = 2
DRAW_MARGIN_PX = 3

COLOR_CLOCK = (0xA5, 0xA5, 0xAE, 255)      # #a5a5ae (>=7:1 on #09090b)
COLOR_DIST = (0xFF, 0xFF, 0xFF, 255)       # #ffffff
COLOR_SPEED = (0x5F, 0xEE, 0xD9, 255)      # #5feed9
COLOR_OVERSPEED = (0xF8, 0x71, 0x71, 255)  # #f87171
COLOR_BADGE_BG = (0x2D, 0xD4, 0xBF, 255)   # #2dd4bf
COLOR_BADGE_FG = (0x09, 0x09, 0x0B, 255)   # #09090b


def pick_font_path(candidates: List[str]) -> str:
    for p in candidates:
        if os.path.isfile(p):
            return p
    raise FileNotFoundError(f"No suitable font found in: {candidates}")


def measure_glyph_bbox(text: str, font: ImageFont.FreeTypeFont, canvas_w: int, canvas_h: int) -> Tuple[int, int, int, int]:
    tmp = Image.new("RGBA", (canvas_w, canvas_h), (0, 0, 0, 0))
    d = ImageDraw.Draw(tmp)
    d.text((canvas_w // 2, int(canvas_h * 0.78)), text, font=font, fill=(255, 255, 255, 255), anchor="ms")
    bbox = tmp.getbbox()
    if bbox is None:
        raise ValueError(f"Empty glyph rendered for {text!r}")
    return bbox


def find_font_for_cap_height(font_path: str, target_cap_px: int, scale: int = SCALE) -> ImageFont.FreeTypeFont:
    target = target_cap_px * scale
    best_font = None
    best_diff = 10**9
    lo, hi = int(target * 0.8), int(target * 2.0)
    for size in range(lo, hi + 1):
        font = ImageFont.truetype(font_path, size)
        _, top, _, bot = measure_glyph_bbox("0", font, target * 3, target * 3)
        h = bot - top
        diff = abs(h - target)
        if diff < best_diff:
            best_diff = diff
            best_font = font
        if diff == 0:
            break
    assert best_font is not None
    return best_font


def save_rotated_rgba(upright: Image.Image, out_path: Path) -> Tuple[int, int]:
    """Downscale 4x -> 1x with LANCZOS, rotate 90 deg CW for band landscape, save RGBA."""
    w, h = upright.size
    final_w, final_h = w // SCALE, h // SCALE
    down = upright.resize((final_w, final_h), Image.Resampling.LANCZOS)
    # Strip sub-perceptual Lanczos ringing (alpha <= 4 of 255) so transparent margins stay clean
    r, g, b, a = down.split()
    a = a.point(lambda v: 0 if v <= 4 else v)
    down = Image.merge("RGBA", (r, g, b, a))
    # ROTATE_270 == rotate(-90) == 90 deg CW.
    # Verify: stored.rotate(+90, expand=True) restores upright orientation.
    stored = down.transpose(Image.Transpose.ROTATE_270)
    stored.save(out_path, format="PNG", optimize=True, compress_level=9)
    return stored.size


def compute_digit_metrics(font: ImageFont.FreeTypeFont, up_w: int, up_h: int) -> Tuple[float, float, float]:
    """Return (baseline_y, midline_y, cap_height) on 4x canvas centered vertically."""
    cw, ch = up_w * SCALE * 2, up_h * SCALE * 2
    _, top, _, bot = measure_glyph_bbox("0", font, cw, ch)
    cap_h = bot - top
    target_top = (up_h * SCALE - cap_h) / 2.0
    baseline_y = target_top + cap_h
    midline_y = target_top + cap_h / 2.0
    return baseline_y, midline_y, float(cap_h)


def render_text_glyph(
    text: str,
    font: ImageFont.FreeTypeFont,
    up_w: int,
    up_h: int,
    color: Tuple[int, int, int, int],
    baseline_y: float,
    min_margin: int = DRAW_MARGIN_PX,
) -> Image.Image:
    cw, ch = up_w * SCALE, up_h * SCALE
    # Draw on slightly larger temp canvas so we can center horizontally by visual ink bbox
    tmp = Image.new("RGBA", (cw * 2, ch * 2), (0, 0, 0, 0))
    d = ImageDraw.Draw(tmp)
    d.text((cw, baseline_y), text, font=font, fill=color, anchor="ms")
    bbox = tmp.getbbox()
    if bbox is None:
        raise ValueError(f"Empty glyph for {text!r}")

    gw = bbox[2] - bbox[0]
    gh = bbox[3] - bbox[1]
    max_w = (up_w - 2 * min_margin) * SCALE
    max_h = (up_h - 2 * min_margin) * SCALE
    if gw > max_w or gh > max_h:
        raise ValueError(
            f"Glyph {text!r} too large for upright {up_w}x{up_h}: "
            f"ink={gw/SCALE:.1f}x{gh/SCALE:.1f} max={max_w/SCALE:.1f}x{max_h/SCALE:.1f}"
        )

    out = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    crop = tmp.crop(bbox)
    paste_x = (cw - gw) // 2
    paste_y = int(round(bbox[1]))
    # Clamp strictly within safe margin vertically
    lo_y = min_margin * SCALE
    hi_y = ch - min_margin * SCALE - gh
    paste_y = max(lo_y, min(hi_y, paste_y))
    out.alpha_composite(crop, (paste_x, paste_y))
    return out


def render_dot(
    up_w: int,
    up_h: int,
    color: Tuple[int, int, int, int],
    baseline_y: float,
    diameter_px: float,
) -> Image.Image:
    cw, ch = up_w * SCALE, up_h * SCALE
    out = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    d = ImageDraw.Draw(out)
    diam = round(diameter_px * SCALE)
    x0 = (cw - diam) // 2
    y1 = round(baseline_y)
    y0 = y1 - diam
    d.ellipse((x0, y0, x0 + diam - 1, y1 - 1), fill=color)
    return out


def render_colon(
    up_w: int,
    up_h: int,
    color: Tuple[int, int, int, int],
    midline_y: float,
    diameter_px: float,
    spacing_px: float,
) -> Image.Image:
    """Two crisp symmetric dots centered around midline_y."""
    cw, ch = up_w * SCALE, up_h * SCALE
    out = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    d = ImageDraw.Draw(out)
    diam = round(diameter_px * SCALE)
    x0 = (cw - diam) // 2
    half_gap = (spacing_px * SCALE) / 2.0
    for cy in (midline_y - half_gap, midline_y + half_gap):
        y0 = round(cy - diam / 2.0)
        d.ellipse((x0, y0, x0 + diam - 1, y0 + diam - 1), fill=color)
    return out


def render_dash(
    up_w: int,
    up_h: int,
    color: Tuple[int, int, int, int],
    midline_y: float,
    bar_w_px: float,
    bar_h_px: float,
) -> Image.Image:
    """Crisp rounded horizontal bar centered exactly on midline_y."""
    cw, ch = up_w * SCALE, up_h * SCALE
    out = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    d = ImageDraw.Draw(out)
    bw = round(bar_w_px * SCALE)
    bh = round(bar_h_px * SCALE)
    x0 = (cw - bw) // 2
    y0 = round(midline_y - bh / 2.0)
    d.rounded_rectangle((x0, y0, x0 + bw - 1, y0 + bh - 1), radius=bh * 0.35, fill=color)
    return out


def render_unit_label(
    text: str,
    font_path: str,
    up_w: int,
    up_h: int,
    color: Tuple[int, int, int, int],
    min_margin: int = DRAW_MARGIN_PX,
) -> Image.Image:
    """Render compact unit string ('km/h', 'mph') centered with >=min_margin on all sides."""
    cw, ch = up_w * SCALE, up_h * SCALE
    max_w = (up_w - 2 * min_margin) * SCALE
    max_h = (up_h - 2 * min_margin) * SCALE

    chosen_font = None
    chosen_bbox = None
    for size in range(int(ch * 0.9), 8, -1):
        f = ImageFont.truetype(font_path, size)
        tmp = Image.new("RGBA", (cw * 2, ch * 2), (0, 0, 0, 0))
        d = ImageDraw.Draw(tmp)
        d.text((cw, ch), text, font=f, fill=color, anchor="mm")
        bb = tmp.getbbox()
        if bb and (bb[2] - bb[0]) <= max_w and (bb[3] - bb[1]) <= max_h:
            chosen_font = f
            chosen_bbox = bb
            break

    assert chosen_font is not None and chosen_bbox is not None, f"Cannot fit {text!r} into {up_w}x{up_h}"
    tmp = Image.new("RGBA", (cw * 2, ch * 2), (0, 0, 0, 0))
    d = ImageDraw.Draw(tmp)
    d.text((cw, ch), text, font=chosen_font, fill=color, anchor="mm")
    crop = tmp.crop(chosen_bbox)
    out = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    gw, gh = crop.size
    out.alpha_composite(crop, ((cw - gw) // 2, (ch - gh) // 2))
    return out


def render_exit_badge(
    digit: str,
    font: ImageFont.FreeTypeFont,
    size_px: int = 24,
    margin_px: int = MIN_MARGIN_PX,
) -> Image.Image:
    """Render roundabout exit pill badge: #09090b bold digit on #2dd4bf circle."""
    cs = size_px * SCALE
    m = margin_px * SCALE
    out = Image.new("RGBA", (cs, cs), (0, 0, 0, 0))
    d = ImageDraw.Draw(out)
    d.ellipse((m, m, cs - m - 1, cs - m - 1), fill=COLOR_BADGE_BG)

    tmp = Image.new("RGBA", (cs * 2, cs * 2), (0, 0, 0, 0))
    dt = ImageDraw.Draw(tmp)
    dt.text((cs, cs), digit, font=font, fill=COLOR_BADGE_FG, anchor="mm")
    bb = tmp.getbbox()
    assert bb is not None
    crop = tmp.crop(bb)
    gw, gh = crop.size
    out.alpha_composite(crop, ((cs - gw) // 2, (cs - gh) // 2))
    return out


def generate_all() -> Dict[str, Tuple[int, int]]:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    # Remove any stale PNGs in sprites dir before regenerating
    for old in OUT_DIR.glob("*.png"):
        old.unlink()

    font_bold_path = pick_font_path(FONT_CANDIDATES_BOLD)
    font_med_path = pick_font_path(FONT_CANDIDATES_MEDIUM)
    print(f"Using bold font:   {font_bold_path}")
    print(f"Using medium font: {font_med_path}")

    dims: Dict[str, Tuple[int, int]] = {}

    # 1. Clock set: c_* (#a5a5ae, Medium, upright height 22px -> stored width 22px)
    c_font = find_font_for_cap_height(font_med_path, target_cap_px=14)
    c_base, c_mid, _ = compute_digit_metrics(c_font, 16, 22)
    for digit in "0123456789":
        img = render_text_glyph(digit, c_font, 16, 22, COLOR_CLOCK, c_base)
        dims[f"c_{digit}.png"] = save_rotated_rgba(img, OUT_DIR / f"c_{digit}.png")
    dims["c_colon.png"] = save_rotated_rgba(
        render_colon(10, 22, COLOR_CLOCK, c_mid, diameter_px=2.8, spacing_px=7.6),
        OUT_DIR / "c_colon.png",
    )
    dims["c_dash.png"] = save_rotated_rgba(
        render_dash(12, 22, COLOR_CLOCK, c_mid, bar_w_px=5.5, bar_h_px=2.2),
        OUT_DIR / "c_dash.png",
    )
    dims["c_dot.png"] = save_rotated_rgba(
        render_dot(10, 22, COLOR_CLOCK, c_base, diameter_px=2.8),
        OUT_DIR / "c_dot.png",
    )

    # 2. Distance set: d_* (#ffffff, Bold, upright height 42px -> stored width 42px)
    d_font = find_font_for_cap_height(font_bold_path, target_cap_px=27)
    d_base, d_mid, _ = compute_digit_metrics(d_font, 26, 42)
    for digit in "0123456789":
        img = render_text_glyph(digit, d_font, 26, 42, COLOR_DIST, d_base)
        dims[f"d_{digit}.png"] = save_rotated_rgba(img, OUT_DIR / f"d_{digit}.png")
    dims["d_colon.png"] = save_rotated_rgba(
        render_colon(16, 42, COLOR_DIST, d_mid, diameter_px=5.2, spacing_px=14.0),
        OUT_DIR / "d_colon.png",
    )
    dims["d_dash.png"] = save_rotated_rgba(
        render_dash(16, 42, COLOR_DIST, d_mid, bar_w_px=9.5, bar_h_px=4.0),
        OUT_DIR / "d_dash.png",
    )
    dims["d_dot.png"] = save_rotated_rgba(
        render_dot(14, 42, COLOR_DIST, d_base, diameter_px=5.2),
        OUT_DIR / "d_dot.png",
    )
    for ch, up_w in [("k", 26), ("m", 38), ("f", 20), ("t", 20), ("i", 14)]:
        img = render_text_glyph(ch, d_font, up_w, 42, COLOR_DIST, d_base)
        dims[f"d_{ch}.png"] = save_rotated_rgba(img, OUT_DIR / f"d_{ch}.png")

    # 3. Speed set: s_* (#5feed9) and s_red_* (#f87171) (Bold, upright height 32px)
    s_font = find_font_for_cap_height(font_bold_path, target_cap_px=19)
    s_base, s_mid, _ = compute_digit_metrics(s_font, 20, 32)
    # Match unit font size across km/h and mph so optical height matches cleanly
    for prefix, color in [("s_", COLOR_SPEED), ("s_red_", COLOR_OVERSPEED)]:
        for digit in "0123456789":
            img = render_text_glyph(digit, s_font, 20, 32, color, s_base)
            dims[f"{prefix}{digit}.png"] = save_rotated_rgba(img, OUT_DIR / f"{prefix}{digit}.png")
        dims[f"{prefix}dash.png"] = save_rotated_rgba(
            render_dash(14, 32, color, s_mid, bar_w_px=7.5, bar_h_px=3.2),
            OUT_DIR / f"{prefix}dash.png",
        )
        dims[f"{prefix}kmh.png"] = save_rotated_rgba(
            render_unit_label("km/h", font_bold_path, 52, 24, color),
            OUT_DIR / f"{prefix}kmh.png",
        )
        dims[f"{prefix}mph.png"] = save_rotated_rgba(
            render_unit_label("mph", font_bold_path, 52, 24, color),
            OUT_DIR / f"{prefix}mph.png",
        )

    # 4. Roundabout exit badges: e_1..9 (24x24, #09090b digit on #2dd4bf circle)
    e_font = find_font_for_cap_height(font_bold_path, target_cap_px=10)
    for digit in "123456789":
        img = render_exit_badge(digit, e_font, size_px=24, margin_px=DRAW_MARGIN_PX)
        dims[f"e_{digit}.png"] = save_rotated_rgba(img, OUT_DIR / f"e_{digit}.png")

    return dims


def upright_midline(path: Path) -> float:
    im = Image.open(path).convert("RGBA").rotate(90, expand=True)
    bb = im.getbbox()
    assert bb is not None, f"Empty sprite: {path.name}"
    return (bb[1] + bb[3] - 1) / 2.0


def verify_all() -> None:
    files = sorted(OUT_DIR.glob("*.png"))
    assert len(files) == 66, f"Expected 66 sprites, found {len(files)}"

    errors: List[str] = []
    total_bytes = 0
    rows: List[Tuple[str, int, int, int, Tuple[int, int, int, int]]] = []

    for f in files:
        im = Image.open(f)
        sz = f.stat().st_size
        total_bytes += sz
        if im.mode != "RGBA":
            errors.append(f"{f.name}: mode={im.mode} (expected RGBA)")
        w, h = im.size
        bb = im.getbbox()
        if bb is None:
            errors.append(f"{f.name}: empty image")
            continue
        left, top, right, bottom = bb[0], bb[1], w - bb[2], h - bb[3]
        if min(left, top, right, bottom) < MIN_MARGIN_PX:
            errors.append(f"{f.name}: margin L={left} T={top} R={right} B={bottom} (<{MIN_MARGIN_PX}px)")
        rows.append((f.name, w, h, sz, (left, top, right, bottom)))

    # Midline alignment checks (in upright space)
    def avg_digit_mid(prefix: str) -> float:
        mids = [upright_midline(OUT_DIR / f"{prefix}{d}.png") for d in "0123456789"]
        return sum(mids) / len(mids)

    c_mid = avg_digit_mid("c_")
    d_mid = avg_digit_mid("d_")
    s_mid = avg_digit_mid("s_")
    sr_mid = avg_digit_mid("s_red_")

    checks = [
        ("c_colon.png", c_mid),
        ("c_dash.png", c_mid),
        ("d_dash.png", d_mid),
        ("s_dash.png", s_mid),
        ("s_red_dash.png", sr_mid),
    ]
    print("\n--- Alignment Checks (upright midline vs digit set avg) ---")
    for name, ref in checks:
        m = upright_midline(OUT_DIR / name)
        diff = abs(m - ref)
        ok = diff <= 1.0
        print(f"  {name:14s} mid={m:5.2f} ref={ref:5.2f} diff={diff:4.2f}px {'OK' if ok else 'FAIL'}")
        if not ok:
            errors.append(f"{name}: midline diff {diff:.2f}px > 1.0px")

    # Dot baseline alignment check for d_dot
    def upright_bottom(path: Path) -> int:
        im = Image.open(path).convert("RGBA").rotate(90, expand=True)
        bb = im.getbbox()
        assert bb is not None
        return bb[3]

    d_digit_bot = sum(upright_bottom(OUT_DIR / f"d_{d}.png") for d in "0123456789") / 10.0
    d_dot_bot = upright_bottom(OUT_DIR / "d_dot.png")
    dot_diff = abs(d_dot_bot - d_digit_bot)
    print(f"  d_dot.png      bot={d_dot_bot:5.2f} ref={d_digit_bot:5.2f} diff={dot_diff:4.2f}px {'OK' if dot_diff <= 1.0 else 'FAIL'}")
    if dot_diff > 1.0:
        errors.append(f"d_dot.png: baseline diff {dot_diff:.2f}px > 1.0px")

    # Speed unit dimensions parity
    unit_sizes = {n: Image.open(OUT_DIR / n).size for n in ["s_kmh.png", "s_mph.png", "s_red_kmh.png", "s_red_mph.png"]}
    if len(set(unit_sizes.values())) != 1:
        errors.append(f"Speed unit dims mismatch: {unit_sizes}")
    else:
        print(f"  unit dims      all match {next(iter(unit_sizes.values()))} OK")

    print("\n--- Generated Sprites ---")
    print(f"{'filename':16s} {'(w, h)':10s} {'bytes':>6s}  {'margins (L,T,R,B)'}")
    for name, w, h, sz, m in rows:
        print(f"{name:16s} ({w:2d}, {h:2d})  {sz:6d}  {m}")
    print(f"\nTotal: {len(rows)} files, {total_bytes} bytes ({total_bytes / 1024:.1f} KiB)")

    if errors:
        print("\nVERIFICATION FAILED:")
        for e in errors:
            print("  ERROR:", e)
        raise SystemExit(1)
    print("VERIFICATION PASSED: all checks green.")


if __name__ == "__main__":
    generate_all()
    verify_all()
