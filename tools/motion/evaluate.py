#!/usr/bin/env python3
"""Evaluate fixed-grid Banana originals and rasterized production vectors (Pillow, NumPy, SciPy)."""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage

# Acceptance gates frozen before motion fitting. Units are the production 24dp viewport.
STEPS = 96
SCALE = 8
SIZE = SCALE * 24
ANCHORS = (2, 3, 4, 5, 6)
MIN_ANCHOR_IOU = .48
MIN_MEAN_IOU = .60
MIN_GAIN = .03
MAX_ADJACENT_CHANGE = .14
MAX_CONTOUR_STEP = .85
MAX_CENTER_STEP = .28
MAX_CENTER_DRIFT = 3.2
MAX_AREA_STEP = .12
AREA_FLOOR = .65
AREA_CEILING = 1.30
GRID = {"B": (110, 172.25), "C": (133, 166.75)}
ROWS = {"PLAY_PAUSE": (245, 440), "SEARCH_BACK": (465, 645)}
INK = 110
CROSS = ndimage.generate_binary_structure(2, 1)


def mask(image):
    return np.asarray(image.convert("L")) < INK


def bounds(m):
    y, x = np.nonzero(m)
    return x.min(), y.min(), x.max() + 1, y.max() + 1


def center(m):
    y, x = np.nonzero(m)
    return np.array([x.mean(), y.mean()])


def iou(a, b):
    return np.count_nonzero(a & b) / np.count_nonzero(a | b)


def topology(m):
    labels, _ = ndimage.label(m, structure=CROSS)
    components = int(np.count_nonzero(np.bincount(labels.ravel())[1:] >= 4))
    missing = ndimage.binary_fill_holes(m) & ~m
    labs, _ = ndimage.label(missing, structure=CROSS)
    holes = int(np.count_nonzero(np.bincount(labs.ravel())[1:] >= 4))
    return components, holes


def source_cells(source, sheet, symbol):
    im = Image.open(source / f"banana-{sheet}.original").convert("L")
    assert im.size == (1600, 900)
    origin, pitch = GRID[sheet]
    top, bottom = ROWS[symbol]
    return [im.crop((round(origin + pitch * i) - 80, top,
                     round(origin + pitch * i) + 80, bottom)) for i in range(9)]


def rank(source):
    out = {}
    for sheet in GRID:
        out[sheet] = {}
        for symbol in ROWS:
            frames = [mask(im) for im in source_cells(source, sheet, symbol)]
            change = [1 - iou(a,b) for a,b in zip(frames, frames[1:])]
            out[sheet][symbol] = {
                "ink_px": [int(m.sum()) for m in frames],
                "centers_px": [center(m).round(1).tolist() for m in frames],
                "components_holes": [topology(m) for m in frames],
                "neighbor_change": np.round(change, 3).tolist(),
                "endpoint_iou": np.round([iou(m, frames[-1]) for m in frames], 3).tolist(),
            }
    return out


def raster(paths):
    # This renderer is independent of Android and uses the dispatched production vertices.
    im = Image.new("L", (SIZE, SIZE), 255)
    draw = ImageDraw.Draw(im)
    for mode, closed, width, points in paths:
        pts = [(round(x * SCALE), round(y * SCALE)) for x, y in points]
        if mode == "FILL":
            draw.polygon(pts, fill=0)
        else:
            n = max(1, round(width * SCALE))
            draw.line(pts + ([pts[0]] if closed else []), fill=0, width=n, joint="curve")
            r = n / 2
            for x, y in pts:
                draw.ellipse((x-r, y-r, x+r, y+r), fill=0)
    return im


def load_vectors(path):
    frames = {s: [] for s in ROWS}
    for line in path.read_text().splitlines():
        symbol, idx, geometry = line.split("|", 2)
        assert int(idx) == len(frames[symbol])
        paths = []
        for item in geometry.split(";"):
            style, closed, width, points = item.split(",", 3)
            paths.append((style, closed == "true", float(width),
                          [tuple(map(float, point.split(":"))) for point in points.split(",")]))
        frames[symbol].append(raster(paths))
    assert all(len(s) == STEPS+1 for s in frames.values())
    return frames


def aligned_source(source, sheet, symbol, start):
    # One scale and offset fixed using frame zero. Later frames keep their source coordinates.
    cells = source_cells(source, sheet, symbol)
    x0, y0, x1, y1 = bounds(mask(cells[0]))
    bx0, by0, bx1, by1 = bounds(mask(start))
    scale = max(bx1-bx0, by1-by0) / max(x1-x0, y1-y0)
    return [cell.transform((SIZE, SIZE), Image.Transform.AFFINE,
                           (1/scale, 0, x0-bx0/scale, 0, 1/scale, y0-by0/scale),
                           resample=Image.Resampling.BICUBIC, fillcolor=255)
            for cell in cells]


