package dev.roundgauge.map

import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import okio.Path.Companion.toPath

/** All colors of a theme are there, and its texts can be read. */
class ThemeTest {
    private fun contrast(a: Int, b: Int): Double {
        val x = Theme.bright(a)
        val y = Theme.bright(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    /** How different two colors look: 100 times the distance in OKLab (https://bottosson.github.io/posts/oklab) */
    private fun unlike(a: Int, b: Int) = 100 * sqrt(lab(a).zip(lab(b)) { x, y -> (x - y).pow(2) }.sum())

    private fun lab(color: Int): List<Double> {
        val (r, g, b) = listOf(16, 8, 0).map { val v = (color shr it and 255) / 255.0; if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return listOf(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s, 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s, 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)
    }

    @Test fun colorsCanBeRead() {
        val white = Theme.color("#ffffff")
        for (t in Theme.ALL) {
            val route = Theme.color(t.route)
            val ground = Theme.color(t.ground)
            assertTrue(t.roads.size == 7 && t.houses.size == 3 && t.others.size == 2 && t.forGauge().size == 61, "${t.name}: number of colors")
            assertTrue(contrast(t.ink, t.panel) > 6 && contrast(t.soft, t.panel) > 4, "${t.name}: text ${contrast(t.ink, t.panel)}, ${contrast(t.soft, t.panel)}")
            assertTrue(contrast(t.onAccent, t.accent) > 2.8, "${t.name}: text on the accent ${contrast(t.onAccent, t.accent)}")
            assertTrue(contrast(route, ground) > 8, "${t.name}: route ${contrast(route, ground)}")
            for (road in t.roads) assertTrue(unlike(route, Theme.color(road)) > 15, "${t.name}: route beside a road $road ${unlike(route, Theme.color(road))}")
            for (other in t.others.map { Theme.color(it) }) assertTrue(unlike(route, other) > 15 && contrast(route, ground) > contrast(other, ground), "${t.name}: route beside another one $other")
            assertTrue(contrast(white, t.from) > 3 && contrast(white, t.to) > 2.1, "${t.name}: white on the buttons ${contrast(white, t.from)}, ${contrast(white, t.to)}")
            assertTrue(Theme.named(t.name) === t && t.at(t.light) === t && t.at(!t.light).light != t.light, "${t.name}: twin")
        }
    }

    @Test fun names() {
        assertEquals(19, Theme.ALL.size)
        assertEquals("Catppuccin Latte", Theme.named("Catppuccin Mocha").at(true).name)
        assertEquals("Day", Theme.named("Dracula").at(true).name)
        assertEquals("Vice", Theme.named("a theme that is gone").name)
        assertEquals(0xF21A0B36.toInt(), Theme.named("Vice").panel)
    }

    @Test fun colorsForGauge() {
        assertEquals(listOf<Byte>(0x1d, 0x0b, 0x3a), Theme.named("Vice").forGauge().take(3))
        assertEquals(1, Theme.named("Day").forGauge().last())
        // The checksum of what the app in Java sent
        val all = Buffer().apply { Theme.ALL.forEach { write(it.forGauge()) } }
        assertEquals("464e86430e4c47363c253646fa1e7c8e2cba78b7cdba49ce3e5e5b9d3f01827b", all.sha256().hex())
    }

    private val two = listOf("/a.pmtiles".toPath(), "/b.pmtiles".toPath())

    @Test fun style() {
        for (t in Theme.ALL) {
            val style = Json.parseToJsonElement(MapStyle.json(two, t, online = true)).jsonObject
            val sources = style.getValue("sources").jsonObject
            val layers = style.getValue("layers").jsonArray.map { it.jsonObject }
            assertEquals(setOf("world", "m0", "m1", "mnet", "home", "route", "route-after", "route-driven", "others", "times", "track", "goal", "car", "marks"), sources.keys)
            assertEquals(layers.size, layers.map { it["id"] }.toSet().size)
            for (l in layers) l["source"]?.let { assertTrue(it.jsonPrimitive.content in sources) }
        }
        // The checksum of the styles from the app in Java, without and with the internet
        val all = Buffer().apply { for (t in Theme.ALL) for (online in listOf(false, true)) writeUtf8(MapStyle.json(two, t, online)) }
        assertEquals("206bc03d129e4df61738bb336c283418bb548471fb33560fb2bd222573c00189", all.sha256().hex())
    }

    /** The style names no address without permission */
    @Test fun styleStaysOnThePhone() {
        for (t in Theme.ALL) {
            assertFalse("http" in MapStyle.json(two.take(1), t, online = false))
            assertTrue("https://tiles.openfreemap.org" in MapStyle.json(two.take(1), t, online = true))
        }
    }

    @Test fun anyNameOfFile() {
        for (path in listOf("/maps/Coeur d'Alene.pmtiles", "/maps/a \"b\".pmtiles", "/maps/São Paulo {1} $1.pmtiles")) {
            val style = Json.parseToJsonElement(MapStyle.json(listOf(path.toPath()), Theme.ALL[0], online = false)).jsonObject
            assertEquals("pmtiles://file://$path", style.getValue("sources").jsonObject.getValue("m0").jsonObject.getValue("url").jsonPrimitive.content)
        }
    }
}
