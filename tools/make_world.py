#!/usr/bin/env python3
"""Make the small world map of the phone app: what it shows beyond the files of tools/make_map.sh.

tools/make_world.py natural_earth_vector.sqlite    (Planetiler leaves it, zipped, in folder/data/sources)
Data: Natural Earth, public domain.
"""
import json
import sqlite3
import struct
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "shared/src/commonMain/composeResources/files/world.json"
WANT = {  # kind: table, condition
    "water": [("ne_50m_ocean", "1"), ("ne_50m_lakes", "1")],
    "road": [("ne_10m_roads", "type = 'Major Highway'")],
    "state": [("ne_50m_admin_1_states_provinces_lines", "1")],
    "country": [("ne_50m_admin_0_boundary_lines_land", "1")],
    "city": [("ne_10m_populated_places", "scalerank <= 7")],
}


def geometry(b):
    """Well-known binary to GeoJSON, rounded to 0.001 degree (100 m); None when nothing is left"""
    at = 0

    def number(form):
        nonlocal at
        at += struct.calcsize(form)
        return struct.unpack_from(form, b, at - struct.calcsize(form))

    def line(ring):
        points = []
        for _ in range(number("<I")[0]):
            p = [round(v, 3) for v in number("<2d")]
            if not points or points[-1] != p:
                points.append(p)
        return points if len(points) >= (4 if ring else 2) else None

    def shape():
        assert number("<B")[0] == 1
        kind = number("<I")[0]
        if kind == 1:
            return kind, [round(v, 3) for v in number("<2d")]
        if kind == 2:
            return kind, line(False)
        if kind == 3:
            rings = [line(True) for _ in range(number("<I")[0])]
            return kind, [r for r in rings if r] if rings and rings[0] else None
        assert kind in (5, 6), kind
        return kind, [p for p in (shape()[1] for _ in range(number("<I")[0])) if p]

    kind, points = shape()
    return {"type": {1: "Point", 2: "LineString", 3: "Polygon", 5: "MultiLineString", 6: "MultiPolygon"}[kind], "coordinates": points} if points else None


def main():
    db = sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True)
    features = []
    for kind, tables in WANT.items():
        count = len(features)
        for table, condition in tables:
            fields = "coalesce(name_en, name), scalerank" if kind == "city" else "null, null"
            for shape, name, rank in db.execute(f"SELECT geometry, {fields} FROM {table} WHERE {condition}"):
                g = geometry(shape)
                if g:
                    features.append({"type": "Feature", "properties": {"kind": kind} | ({"name": name, "rank": rank} if name else {}), "geometry": g})
        print(kind, len(features) - count)
    OUT.write_text(json.dumps({"type": "FeatureCollection", "features": features}, ensure_ascii=False, separators=(",", ":")))
    print(f"{OUT.name} {OUT.stat().st_size / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