def summarize(symbol, current, old, source, strict=True):
    masks, baseline, samples = [list(map(mask, frames)) for frames in (current, old, source)]
    def ious(frames):
        return [iou(frames[i * STEPS // 8], samples[i]) for i in ANCHORS]
    new, previous = ious(masks), ious(baseline)
    m = np.array(masks)
    ink = m.sum(axis=(1,2))
    centers = np.array([center(f) for f in m]) / SCALE
    topo = [topology(f) for f in m]
    # Symmetric 95th-percentile boundary displacement avoids an isolated raster pixel.
    contours = [f & ~ndimage.binary_erosion(f) for f in m]
    dist = [ndimage.distance_transform_edt(~f) for f in contours]
    contour_step = max(max(np.percentile(a_dist[b], 95), np.percentile(b_dist[a], 95))
                       for a, b, a_dist, b_dist in zip(contours, contours[1:], dist, dist[1:])) / SCALE
    results = {
        "anchors": list(ANCHORS),
        "anchor_iou": np.round(new, 4).tolist(), "v3_anchor_iou": np.round(previous, 4).tolist(),
        "mean_gain": float(np.mean(new) - np.mean(previous)),
        "max_mask_change": max(1-iou(a,b) for a,b in zip(m,m[1:])),
        "max_contour_step_dp": contour_step,
        "max_center_step_dp": np.linalg.norm(np.diff(centers, axis=0), axis=1).max(),
        "max_center_drift_dp": np.linalg.norm(centers-centers[0], axis=1).max(),
        "max_area_step": (np.abs(np.diff(ink))/ink[:-1]).max(),
        "min_area_ratio": ink.min() / min(ink[0], ink[-1]),
        "max_area_ratio": ink.max() / max(ink[0], ink[-1]),
        "topology_runs": [(i, state) for i,state in enumerate(topo) if not i or state != topo[i-1]],
        "endpoint_iou": [iou(masks[i], baseline[i]) for i in [0, -1]],
    }
    counts = [t[0] for t in topo]
    holes = [t[1] for t in topo]
    if symbol == "PLAY_PAUSE":
        safe_topology = counts[0] == 1 and counts[-1] == 2 and counts == sorted(counts) and not any(holes)
    else:
        safe_topology = max(counts) <= 2 and counts[0] == counts[-1] == 1 and holes == sorted(holes, reverse=True)
    results["pass"] = bool(
        min(new) >= MIN_ANCHOR_IOU and np.mean(new) >= MIN_MEAN_IOU and results["mean_gain"] >= MIN_GAIN
        and results["max_mask_change"] <= MAX_ADJACENT_CHANGE and contour_step <= MAX_CONTOUR_STEP
        and results["max_center_step_dp"] <= MAX_CENTER_STEP and results["max_center_drift_dp"] <= MAX_CENTER_DRIFT
        and results["max_area_step"] <= MAX_AREA_STEP and results["min_area_ratio"] >= AREA_FLOOR
        and results["max_area_ratio"] <= AREA_CEILING and safe_topology
        and min(results["endpoint_iou"]) >= (.997 if strict else .96)
    )
    return results


def preview(path, sequences):
    rendered = []
    for i in [*range(0, STEPS+1, 2), *range(STEPS-2, 0, -2)]:
        frame = Image.new("RGB", (630, 462), "white")
        draw = ImageDraw.Draw(frame)
        for col, label in enumerate(("Original Banana anchors", "v3 vector", "v4 vector")):
            draw.text((col*210+7, 8), label, fill="#143748", font_size=14)
        draw.text((8, 425), f"Source frames held at their nearest original anchors    progress {i/STEPS:0.3f}", fill="#143748", font_size=14)
        for row, (name, source, before, after) in enumerate(sequences):
            draw.text((7, 34+193*row), name, fill="#143748", font_size=13)
            for col, tile in enumerate((source[round(i*8/STEPS)], before[i], after[i])):
                frame.paste(tile.convert("RGB").resize((160,160), Image.Resampling.LANCZOS),
                            (18+210*col, 52+193*row))
        rendered.append(frame)
    rendered[0].save(path, save_all=True, append_images=rendered[1:], loop=0, duration=55, optimize=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--current", type=Path)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--native", type=Path, help="Optional Android-rendered frame directory")
    parser.add_argument("--preview", type=Path)
    parser.add_argument("--require-pass", action="store_true")
    args = parser.parse_args()
    if not args.current:
        print(json.dumps(rank(args.source), indent=2))
        return
    before = load_vectors(args.baseline)
    after = load_vectors(args.current)
    chosen = {"PLAY_PAUSE": "B", "SEARCH_BACK": "C"}
    results = {}
    sequences = []
    for symbol, sheet in chosen.items():
        source = aligned_source(args.source, sheet, symbol, before[symbol][0])
        current = after[symbol]
        if args.native:
            current = [Image.open(args.native / f"{symbol}-{i:02d}.png").convert("RGB") for i in range(STEPS+1)]
        results[symbol] = summarize(symbol, current, before[symbol], source, strict=not args.native)
        sequences.append((symbol, source, before[symbol], current))
    if args.preview:
        preview(args.preview, sequences)
    print(json.dumps(results, indent=2))
    if args.require_pass and not all(m["pass"] for m in results.values()):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
