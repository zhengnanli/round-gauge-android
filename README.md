<div align="center">

# Round Gauge for Android

**An offline map with turn-by-turn navigation, and the companion of the [Round Gauge](https://github.com/zhengnanli/round-gauge).**

![License: MIT](https://img.shields.io/badge/license-MIT-ff4fa3)
![Android 13+](https://img.shields.io/badge/Android-13%2B-12a5b8)
![Map: OpenStreetMap](https://img.shields.io/badge/map-OpenStreetMap-1b6fa8)

| Map | Routes | Navigation |
|:---:|:---:|:---:|
| <img src="docs/map.webp" alt="Map of San Francisco in the theme Day, with a Mustang as the car" width="260"> | <img src="docs/routes.webp" alt="Three routes to the Ferry Building, each in its own color, in the theme Vice" width="260"> | <img src="docs/navigation.webp" alt="The next turn during the navigation, in the theme Vice" width="260"> |

<img src="docs/landscape.webp" alt="Navigation on a phone on its side: the next turn with its lanes, the speed and the speed limit" width="800">

</div>

The app works alone as a navigator. With a [Round Gauge](https://github.com/zhengnanli/round-gauge), a round screen beside the air vent, it also
sends the position over Bluetooth, so that the gauge can draw its own map.

## What it does

- **Search** for places, streets and addresses, or tap a sign or hold a point on the map. Links to places from other apps open here too, and so do routes as GPX files.
- **Quick search:** Home, my car, banks, gas, food and more, below the search. An empty search shows the saved and the last places; hold one to remove it.
- **Saved places:** the star on the card of a place, with a name of your choice.
- **Search on the internet:** a button below the results, for places that are not on the phone. Nothing is sent before you tap it.
- **Stops:** "Add a stop" before the start or behind the three dots. The app puts a new stop where the way is shortest, and the arrow moves it one place forward. The voice and the gauge announce it.
- **Turn by turn:** the next two turns, the arrival time, and a voice. It finds a new route when you leave the old one.
- **Choice of routes:** up to three at the start, with the time on the map, the distance and the main road. Each has its own color, on the map and on its button. A tap on the map or on a button takes another one. "Start" begins the guidance, here and on the gauge, and "End" stops it.
- **New route:** in about 3 seconds after a wrong turn, and in about 6 after a missed exit of a highway, also without the internet. In a simulation with recorded drives, 9 of 10 missed exits had their new route within 11 seconds. At first the two roads are too close together to tell them apart.
- **No highways:** a switch beside the one for tolls. When it is off, the fastest way is first.
- **No tolls:** before the start and during the drive. Where no way is free of tolls, it takes one with few.
- **While you drive** the driven part of the route turns gray. More than 3 km before a turn it only says which road to stay on. The button with three dots shows the other routes and the switches.
- **Zoom:** with two fingers, or with + and -, also during the navigation. The gauge shows the same width of ground as the phone.
- **N** keeps north up. It only turns the map: the car stays where it is on the screen. "Center" and the round button return to your position.
- **Arrival time:** from the speed limits and the usual speeds of the roads, corrected by your own pace in the last minutes. It does not know the traffic.
- **On its side** the phone has all panels in a column on the left, the speed and the limit at the top right, and the map has the rest. Only a panel beside the camera makes room for it. The bars of the system are hidden: swipe from the edge to see them.
- **Links of Google Maps:** in Google Maps, tap Share and choose Round Gauge, or paste the link, an address or
  coordinates into the search. To open such links with one tap, use "Open Google Maps links here" in the menu.
- **Themes:** Vice, Night, Day, Sunset, Forest, Ocean, Paper and Mono, and some after code editors: Catppuccin, Dracula, Nord, Gruvbox, Tokyo Night, Solarized, One Dark and Monokai. The gauge has the same themes: a change here or a tap on its map changes both. They can change by themselves: light by day, dark by night.
- **Your car:** an arrow or a Mustang, "Your car" in the menu. A gauge from version 1.2.0 shows it too.
- **Speed limit and lanes:** on the phone and on the gauge, from the offline roads. OpenStreetMap has the limit of most highways, but of few small streets, and the lanes of fewer roads.
- **Battery:** the map draws only when the picture changes. When parked with the gauge off and the app out of sight, the app stops asking for the position after 5.5 minutes, and starts again when the phone moves. The screen stays on during a drive, a route or a connection to the gauge, and for 3 minutes after them. The map draws up to 60 pictures a second, up to 120 while a finger moves it, and 30 in the battery saver of the phone.
- **Drives:** the app records each drive on the phone, with the engine data when the gauge is connected, and can replay it on the map, with a bar to move in it, a pause, and up to 8 times the speed. It keeps the newest 200. The page "Drives" saves one as GPX, deletes one or all, and turns the recording off.
- **GPS:** a page with the satellites and their places in the sky, the strength of each signal, its band, and which ones the receiver uses. It also shows the position with its accuracy, the height, the speed, the direction, the time, and PDOP, HDOP and VDOP. The page listens only while it is open. The map shows the accuracy too.
- **My car:** the place where the gauge lost its power.
- **Music and calls:** the song and a ringing call on the gauge. Off until you allow the app to read notifications; it uses calls only and keeps nothing.
- **CMF watch:** the next turn, the route, the speed limit, the arrival time and the streets around the route on a CMF Watch Pro 2 or 3 Pro, in the watch app [Vela Nav](https://github.com/fmctools/apps/tree/main/apps/vela-nav). The watch needs the patched firmware and the App Loader from [FMC](https://fmc.tools/firmware), and must be paired with this phone. Turn on "Vela Nav on a CMF watch" in the menu, start a route, and open Vela Nav on the watch. The app connects to the watch only during a route. Everybody in Bluetooth range can read the street names, the route and the streets around it, in meters from the start, that the app sends. It does not send latitudes and longitudes, or the names of the goal and the stops. The streets need a map on the phone. The buttons "Home" and "Work" of Vela Nav stay empty.
- **Home:** "My home" in the menu. The phone and the gauge show it, and "Home" below the search leads there.

## Install

You need a 64-bit ARM phone with Android 13 or newer. To build the app, you also need Java 21 and the Android SDK.

Take the `.apk` of the [latest release](https://github.com/zhengnanli/round-gauge-android/releases/latest), or build it:

```sh
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

What changed: [CHANGELOG.md](CHANGELOG.md).

## Maps

| Way | Map and search | Routes |
|---|---|---|
| Look at a place while online | The map loads, and up to 500 MB of what you saw are kept. Search only on the internet | From the internet |
| "Offline maps" in the menu, "Download the area on the screen" | On the phone. One download has at most 3000 squares and 50 MB, the limit of [OpenFreeMap](https://openfreemap.org/tos/) | From the internet |
| "Offline maps", "Download a state" | On the phone, without house numbers and heights of buildings. The files come from [Geofabrik](https://download.geofabrik.de), 4 to 855 MB, and the phone converts them | From the internet |
| Files that you make on a computer | On the phone | On the phone |

The app reads open formats: `.mbtiles` and `.pmtiles` with vector tiles of the OpenMapTiles or Shortbread schema, `.db` (SQLite, the search) and
`.tar` (Valhalla, the routes). "Download from an address" takes such a file from any https address, and "Add map files" takes it from the phone.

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

Pair the gauge once: tap "Pair a gauge" in the menu, tap the gauge, and then tap "Pair" on the gauge. A new app looks for its first gauge by itself.
After that the app connects only to this gauge, and the gauge only to paired phones. "Unpair the gauge" in the menu ends it on both sides. The gauge can unpair the phone too: Settings, Phone.
A gauge with version 1.1.0 or older has no pairing: the app remembers it and connects to it as before.

The menu shows the connection. The gauge takes the roads from its SD card. Where the
card has no map, the app sends them. During navigation the gauge also shows the route, the next turn, its lanes and its exit. It takes the units, the theme, the scale, the clock and your home from the phone. When the fuel is low, a tap on the gauge starts the way to a gas station. "Demo on the gauge" in the menu starts and stops its demo, a simulated drive in San Francisco. The phone counts down with the gauge and shows the same drive at the same time. The messages are described in
[`main/map.h`](https://github.com/zhengnanli/round-gauge/blob/main/main/map.h) of the gauge.

Some phones stop an app soon after they are locked. The app asks once for permission to go on; without it the map on
the gauge may stop.

## Privacy

The app has no account and no statistics. The page "Internet and privacy" in the menu has three settings:

- **Never:** the app sends nothing to the internet.
- **Ask me** (from the start): the app sends something only after a tap on a button that says so.
- **Allowed:** missing maps and routes come without a question. A search goes to the internet only after a tap.

The same page lists what was sent, when, and to which server. The list stays on the phone, and you can delete it.

| What | Who sees it |
|---|---|
| Squares of the map that are missing on the phone, and "Download the area on the screen" | [OpenFreeMap](https://openfreemap.org) |
| Start, stops and goal of a route that leaves the roads on the phone | The route server of [FOSSGIS](https://www.fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen/). For more than 1400 km, also their second server, routing.openstreetmap.de |
| The words of a search on the internet, and the area of the map | [Photon](https://photon.komoot.io) of Komoot. For an address in the USA, also the [US Census Bureau](https://geocoding.geo.census.gov) |
| A short link of Google Maps that you open | Google |
| The state that you download | [Geofabrik](https://download.geofabrik.de) |

Each of these servers also sees the address of your internet connection. Links in the app open in the browser and are not in the list.

The route server is free, and allows 10 questions a minute for all users of an app together.

## Development

| Path | Content |
|---|---|
| `app/src/main/java/dev/roundgauge/map/MainActivity.java`, `MapStyle.java`, `Theme.java` | The screen, the map and its colors |
| `GaugeService.java`, `GaugeLink.java`, `Tiles.java`, `TileEncoder.java` | Position, navigation, and the connection to the gauge |
| `Internet.java`, `WebSearch.java` | The permission for the internet, the list of what was sent, and the search there |
| `Router.java`, `LongWay.java`, `Route.java`, `Voice.java` | Routes and announcements |
| `Track.java` | GPX files from other apps |
| `GpsPage.java`, `Gnss.java` | The page with the satellites |
| `WatchLink.java`, `VelaNav.java` | Bluetooth to a CMF watch, and the messages of its app Vela Nav |
| `Places.java`, `Area.java`, `PmTiles.java`, `MbTiles.java`, `Shortbread.java`, `MapFiles.java` | Search, downloads and map files |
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
