#!/bin/sh
# Print the themes as main/themes.h of the gauge. Needs Java 21.
set -eu
cd "$(dirname "$0")/.."
javac -nowarn -encoding UTF-8 -d build/themes app/src/main/java/dev/roundgauge/map/Theme.java tools/GaugeThemes.java
java -cp build/themes dev.roundgauge.map.GaugeThemes
