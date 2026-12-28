#!/usr/bin/env python3
"""Make the search file of the phone app: places, streets and addresses of OpenStreetMap, and more places and addresses of Overture Maps.

make_places.py out.db region.osm.pbf...     (tools/make_map.sh calls it; needs the packages osmium and duckdb)

Beside each region.osm.pbf there must be its outline, region.poly. Overture is read over the internet.
"""
import collections
import csv
import math
import re
import sqlite3
import sys
import tempfile
import unicodedata
import urllib.request
from pathlib import Path

import duckdb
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
OVERTURE = "overturemaps-us-west-2"  # the public store of Overture Maps
# Their categories that have a name in KINDS. The others keep their own: "home_service" is "Home service"
SAME = {"bank_or_credit_union": "Bank", "atm": "ATM", "gas_station": "Gas station", "fueling_station": "Gas station",
        "ev_charging_station": "Charging station", "hospital": "Hospital", "primary_care_or_general_clinic": "Clinic", "dental_clinic": "Dentist",
        "pharmacy_and_drug_store": "Pharmacy", "police_station": "Police", "fire_station": "Fire station", "restaurant": "Restaurant",
        "casual_eatery": "Restaurant", "fast_food_restaurant": "Fast food", "coffee_shop": "Cafe", "cafe": "Cafe", "bar": "Bar",
        "dance_club": "Night club", "college_university": "College", "elementary_school": "School", "middle_school": "School",
        "high_school": "School", "christian_place_of_worship": "Place of worship", "grocery_store": "Supermarket",
        "convenience_store": "Convenience store", "auto_dealer": "Car dealer", "vehicle_parts_store": "Car parts", "shopping_mall": "Mall",
        "stadium_arena": "Stadium", "movie_theater": "Cinema"}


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
            if name:
                streets.append((name, *at))
            continue
        if o.is_node() and tags.get("place") in TOWNS and name:
            towns.setdefault((int(at[0] // CELL), int(at[1] // CELL)), []).append((name, *at, tags.get("place")))
        if kind and (name or tags.get("brand") or tags.get("operator") or kind):
            places.append((name or tags.get("brand") or tags.get("operator") or kind, kind, *at))
        if number and street:
            addresses.append((number, street, tags.get("addr:city"), *at))


def spaced(name):
    """GoldenGateNoodleBBQ is Golden Gate Noodle BBQ. Two capitals are not enough: McDonald's, AutoZone"""
    return re.sub(r"\S+", lambda m: re.sub(r"(?<=[a-z])(?=[A-Z])", " ", m[0]) if len(re.findall(r"[a-z](?=[A-Z])", m[0])) > 1 else m[0], name)


def overture():
    """A database that reads Overture Maps, and the folder of its newest release"""
    with urllib.request.urlopen(f"https://{OVERTURE}.s3.amazonaws.com/?list-type=2&prefix=release/&delimiter=/") as answer:
        release = max(re.findall(r"<Prefix>(release/[\d.-]+)/</Prefix>", answer.read().decode()))
    db = duckdb.connect()
    db.execute("INSTALL httpfs; LOAD httpfs; INSTALL spatial; LOAD spatial; SET s3_region='us-west-2'; SET memory_limit='6GB'; SET threads=6; SET temp_directory='duckdb.tmp'")
    return db, f"s3://{OVERTURE}/{release}"


def inside(region):
    """The condition that a row of Overture is in a region (region.osm.pbf, with region.poly beside it)"""
    rings, ring = [], []
    for line in Path(region.removesuffix(".osm.pbf") + ".poly").read_text().splitlines()[1:]:
        part = line.split()
        if len(part) == 2 and line[0].isspace():
            ring.append((float(part[0]), float(part[1])))
        elif part == ["END"] and ring:
            rings.append(ring)
            ring = []
    shape = "MULTIPOLYGON(" + ",".join("((" + ",".join(f"{x} {y}" for x, y in [*p, p[0]]) + "))" for p in rings) + ")"
    x, y = [p[0] for q in rings for p in q], [p[1] for q in rings for p in q]
    return (f"bbox.xmin BETWEEN {min(x)} AND {max(x)} AND bbox.ymin BETWEEN {min(y)} AND {max(y)} "
            f"AND ST_Contains(ST_GeomFromText('{shape}'), ST_Point(bbox.xmin, bbox.ymin))")


def more_places(db, store, regions):
    """The places of Overture Maps in the regions: name, kind, lat, lon. Without closed and doubtful ones."""
    found = []
    for r in regions:
        found += db.execute(f"""SELECT names.primary, basic_category, bbox.ymin, bbox.xmin
            FROM read_parquet('{store}/theme=places/type=place/*')
            WHERE {inside(r)} AND names.primary IS NOT NULL AND confidence >= 0.6 AND coalesce(operating_status, 'open') = 'open'
              AND sources[1].dataset != 'BrightQuery' -- registered firms, often at the home of the owner
            ORDER BY confidence DESC, id""").fetchall()
    return [(spaced(n.strip()), SAME.get(c) or (c or "place").replace("_", " ").capitalize(), a, b) for n, c, a, b in found]


def doors(db, store, regions, addresses):
    """All addresses of Overture and OpenStreetMap by street: yields street, town (or None), {number: (lat, lon)}"""
    db.execute("CREATE TABLE door(street TEXT, town TEXT, number TEXT, lat DOUBLE, lon DOUBLE, source INTEGER)")
    for r in regions:
        db.execute(f"""INSERT INTO door SELECT trim(street), coalesce(postal_city, CASE WHEN len(address_levels) > 1 THEN address_levels[-1].value END),
                trim(number), bbox.ymin, bbox.xmin, 0 FROM read_parquet('{store}/theme=addresses/type=address/*')
            WHERE {inside(r)} AND trim(street) != '' AND trim(number) NOT IN ('', '0')""")
    with tempfile.NamedTemporaryFile("w", suffix=".csv", newline="", encoding="utf-8") as f:
        csv.writer(f, lineterminator="\n").writerows((" ".join(s.split()), c or "", n, a, b, 1) for n, s, c, a, b in addresses)
        f.flush()
        db.execute(f"INSERT INTO door SELECT street, nullif(town, ''), number, lat, lon, source FROM read_csv('{f.name}', auto_detect=false, header=false, delim=',', quote='\"', escape='\"', columns="
                   "{street: 'TEXT', town: 'TEXT', number: 'TEXT', lat: 'DOUBLE', lon: 'DOUBLE', source: 'INTEGER'})")
    # Without a town, a street of the same name 10 km away is another one
    rows = db.execute("""SELECT street, town, lower(replace(number, ' ', '')), lat, lon, concat_ws('|', lower(street), lower(town),
            CASE WHEN town IS NULL THEN concat(round(lat, 1), ' ', round(lon, 1)) END) AS one FROM door ORDER BY one, source""")
    last, street, where, numbers = None, None, None, {}
    while some := rows.fetchmany(100000):
        for s, t, n, a, b, one in some:
            if one != last:
                if numbers:
                    yield street, where, numbers
                last, street, where, numbers = one, s, t, {}
            numbers.setdefault(n, (a, b))
    if numbers:
        yield street, where, numbers


def new_ones(places, more):
    """Those of more that places does not have: no place with the same name, or a longer or shorter one, within about 200 m"""
    near, new = {}, []

    def add(name, lat, lon):
        near.setdefault((int(lat // 0.002), int(lon // 0.002)), []).append(name)

    def plain(name):
        return re.sub(r"[\W_]+", "", unicodedata.normalize("NFKD", name.lower()))

    for n, _, a, b in places:
        add(plain(n), a, b)
    for n, k, a, b in more:
        p, y, x = plain(n), int(a // 0.002), int(b // 0.002)
        if len(p) < 2 or any(p == o or min(len(p), len(o)) > 4 and (p.startswith(o) or o.startswith(p))
                             for i in (-1, 0, 1) for j in (-1, 0, 1) for o in near.get((y + i, x + j), ())):
            continue
        add(p, a, b)
        new.append((n, k, a, b))
    return new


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


def add_terms(db):
    """The words of the names and how often each occurs: the app looks here when a word has a typing fault"""
    seen = collections.Counter()
    for (name,) in db.execute("SELECT name FROM place WHERE kind != 'Address' AND name IS NOT NULL"):
        plain = "".join(c for c in unicodedata.normalize("NFD", name.lower()) if not unicodedata.combining(c))
        seen.update(set(re.findall(r"[^\W\d_]{4,}", re.sub(r"['\u2019]s\b", "s", plain))))
    db.executescript("DROP TABLE IF EXISTS term; CREATE TABLE term(word TEXT PRIMARY KEY, n INTEGER) WITHOUT ROWID;")
    db.executemany("INSERT INTO term VALUES(?, ?)", sorted((w, n) for w, n in seen.items() if n > 1))
    return sum(n > 1 for n in seen.values())


def main():
    out, *regions = sys.argv[1:]
    towns, places, streets, addresses = {}, [], [], []
    for r in regions:
        read(r, towns, places, streets, addresses)
    db2, store = overture()
    more = new_ones(places, more_places(db2, store, regions))

    def detailed(some):
        return [(n, k if k in ("City", "Town", "Village") else f"{k}, {t}" if (t := town(towns, a, b)) else k, k, a, b) for n, k, a, b in some]

    one = {}  # a street has many ways: one row for each town
    for n, a, b in streets:
        one.setdefault((n, town(towns, a, b)), (a, b))

    part = Path(out + ".part")
    part.unlink(missing_ok=True)
    db = sqlite3.connect(part)
    db.executescript("""
        CREATE TABLE place(id INTEGER PRIMARY KEY, name TEXT, detail TEXT, kind TEXT, lat REAL, lon REAL);
        CREATE TABLE door(street INTEGER, number TEXT, lat INTEGER, lon INTEGER, PRIMARY KEY(street, number)) WITHOUT ROWID; -- 1e-5 degrees
        CREATE VIRTUAL TABLE words USING fts4(content="place", name, detail, tokenize=unicode61);""")
    insert = "INSERT INTO place(name, detail, kind, lat, lon) VALUES(?, ?, ?, round(?, 6), round(?, 6))"
    db.executemany(insert, detailed(places))
    add_marks(db)  # only of OpenStreetMap, as in the map files
    db.executemany(insert, detailed(more))
    street, houses, known = db.execute("SELECT max(id) FROM place").fetchone()[0] or 0, 0, {}
    for n, t, numbers in doors(db2, store, regions, addresses):
        street += 1
        a, b = list(numbers.values())[len(numbers) // 2]
        t = (t.title() if t.isupper() else t) if t else town(towns, a, b)
        db.execute("INSERT INTO place VALUES(?, ?, ?, 'Street', round(?, 6), round(?, 6))", (street, n, t, a, b))
        db.executemany("INSERT INTO door VALUES(?, ?, ?, ?)", [(street, k, round(p * 1e5), round(q * 1e5)) for k, (p, q) in numbers.items()])
        known.setdefault(n.lower(), []).append((a, b))
        houses += len(numbers)
    # The streets without addresses. The others are there, with the town of the addresses
    db.executemany(insert, [(n, t, "Street", a, b) for (n, t), (a, b) in one.items()
                            if not any(abs(a - p) < 0.02 and abs(b - q) < 0.02 for p, q in known.get(n.lower(), ()))])
    db.executescript("INSERT INTO words(docid, name, detail) SELECT id, name, detail FROM place; INSERT INTO words(words) VALUES('optimize');")
    add_terms(db)
    db.commit()
    db.execute("VACUUM")
    db.close()
    part.replace(out)
    print(f"{out}: {len(places)} places, {len(more)} more of Overture, {len(one)} streets, {houses} addresses")


if __name__ == "__main__":
    main()
