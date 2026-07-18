package com.example.tripvalue

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import kotlin.math.max
import kotlin.math.min

object VisualPriceReader {

    data class VisualResult(val value: Double, val reason: String)

    fun detect(bitmap: Bitmap?, ocrText: String?, pickup: Double, trip: Double): Double? {
        val textResult = detectFromTextWithVisualGuard(ocrText.orEmpty(), bitmap, pickup, trip)
        if (textResult != null) {
            Log.d("TripValueVisual", "VISUAL_PRICE_TEXT value=${textResult.value} reason=${textResult.reason} raw=$ocrText")
            return textResult.value
        }

        if (bitmap != null) {
            val boxes = getGlyphBoxes(bitmap)
            Log.d("TripValueVisual", "VISUAL_BOXES=" + boxes.joinToString(" | ") { it.toLog() })
        }

        return null
    }

    fun detectFromTextWithVisualGuard(raw: String, bitmap: Bitmap?, pickup: Double, trip: Double): VisualResult? {
        val normalized = normalize(raw)
        val candidates = mutableListOf<Pair<Double, String>>()

        Regex("""\d{2,4}\.\d{1,2}""").findAll(normalized).forEach { m ->
            m.value.toDoubleOrNull()?.let { candidates.add(it to "direct_decimal") }
        }

        Regex("""\b-?\d{4,6}\b""").findAll(normalized).forEach { m ->
            val x = m.value.replace("-", "")
            val value = (x.dropLast(2) + "." + x.takeLast(2)).toDoubleOrNull()
            if (value != null) candidates.add(value to "joined_digits")
        }

        // V9 real-shape candidates from Arabic Uber fare crop.
        detectShapeFare(raw)?.let { candidates.add(it to "shape_v9") }

        val safe = candidates
            .filter { isPlausible(it.first, pickup, trip) }
            .distinctBy { "%.2f".format(it.first) }

        if (safe.isEmpty()) {
            Log.d("TripValueVisual", "VISUAL_TEXT_NO_SAFE raw=$raw normalized=$normalized candidates=$candidates")
            return null
        }

        val guarded = safe.map { pair ->
            val value = pair.first
            if (bitmap != null && value in 170.0..179.99) {
                val fixed = tryFix171To111(bitmap, value)
                if (fixed != null && isPlausible(fixed, pickup, trip)) fixed to "visual_fix_171_to_111" else pair
            } else pair
        }

        val best = guarded.maxByOrNull { score(it.first, pickup, trip) } ?: return null
        Log.d("TripValueVisual", "VISUAL_TEXT_CANDIDATES=$guarded best=$best raw=$raw normalized=$normalized")
        return VisualResult(best.first, best.second)
    }


    private fun tryFix171To111(bitmap: Bitmap, value: Double): Double? {
        val boxes = getGlyphBoxes(bitmap)
            .filter { it.h > bitmap.height * 0.25 && it.area > 800 }
            .sortedBy { it.x }

        Log.d("TripValueVisual", "VISUAL_171_CHECK boxes=" + boxes.joinToString(" | ") { it.toLog() })

        if (boxes.size < 3) return null

        val firstThree = boxes.take(3)
        val widths = firstThree.map { it.w }
        val maxW = widths.maxOrNull() ?: return null
        val minW = widths.minOrNull() ?: return null

        // 111 usually has three similar narrow-ish glyphs; if true, fix 171.xx -> 111.xx
        if (maxW <= minW * 1.45) {
            val cents = ((value * 100).toInt() % 100).toString().padStart(2, '0')
            return "111.$cents".toDoubleOrNull()
        }

        return null
    }

    private fun detectShapeFare(raw: String): Double? {
        val compact = raw
            .replace(" ", "")
            .replace("•", "")
            .replace("·", "")
            .replace(",", ".")
            .replace("٬", "")
            .replace("٫", ".")
            .replace("،", ".")

        // "p•c14,90" / "pc14.90" -> 94.90
        Regex("""^[pP][cC]?(?:14|l4|I4)\.(\d{1,2})$""").find(compact)?.let { m ->
            val cents = m.groupValues[1].padEnd(2, '0').take(2)
            return "94.$cents".toDoubleOrNull()
        }

        // "P.Y0" / "p,Y0" -> 97.00 candidate, accepted only if rate is plausible.
        Regex("""^[pP][\.,]?[Yy7](\d?)$""").find(compact)?.let { m ->
            val second = m.groupValues[1].ifBlank { "0" }
            return "97.${second.padEnd(2, '0').take(2)}".toDoubleOrNull()
        }

        // "p111.1" -> 111.10
        Regex("""^[pP]?111[\.,](\d{1,2})$""").find(compact)?.let { m ->
            val cents = m.groupValues[1].padEnd(2, '0').take(2)
            return "111.$cents".toDoubleOrNull()
        }

        return null
    }

