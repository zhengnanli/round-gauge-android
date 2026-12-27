#!/usr/bin/env python3
"""Make the search file of the phone app from OpenStreetMap data: places, streets and addresses.

make_places.py out.db region.osm.pbf...     (tools/make_map.sh calls it; needs the package osmium)
"""
import math
import sqlite3
import sys
from pathlib import Path

import osmium

# Tag, value: what the app shows. The first match counts. PlaceKind.java has the icons for the names.
KINDS = {
    "amenity": {"bank": "Bank", "atm": "ATM", "bureau_de_change": "Bank", "fuel": "Gas station", "charging_station": "Charging station",
                "hospital": "Hospital", "clinic": "Clinic", "doctors": "Doctor", "dentist": "Dentist", "pharmacy": "Pharmacy",
                "police": "Police", "fire_station": "Fire station", "restaurant": "Restaurant", "fast_food": "Fast food",
                "food_court": "Food court", "cafe": "Cafe", "ice_cream": "Ice cream", "bar": "Bar", "pub": "Bar", "biergarten": "Bar",
                "nightclub": "Night club", "car_wash": "Car wash", "car_rental": "Car rental", "parking": "Parking", "school": "School",
                "college": "College", "university": "University", "library": "Library", "theatre": "Theater", "cinema": "Cinema",
                "place_of_worship": "Place of worship", "townhall": "Town hall", "courthouse": "Courthouse", "post_office": "Post office"},
    "shop": {"supermarket": "Supermarket", "convenience": "Convenience store", "car_repair": "Car repair", "tyres": "Car repair",
             "car": "Car dealer", "car_parts": "Car parts", "mall": "Mall"},  # others: Shop
    "tourism": {"hotel": "Hotel", "motel": "Motel", "guest_house": "Hotel", "hostel": "Hotel", "museum": "Museum",
                "attraction": "Attraction", "zoo": "Zoo", "camp_site": "Campsite", "viewpoint": "Viewpoint"},
    "leisure": {"stadium": "Stadium", "park": "Park", "marina": "Marina"},
    "aeroway": {"aerodrome": "Airport"},
    "railway": {"station": "Station"},
    "place": {k: k.capitalize() for k in ("city", "town", "village", "hamlet", "suburb", "neighbourhood")},
}
# The markers of the wide view, where the map files have none
MARKS = {"Bank": "bank", "Gas station": "fuel", "Charging station": "charge", "Supermarket": "grocery", "Convenience store": "grocery",
         "Restaurant": "food", "Fast food": "food", "Food court": "food", "Cafe": "cafe", "Bar": "bar", "Shop": "shop", "Mall": "shop",
         "Hotel": "lodging", "Motel": "lodging", "Hospital": "hospital", "Police": "police", "Fire station": "fire", "Pharmacy": "pharmacy",
         "Car repair": "car", "Museum": "sight", "Stadium": "sight", "Zoo": "sight"}
TOWNS = ("city", "town", "village")
ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "living_street"}
CELL = 0.25  # degrees


def kind_of(tags):
    for key, names in KINDS.items():
        value = tags.get(key)
        if value in names:
            return names[value]
        if key == "shop" and value and value not in ("vacant", "no"):
            return "Shop"
    return None


