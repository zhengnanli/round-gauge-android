#!/bin/sh
# Make the map files for the gauge and for the phone app from OpenStreetMap data.
#
#   tools/make_map.sh folder region...      for example: tools/make_map.sh ~/maps us/california/norcal europe/monaco
#
# A region is a path of https://download.geofabrik.de/ such as europe/monaco. For the states of the USA,
# us/name is enough; California has two parts, us/california/norcal and us/california/socal.
# *.pmtiles: the map, for both. Copy them to the top folder of a FAT32 card.
# routes.tar, places.db: roads for the navigation and names for the search (also from Overture Maps), of all regions given. For the phone only.
# Needs curl, Python 3, Java 21 or newer, and about 10 GB of free disk space. The first run also
# downloads 1.3 GB of coastlines and lakes.
set -eu
[ $# -ge 2 ] || { sed -n '2,12s/^# \{0,1\}//p' "$0"; exit 2; }
version=v0.10.2
checksum=f310bd0413e2e4512b27f4046d418664e8e1d3bf31603c2a70e23de06c167e4d
tools=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$1"
cd "$1"
shift
sum() { if command -v sha256sum > /dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }
if [ ! -f planetiler.jar ] || [ "$(sum planetiler.jar)" != "$checksum" ]; then
    curl -fL -o planetiler.jar "https://github.com/onthegomap/planetiler/releases/download/$version/planetiler.jar"
    [ "$(sum planetiler.jar)" = "$checksum" ] || { echo "planetiler.jar is damaged"; exit 1; }
fi
[ -x python/bin/valhalla_build_tiles ] || python3 -m venv python
python/bin/pip install -q pyvalhalla==3.9.3 osmium==4.4.0 duckdb==2.0.1
files=
for region in "$@"; do
    case $region in us/*) path=north-america/$region ;; *) path=$region ;; esac
    name=$(basename "$region")
    [ -f "$name.osm.pbf" ] || { curl -fL -o part "https://download.geofabrik.de/$path-latest.osm.pbf" && mv part "$name.osm.pbf"; }
    [ -f "$name.poly" ] || curl -fsSL -o "$name.poly" "https://download.geofabrik.de/$path.poly"
    # The gauge reads zoom 14 only, the phone all of them.
    java -Xmx"${MEMORY:-4g}" -jar planetiler.jar --osm-path="$name.osm.pbf" --polygon="$name.poly" --output="$name.pmtiles" \
        --force --download --minzoom=5 --maxzoom=14 --languages=en \
        --only-layers=landcover,landuse,park,water,waterway,building,transportation,transportation_name,place,poi
    files="$files $name.osm.pbf"
done
python/bin/python "$tools/make_places.py" places.db $files
rm -rf routes routes.tar
PATH=$PWD/python/bin:$PATH
valhalla_build_config --mjolnir-tile-dir "$PWD/routes" --mjolnir-tile-extract "$PWD/routes.tar" --mjolnir-concurrency "${THREADS:-4}" \
    --mjolnir-include-bicycle False --mjolnir-include-pedestrian False > routes.json
valhalla_build_tiles -c routes.json $files
valhalla_build_extract -c routes.json -v
rm -r routes
ls -l "$PWD"/*.pmtiles "$PWD/places.db" "$PWD/routes.tar"
