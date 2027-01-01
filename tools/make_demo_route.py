#!/usr/bin/env python3
"""Make the demo drive in San Francisco from the roads of tools/make_map.sh, so that the car stays on them.

folder/python/bin/python tools/make_demo_route.py folder     (the folder of make_map.sh, with us/california/norcal)
"""
import json
import math
import sys
from pathlib import Path

import valhalla
from valhalla.config import get_config

FAST, SLOW, BRAKE = 14, 6, 30  # m/s, m/s, meters before and after a corner
# Latitude, longitude and direction in the middle of blocks: a corner of a divided road may be on the wrong side
STOPS = [(37.80042, -122.43225, 260), (37.79974, -122.43760, 260), (37.80300, -122.44350, 350), (37.80600, -122.43900, 90),
         (37.80300, -122.43140, 170), (37.80042, -122.43225, 260)]
OUT = Path(__file__).resolve().parent.parent / "shared/src/commonMain/composeResources/files/san_francisco.txt"


def meters(a, b):
    return math.hypot((b[0] - a[0]) * 111195, (b[1] - a[1]) * 111195 * math.cos(math.radians(a[0])))


def bearing(a, b):
    return math.degrees(math.atan2((b[1] - a[1]) * math.cos(math.radians(a[0])), b[0] - a[0]))


def line(s):
    out, v, i = [], [0, 0], 0
    while i < len(s):
        for k in range(2):
            bits = shift = 0
            while True:
                c = ord(s[i]) - 63
                i, bits, shift = i + 1, bits | (c & 31) << shift, shift + 5
                if c < 32:
                    break
            v[k] += ~(bits >> 1) if bits & 1 else bits >> 1
        out.append((v[0] / 1e6, v[1] / 1e6))
    return out


def main():
    folder = Path(sys.argv[1]).resolve()
    actor = valhalla.Actor(get_config(tile_extract=str(folder / "routes.tar"), tile_dir=str(folder), verbose=False))
    stops = [{"lat": a, "lon": b, "heading": h, "heading_tolerance": 45, "type": "through" if 0 < i < len(STOPS) - 1 else "break"}
             for i, (a, b, h) in enumerate(STOPS)]
    leg = actor.route({"locations": stops, "costing": "auto"})["trip"]["legs"][0]
    points = line(leg["shape"])
    sides = {9: "R", 10: "R", 11: "R", 14: "L", 15: "L", 16: "L"}
    turns = {m["begin_shape_index"]: (sides.get(m["type"], "S"), m.get("street_names", ["the road"])[0]) for m in leg["maneuvers"][:-1]}
    # Points no farther apart than the braking distance; a turn keeps its name
    path = []
    for i, p in enumerate(points):
        if path and meters(path[-1][0], p) < 1 and i not in turns:
            continue
        if path:
            a, n = path[-1][0], int(meters(path[-1][0], p) // BRAKE)
            path += [((a[0] + (p[0] - a[0]) * k / (n + 1), a[1] + (p[1] - a[1]) * k / (n + 1)), None) for k in range(1, n + 1)]
        path.append((p, turns.get(i)))
    corners = [path[i][0] for i in range(1, len(path) - 1)
               if abs((bearing(path[i][0], path[i + 1][0]) - bearing(path[i - 1][0], path[i][0]) + 180) % 360 - 180) > 25]
    rows = ["# Demo drive around the Marina in San Francisco. Data (c) OpenStreetMap contributors, ODbL. Made by tools/make_demo_route.py.",
            "# latitude longitude m/s, and at a turn: L, R or S (straight on) and the street that follows"]
    for (p, turn) in path:
        speed = SLOW if any(meters(p, c) < BRAKE for c in corners) else FAST
        rows.append(f"{p[0]:.6f} {p[1]:.6f} {speed}" + (f" {turn[0]} {turn[1]}" if turn else ""))
    OUT.write_text("\n".join(rows) + "\n")
    print(f"{len(path)} points, {sum(meters(a[0], b[0]) for a, b in zip(path, path[1:])):.0f} m, {len(turns)} turns")


if __name__ == "__main__":
    main()
