package com.example.linetracker

import android.media.Image
import kotlin.math.abs

class BattingScreenDetector {
    data class Scene(val batting: Boolean, val cut: Boolean, val green: Int, val changed: Int)
    private val prior = IntArray(96)
    private var initialized = false
    private var votes = 0

    fun observe(image: Image): Scene {
        val p = image.planes[0]
        val b = p.buffer
        val w = image.width
        val h = image.height
        val rowStride = p.rowStride
        val pixelStride = p.pixelStride
        val limit = b.limit()

        fun rgb(xf: Float, yf: Float): Int {
            val px = (xf * w).toInt().coerceIn(0, w - 1)
            val py = (yf * h).toInt().coerceIn(0, h - 1)
            val i = py * rowStride + px * pixelStride
            if (i + 2 >= limit) return 0
            return ((b.get(i).toInt() and 255) shl 16) or ((b.get(i + 1).toInt() and 255) shl 8) or (b.get(i + 2).toInt() and 255)
        }

        var green = 0
        for (y in 0 until 6) {
            val yf = 0.46f + y * 0.16f / 6f
            for (x in 0 until 12) {
                val cL = rgb(0.16f + x * 0.16f / 12f, yf)
                val rL = cL shr 16; val gL = (cL shr 8) and 255; val bL = cL and 255
                if (gL > rL + 10 && gL > bL + 14 && gL in 65..195) green++

                val cR = rgb(0.68f + x * 0.16f / 12f, yf)
                val rR = cR shr 16; val gR = (cR shr 8) and 255; val bR = cR and 255
                if (gR > rR + 10 && gR > bR + 14 && gR in 65..195) green++
            }
        }

        var dirt = 0
        for (y in 0 until 4) {
            val yf = 0.68f + y * 0.12f / 4f
            for (x in 0 until 8) {
                val c = rgb(0.40f + x * 0.20f / 8f, yf)
                val r = c shr 16; val g = (c shr 8) and 255; val bl = c and 255
                if (r > bl + 18 && g > bl + 8 && r in 85..200) dirt++
            }
        }

        var changed = 0
        for (y in 0 until 8) for (x in 0 until 12) {
            val c = rgb(0.08f + x * 0.84f / 12f, 0.18f + y * 0.70f / 8f)
            val v = ((c shr 16) + ((c shr 8) and 255) + (c and 255)) / 3
            val j = y * 12 + x
            if (initialized && abs(v - prior[j]) > 45) changed++
            prior[j] = v
        }

        val cut = initialized && changed >= 42
        initialized = true
        val isBattingCamera = green >= 45 && dirt >= 10
        votes = if (cut) 0 else if (isBattingCamera) (votes + 1).coerceAtMost(3) else (votes - 2).coerceAtLeast(0)
        return Scene(votes >= 2, cut, green, changed)
    }
}