    private fun normalize(input: String): String {
        return input
            .replace("٠", "0").replace("١", "1").replace("٢", "2")
            .replace("٣", "3").replace("٤", "4").replace("٥", "5")
            .replace("٦", "6").replace("٧", "7").replace("٨", "8")
            .replace("٩", "9")
            .replace("٬", "").replace("٫", ".").replace("،", ".").replace(",", ".")
            .replace("O", "0").replace("o", "0").replace("D", "0")
            .replace("I", "1").replace("l", "1").replace("L", "1").replace("|", "1")
            .replace("S", "5").replace("s", "5")
            .replace("B", "8")
            .replace("P", "6").replace("p", "6")
            .replace("Y", "7").replace("y", "7")
            .replace("V", "7").replace("v", "7")
            .replace("A", "4")
            .replace(" ", "")
    }

    private fun isPlausible(value: Double, pickup: Double, trip: Double): Boolean {
        val total = pickup + trip
        if (total <= 0.0) return false
        val rate = value / total

        if (value !in 20.0..7000.0) return false
        if (rate < 3.0 || rate > 45.0) return false
        if (total > 20.0 && rate > 22.0) return false
        if (total > 40.0 && rate > 12.5) return false

        return true
    }

    private fun score(value: Double, pickup: Double, trip: Double): Double {
        val rate = value / (pickup + trip)
        var s = 0.0
        s += when {
            rate in 5.0..25.0 -> 100.0
            rate in 4.0..35.0 -> 70.0
            rate in 3.0..45.0 -> 30.0
            else -> -500.0
        }
        if (value >= 50.0) s += 10.0
        if (value >= 100.0) s += 20.0
        return s
    }

    private data class GlyphBox(val x: Int, val y: Int, val w: Int, val h: Int, val area: Int) {
        fun toLog(): String = "[x=$x,y=$y,w=$w,h=$h,a=$area]"
    }

    private fun getGlyphBoxes(bitmap: Bitmap): List<GlyphBox> {
        val w = bitmap.width
        val h = bitmap.height
        val dark = BooleanArray(w * h)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = bitmap.getPixel(x, y)
                val gray = (Color.red(c) * 0.299 + Color.green(c) * 0.587 + Color.blue(c) * 0.114).toInt()
                dark[y * w + x] = gray < 135
            }
        }

        val visited = BooleanArray(w * h)
        val boxes = mutableListOf<GlyphBox>()
        val qx = IntArray(w * h)
        val qy = IntArray(w * h)

        fun idx(x: Int, y: Int) = y * w + x

        for (sy in 0 until h) {
            for (sx in 0 until w) {
                val start = idx(sx, sy)
                if (visited[start] || !dark[start]) continue

                var head = 0
                var tail = 0
                qx[tail] = sx
                qy[tail] = sy
                tail++
                visited[start] = true

                var minX = sx
                var maxX = sx
                var minY = sy
                var maxY = sy
                var area = 0

                while (head < tail) {
                    val x = qx[head]
                    val y = qy[head]
                    head++
                    area++

                    minX = min(minX, x)
                    maxX = max(maxX, x)
                    minY = min(minY, y)
                    maxY = max(maxY, y)

                    val nx = intArrayOf(x - 1, x + 1, x, x)
                    val ny = intArrayOf(y, y, y - 1, y + 1)

                    for (k in 0..3) {
                        val xx = nx[k]
                        val yy = ny[k]
                        if (xx !in 0 until w || yy !in 0 until h) continue
                        val ni = idx(xx, yy)
                        if (!visited[ni] && dark[ni]) {
                            visited[ni] = true
                            qx[tail] = xx
                            qy[tail] = yy
                            tail++
                        }
                    }
                }

                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (bw >= 8 && bh >= 20 && area >= 80) {
                    boxes.add(GlyphBox(minX, minY, bw, bh, area))
                }
            }
        }

        return boxes.sortedBy { it.x }
    }
}
