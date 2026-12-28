# Third-party parts

In this repository:

| Part | License |
|---|---|
| Demo route (`app/src/main/assets`) | Data © OpenStreetMap contributors, ODbL 1.0 |
| World map (`app/src/main/assets/world.json`) | [Natural Earth](https://www.naturalearthdata.com), public domain |
| Signs of the places (`tools/blips`, converted in `app/src/main/assets/blips`) | [Maki](https://github.com/mapbox/maki), CC0 1.0; the dollar and the T are from Lilita One |
| Lilita One (`tools/fonts`) | [SIL Open Font License 1.1](tools/fonts/lilitaone-OFL.txt) |
| Noto Sans (`app/src/main/assets/fonts`) | [SIL Open Font License 1.1](app/src/main/assets/fonts/OFL.txt), converted by [Protomaps](https://github.com/protomaps/basemaps-assets) |
| Gradle wrapper (`gradlew`, `gradle/wrapper`) | Apache License 2.0 |
| Maps in the pictures in `docs` | Data © OpenStreetMap contributors, [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Layers © OpenMapTiles, [CC BY 4.0](https://github.com/openmaptiles/openmaptiles/blob/master/LICENSE.md) |

The build downloads these, with the versions in `gradle/libs.versions.toml`:

| Part | License |
|---|---|
| MapLibre Native for Android | BSD 2-Clause |
| Valhalla and valhalla-mobile | MIT |

`tools/make_map.sh` downloads Planetiler (Apache License 2.0), pyvalhalla (MIT) and pyosmium (BSD 2-Clause). The map files that it makes contain
OpenStreetMap data: if you pass them on, name the OpenStreetMap contributors and the ODbL.
The places and addresses of Overture Maps in `places.db`: © [Overture Maps Foundation](https://docs.overturemaps.org/attribution/), CDLA Permissive 2.0, Apache License 2.0 (Foursquare) and CC0 1.0. The addresses come from the National Address Database of the USA (public domain) and from [other sources](https://docs.overturemaps.org/attribution/#addresses).
