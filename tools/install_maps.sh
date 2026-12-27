#!/bin/sh
# Copy the maps of tools/make_map.sh to the phone app: tools/install_maps.sh folder [name]
# With a name the maps are added to those on the phone, else they take the place of the main ones.
# The app must be installed and opened once. Needs adb.
set -eu
[ $# -eq 1 ] || [ $# -eq 2 ] || { sed -n '2,4s/^# \{0,1\}//p' "$0"; exit 2; }
to=/sdcard/Android/data/dev.roundgauge.map/files/maps
if [ $# -eq 2 ]; then
    case $2 in *[!A-Za-z0-9-]*|'') echo "A name has letters, digits and - only"; exit 2 ;; esac
    to=$to/$2
fi
adb shell mkdir -p "$to"
[ $# -eq 1 ] || adb shell "echo '$2' > '$to/name.txt'"
for f in "$1"/*.pmtiles "$1/routes.tar" "$1/places.db"; do
    [ -f "$f" ] || { echo "$f is missing"; exit 1; }
    adb push "$f" "$to/"
done
adb shell am force-stop dev.roundgauge.map # it looks for the maps when it starts
