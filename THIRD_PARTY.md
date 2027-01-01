# Third-party parts

In this repository:

| Part | License |
|---|---|
| Demo route (`shared/src/commonMain/composeResources/files/san_francisco.txt`) | Data © OpenStreetMap contributors, ODbL 1.0 |
| World map (`shared/src/commonMain/composeResources/files/world.json`) | [Natural Earth](https://www.naturalearthdata.com), public domain |
| Signs of the places (`tools/blips`, converted in `shared/src/commonMain/composeResources/files/blips`) | [Maki](https://github.com/mapbox/maki), CC0 1.0; the dollar and the T are from Lilita One |
| Lilita One (`tools/fonts`) | [SIL Open Font License 1.1](tools/fonts/lilitaone-OFL.txt) |
| Noto Sans (`shared/src/commonMain/composeResources/files/fonts`) | [SIL Open Font License 1.1](shared/src/commonMain/composeResources/files/fonts/OFL.txt), converted by [Protomaps](https://github.com/protomaps/basemaps-assets) |
| Test map (`shared/src/jvmTest/resources/san-francisco.pmtiles`) | Data © OpenStreetMap contributors, [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Layers © OpenMapTiles, [CC BY 4.0](https://github.com/openmaptiles/openmaptiles/blob/master/LICENSE.md) |
| Test places (`shared/src/jvmTest/resources/san-francisco.db`) | Data © OpenStreetMap contributors, ODbL 1.0, and © [Overture Maps Foundation](https://docs.overturemaps.org/attribution/), CDLA Permissive 2.0, Apache License 2.0 (Foursquare) and CC0 1.0 |
| Test tiles (`shared/src/jvmTest/resources/washington.mbtiles`, `shared/src/jvmTest/resources/washington.mvt`) | Data © OpenStreetMap contributors, ODbL 1.0, made by [Geofabrik](https://download.geofabrik.de) |
| Gradle wrapper (`gradlew`, `gradle/wrapper`) | Apache License 2.0 |
| Maps in the pictures in `docs` | Data © OpenStreetMap contributors, [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Layers © OpenMapTiles, [CC BY 4.0](https://github.com/openmaptiles/openmaptiles/blob/master/LICENSE.md) |

The build downloads these, with the versions in `gradle/libs.versions.toml` and `iosApp/project.yml`:

| Part | License |
|---|---|
| MapLibre Native for Android and iOS | BSD 2-Clause |
| Valhalla and valhalla-mobile | MIT |
| Kotlin, kotlinx.coroutines and kotlinx.serialization, Compose Multiplatform, AndroidX, Ktor, Okio, OkHttp | Apache License 2.0 |
| SQLite | Public domain |

`tools/make_map.sh` downloads Planetiler (Apache License 2.0), pyvalhalla (MIT) and pyosmium (BSD 2-Clause). The map files that it makes contain
OpenStreetMap data: if you pass them on, name the OpenStreetMap contributors and the ODbL.
The places and addresses of Overture Maps in `places.db`: © [Overture Maps Foundation](https://docs.overturemaps.org/attribution/), CDLA Permissive 2.0, Apache License 2.0 (Foursquare) and CC0 1.0. The addresses come from the National Address Database of the USA (public domain) and from [other sources](https://docs.overturemaps.org/attribution/#addresses).
