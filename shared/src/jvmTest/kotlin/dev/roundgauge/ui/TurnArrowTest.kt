package dev.roundgauge.ui

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TurnArrowTest {
    private val types = listOf(1, 4, 8, 9, 10, 11, 12, 13, 14, 15, 16, 18, 19, 20, 21, 26)

    private fun values(type: Int): List<Int> = arrowForGauge(type).flatMap { listOf(it.toInt() and 15, it.toInt() shr 4 and 15) }

    /** All of them side by side, to look at: build/screens/arrows.png */
    @Test fun arrowsForTheGauge() {
        val sheet = BufferedImage(64 * types.size, 64, BufferedImage.TYPE_BYTE_GRAY)
        types.forEachIndexed { k, type ->
            val v = values(type)
            assertEquals(64 * 64, v.size)
            assertEquals(15, v.max(), "arrow $type has no bright part")
            assertTrue(v.count { it > 0 } in 400..2500, "arrow $type")
            v.forEachIndexed { i, a -> sheet.raster.setSample(64 * k + i % 64, i / 64, 0, a * 17) }
        }
        val out = File(System.getProperty("root"), "shared/build/screens/arrows.png").apply { parentFile.mkdirs() }
        ImageIO.write(sheet, "png", out)
    }

    /** Left and right are mirrored, and the first value of a byte is the left one */
    @Test fun leftAndRight() {
        for ((right, left) in listOf(10 to 15, 9 to 16, 11 to 14, 13 to 12, 18 to 19, 20 to 21)) {
            val a = values(right)
            val b = values(left)
            assertTrue(a.indices.all { abs(a[it] - b[it / 64 * 64 + 63 - it % 64]) <= 1 }, "$right $left") // 1: a point on an edge
        }
        val turn = values(10) // to the right
        assertTrue(turn[32 * 64 + 55] > 0 && turn[32 * 64 + 8] == 0)
    }
}
