<div align="center">

# Round Gauge for Android

**An offline map with turn-by-turn navigation, and the companion of the [Round Gauge](https://github.com/zhengnanli/round-gauge).**

![License: MIT](https://img.shields.io/badge/license-MIT-ff4fa3)
![Android 13+](https://img.shields.io/badge/Android-13%2B-12a5b8)
![Map: OpenStreetMap](https://img.shields.io/badge/map-OpenStreetMap-1b6fa8)

| Vice | Night | Day |
|:---:|:---:|:---:|
| <img src="docs/vice.webp" alt="Map of San Francisco in the theme Vice" width="260"> | <img src="docs/night.webp" alt="Map of the Bay Area in the theme Night" width="260"> | <img src="docs/day.webp" alt="Map of San Francisco in the theme Day" width="260"> |

</div>

The app works alone as a navigator. With a [Round Gauge](https://github.com/zhengnanli/round-gauge), a round screen beside the air vent, it also
sends the position over Bluetooth, so that the gauge can draw its own map.

## What it does

- **Search** for places, streets and addresses, or tap a sign or hold a point on the map. Links to places from other apps open here too.
- **Turn by turn:** the next two turns, the arrival time, and a voice. It finds a new route when you leave the old one.
- **Avoid tolls:** on the card of a place and during the drive. Where no way is free of tolls, it takes one with few.
- **N** keeps north up. The round button beside it returns to your position.
- **Links of Google Maps:** in Google Maps, tap Share and choose Round Gauge, or paste the link, an address or
  coordinates into the search. To open such links with one tap, use "Open Google Maps links here" in the menu.
- **Themes:** Vice, Night, Day, Sunset, Forest, Ocean, Paper and Mono. The map of the gauge takes the same colors.
- **Set as home** shows your home on the phone and on the gauge.

## Install

You need a 64-bit ARM phone with Android 13 or newer, Java 21 and the Android SDK.

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Maps

| Way | Map and search | Routes |
|---|---|---|
| Look at a place while online | The map loads, and up to 500 MB of what you saw are kept. No search | From the internet |
| "Offline maps" in the menu, "Download the area on the screen" | On the phone. One download has at most 3000 squares and 50 MB, the limit of [OpenFreeMap](https://openfreemap.org/tos/) | From the internet |
| Files that you make on a computer | On the phone | On the phone |

To make the files, you need Python 3 and Java 21. The script downloads OpenStreetMap data from
[Geofabrik](https://download.geofabrik.de) and converts them with [Planetiler](https://github.com/onthegomap/planetiler)
and [Valhalla](https://github.com/valhalla/valhalla). It adds places to the search from
[Overture Maps](https://overturemaps.org), which knows many shops, restaurants and addresses that OpenStreetMap does not have. Then open the app once, and copy the files over USB:

```sh
tools/make_map.sh ~/maps us/california/norcal europe/monaco
tools/install_maps.sh ~/maps
```

`tools/install_maps.sh ~/maps name` adds a second set and keeps the first. "Add map files" in the app does the same
without a cable. Without the internet, a route stays inside one set of files. The gauge can use the same `.pmtiles`
files on its SD card.

## With the gauge

The app finds the gauge over Bluetooth. The menu shows the connection. The gauge takes the roads from its SD card. Where the
card has no map, the app sends them. During navigation the gauge also shows the route and the next turn. The messages are described in
[`main/map.h`](https://github.com/zhengnanli/round-gauge/blob/main/main/map.h) of the gauge.

Some phones stop an app soon after they are locked. The app asks once for permission to go on; without it the map on
the gauge may stop.

## Privacy

Search, its history and offline routes stay on the phone. The app has no account and no statistics. It uses the internet for these things:

| What | Who sees it |
|---|---|
| Squares of the map that are missing on the phone | [OpenFreeMap](https://openfreemap.org) |
| Start and goal of a route that leaves the roads on the phone | The route server of [FOSSGIS](https://www.fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen/) |
| A link of Google Maps that you open | Google |

To stop the first two for the screen of the phone, turn off "Missing maps and routes from the internet" on the page
"Offline maps". Squares for the gauge are still loaded when they are missing.

The route server is free, and allows 10 questions a minute for all users of an app together.

## Development

| Path | Content |
|---|---|
| `app/src/main/java/dev/roundgauge/map/MainActivity.java`, `MapStyle.java`, `Theme.java` | The screen, the map and its colors |
| `GaugeService.java`, `GaugeLink.java`, `Tiles.java`, `TileEncoder.java` | Position, navigation, and the connection to the gauge |
| `Router.java`, `Route.java`, `Voice.java` | Routes and announcements |
| `Places.java`, `Area.java`, `PmTiles.java`, `MapFiles.java` | Search, downloads and map files |
| `test/` | Tests that need no phone: `tools/test.sh` |

```sh
tools/test.sh             # the tests
tools/make_blips.py       # the signs of the places
tools/make_world.py       # the world map in the app
tools/make_demo_route.py  # the demo drive
```

## License

[MIT](LICENSE). Other parts have their own licenses: [THIRD_PARTY.md](THIRD_PARTY.md).
Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright). Something is wrong on the map?
[Report it](https://www.openstreetmap.org/fixthemap).

The project has no connection with Google or Tesla. Do not operate it while you drive.
