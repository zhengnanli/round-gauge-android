#!/bin/sh
# Run the tests that need no phone. Needs Java 21.
set -eu
cd "$(dirname "$0")/.."
java=app/src/main/java/dev/roundgauge/map
javac -nowarn -encoding UTF-8 -d build/test $java/Route.java $java/GoogleLink.java $java/Query.java $java/Sun.java $java/Theme.java $java/LongWay.java $java/Shortbread.java $java/Track.java $java/DemoDrive.java $java/Playback.java $java/Motion.java $java/Gnss.java $java/VelaNav.java $java/TileEncoder.java test/*.java
java -cp build/test RouteTest
java -cp build/test LinkTest
java -cp build/test QueryTest
java -cp build/test TrackTest
java -cp build/test SunTest
java -cp build/test dev.roundgauge.map.ThemeTest
java -cp build/test dev.roundgauge.map.PlaybackTest
java -cp build/test dev.roundgauge.map.GnssTest
java -cp build/test dev.roundgauge.map.VelaNavTest