def middle(way):
    """The middle node of a road, the center of the box of an area. None: the nodes are not in the file."""
    at = [n.location for n in way.nodes if n.location.valid()]
    if not at:
        return None
    if way.is_closed():
        lat, lon = [p.lat for p in at], [p.lon for p in at]
        return (min(lat) + max(lat)) / 2, (min(lon) + max(lon)) / 2
    p = at[len(at) // 2]
    return p.lat, p.lon


def read(path, towns, places, streets, addresses):
    seen = osmium.FileProcessor(path).with_locations().with_filter(
        osmium.filter.KeyFilter(*KINDS, "highway", "addr:housenumber"))
    for o in seen:
        if not (o.is_node() or o.is_way()):
            continue
        tags = o.tags
        name = tags.get("name")
        road = o.is_way() and tags.get("highway") in ROADS
        kind = None if road else kind_of(tags)
        number, street = tags.get("addr:housenumber"), tags.get("addr:street")
        if not (road and name) and not (kind and (name or kind in ("ATM", "Gas station"))) and not (number and street):
            continue
        at = (o.location.lat, o.location.lon) if o.is_node() else middle(o)
        if at is None:
            continue
        if road:
            streets.append((name, *at))
            continue
        if o.is_node() and tags.get("place") in TOWNS and name:
            towns.setdefault((int(at[0] // CELL), int(at[1] // CELL)), []).append((name, *at, tags.get("place")))
        if kind and (name or tags.get("brand") or tags.get("operator") or kind):
            places.append((name or tags.get("brand") or tags.get("operator") or kind, kind, *at))
        if number and street:
            addresses.append((f"{number} {street}", tags.get("addr:city"), *at))


def town(towns, lat, lon, memo={}):
    """The nearest city, town or village; a large one reaches farther. Looked up on a grid of about 1 km."""
    key = round(lat, 2), round(lon, 2)
    if key not in memo:
        best, found = math.inf, ""
        cy, cx = int(lat // CELL), int(lon // CELL)
        for y in range(cy - 1, cy + 2):
            for x in range(cx - 1, cx + 2):
                for name, a, b, size in towns.get((y, x), ()):
                    d = math.hypot(a - lat, (b - lon) * math.cos(math.radians(lat))) / {"city": 3, "town": 1.5}.get(size, 1)
                    if d < best:
                        best, found = d, name
        memo[key] = found
    return memo[key]


def add_marks(db):
    """The places with a marker, by map square of zoom 12"""
    db.executescript("DROP TABLE IF EXISTS mark; CREATE TABLE mark(square INTEGER, sign TEXT, lat REAL, lon REAL);")
    rows = []
    for name, kind, lat, lon in db.execute(f"SELECT name, kind, lat, lon FROM place WHERE kind IN ({','.join('?' * len(MARKS))})", list(MARKS)):
        x = int((lon + 180) / 360 * 4096)
        y = int((1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * 4096)
        rows.append((x * 4096 + y, "tesla" if kind == "Charging station" and "Tesla" in name else MARKS[kind], lat, lon))
    db.executemany("INSERT INTO mark VALUES(?, ?, ?, ?)", sorted(rows))
    db.execute("CREATE INDEX mark_square ON mark(square)")
    return len(rows)


def main():
    out, *regions = sys.argv[1:]
    towns, places, streets, addresses = {}, [], [], []
    for r in regions:
        read(r, towns, places, streets, addresses)
    rows = [(n, k if k in ("City", "Town", "Village") else f"{k}, {t}" if (t := town(towns, a, b)) else k, k, a, b) for n, k, a, b in places]
    one = {}  # a street has many ways: one row for each town
    for n, a, b in streets:
        one.setdefault((n, town(towns, a, b)), (a, b))
    rows += [(n, t, "Street", a, b) for (n, t), (a, b) in one.items()]
    homes = {}
    for n, c, a, b in addresses:
        homes.setdefault((n, c or town(towns, a, b)), (a, b))
    rows += [(n, t, "Address", a, b) for (n, t), (a, b) in homes.items()]

    part = Path(out + ".part")
    part.unlink(missing_ok=True)
    db = sqlite3.connect(part)
    db.executescript("""
        CREATE TABLE place(id INTEGER PRIMARY KEY, name TEXT, detail TEXT, kind TEXT, lat REAL, lon REAL);
        CREATE VIRTUAL TABLE words USING fts4(content="place", name, detail, tokenize=unicode61);""")
    db.executemany("INSERT INTO place(name, detail, kind, lat, lon) VALUES(?, ?, ?, round(?, 6), round(?, 6))", rows)
    db.executescript("INSERT INTO words(docid, name, detail) SELECT id, name, detail FROM place; INSERT INTO words(words) VALUES('optimize');")
    add_marks(db)
    db.commit()
    db.execute("VACUUM")
    db.close()
    part.replace(out)
    print(f"{out}: {len(places)} places, {len(one)} streets, {len(homes)} addresses")


if __name__ == "__main__":
    main()
