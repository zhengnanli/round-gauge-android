package dev.roundgauge.map

import java.io.File

/**
 * Files for the gauge, beside this folder:
 *   ./gradlew -q :shared:tool --args=themes > ../round-gauge/main/themes.h     the themes
 *   ./gradlew -q :shared:tool --args="tile x y in.pbf out.tile"                what the phone sends for one square of zoom 14, for its simulator
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "tile") {
        val t = TileEncoder(args[1].toInt(), args[2].toInt(), File(args[3]).readBytes())
        File(args[4]).writeBytes(t.bytes)
        return println("${args[4]}: ${t.bytes.size} bytes")
    }
    println("// Made by the companion app (shared/src/jvmTest/kotlin/dev/roundgauge/map/Tools.kt) from its Theme.kt. The colors are in the order of map_colors_t.")
    val first = listOf("Night", "Vice", "Day").map { Theme.named(it)!! } // map_style_t of the gauge
    for (t in first + (Theme.ALL - first.toSet())) {
        println("{\"${t.name}\", {" + t.forGauge().toList().chunked(3).filter { it.size == 3 }.joinToString { c -> "RGB(0x" + c.joinToString("") { "%02x".format(it) } + ")" } + "}},")
    }
}
