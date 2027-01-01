#!/bin/sh
# Make the maps of a region with the search and the roads for routes, and copy them to the iPhone over the cable.
#
#   tools/iphone_maps.sh folder name region...      for example: tools/iphone_maps.sh ~/maps Texas us/texas
#
# A region is a path of https://download.geofabrik.de/, such as us/texas or europe/monaco. Several regions make one set:
# without the internet, a route stays inside one set. Maps with other names stay on the iPhone.
# The files are kept in folder/name. A second start with the same name and regions only copies them. To make them again with new data,
# delete folder/name.
# Needs what tools/make_map.sh needs, afcclient and ideviceprovision (libimobiledevice), and the app on the iPhone.
# APP: the identifier of the installed app, if it is not found.
set -eu
[ $# -ge 3 ] || { sed -n '2,12s/^# \{0,1\}//p' "$0"; exit 2; }
tools=$(cd "$(dirname "$0")" && pwd)
folder=$1 name=$2
shift 2
case $name in *[!A-Za-z0-9\ -]*|'') echo "A name has letters, digits, spaces and - only"; exit 2 ;; esac
set=$folder/$(echo "$name" | tr ' ' '-')
mkdir -p "$set"
if [ "$(cat "$set/regions.txt" 2> /dev/null || true)" != "$*" ]; then
    [ ! -f "$set/regions.txt" ] || { echo "$set has other regions: $(cat "$set/regions.txt")"; exit 1; }
    mkdir -p "$folder/data" # large, and the same for all sets, as are the tools
    [ -x "$folder/python/bin/pip" ] || python3 -m venv "$folder/python"
    # Else make_map.sh would make its own, which it cannot through a link
    [ -x "$folder/python/bin/valhalla_build_tiles" ] || "$folder/python/bin/pip" install -q "$(sed -n 's/.*install -q \(pyvalhalla==[0-9.]*\).*/\1/p' "$tools/make_map.sh")"
    for f in data python planetiler.jar; do [ -e "$set/$f" ] || ln -sfn "../$f" "$set/$f"; done
    "$tools/make_map.sh" "$set" "$@"
    echo "$*" > "$set/regions.txt" # all is made
fi
cd "$set"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
idevice_id -l 2> /dev/null | grep -q . || { echo "The files are ready in $set. Connect the iPhone, unlock it, and start this again to copy them."; exit 1; }
if [ -z "${APP:-}" ]; then # a tool like atvloadly adds the team to the identifier
    mkdir "$work/profiles"
    ideviceprovision copy "$work/profiles" > /dev/null || true
    APP=$(cat "$work"/profiles/* 2> /dev/null | tr -d '\000' | grep -a -A1 '<key>application-identifier</key>' | sed -n 's/.*<string>[A-Z0-9]*\.\(dev\.roundgauge\.ios[^<]*\)<.*/\1/p' | grep -v widget | sort -u | head -n 1)
    [ -n "$APP" ] || { echo "Round Gauge was not found on the iPhone. Set APP to its identifier."; exit 1; }
fi

# The app sees a file only when it is complete
copy() {
    size=$(($(wc -c < "$1")))
    echo "$2: $((size / 1000000)) MB"
    printf 'put "%s" "Documents/maps/%s.part"\nmv "Documents/maps/%s.part" "Documents/maps/%s"\nls -l Documents/maps\nquit\n' "$1" "$2" "$2" "$2" \
        | afcclient --documents "$APP" > "$work/out" 2>&1 || true
    grep -F " $2" "$work/out" | grep -vF "$2.part" | grep -q " $size " || { cat "$work/out"; echo "$2 was not copied"; exit 1; }
}
for region in "$@"; do
    map=$(basename "$region")
    if [ $# -eq 1 ]; then to=$name; else to="$name $map"; fi
    copy "$map.pmtiles" "$to.pmtiles"
done
copy places.db "$name.db"
copy routes.tar "$name.tar"
echo "Done. Close the app and open it again."
