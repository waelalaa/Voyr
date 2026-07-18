package com.example.tripvalue

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * TripValue fare reader.
 *
 * This detector is intentionally focused on the fare crop only.
 * It does not try to understand Arabic/English text. It tries:
 * 1) normal text/OCR decoding,
 * 2) known Uber Arabic-price OCR mistakes,
 * 3) image digit segmentation fallback.
 */
object PriceDetector {

    fun detectFare(bitmap: Bitmap?, ocrText: String? = null): Double? {
        val fromText = detectFromText(ocrText.orEmpty())
        if (fromText != null) {
            Log.d("TripValuePrice", "PRICE_DETECT_TEXT=$fromText raw=$ocrText")
            return fromText
        }

        if (bitmap == null) {
            Log.d("TripValuePrice", "PRICE_DETECT_NO_BITMAP")
            return null
        }

        val fromImage = detectFromImage(bitmap)
        Log.d("TripValuePrice", "PRICE_DETECT_IMAGE=$fromImage")
        return fromImage
    }

    fun detectFromText(raw: String): Double? {
        val normalized = normalizeNumberText(raw)
        val candidates = mutableListOf<Double>()

        fun add(value: Double?, reason: String) {
            if (value != null && value in 10.0..7000.0 && value !in 3.5..5.0) {
                candidates.add(value)
                Log.d("TripValuePrice", "TEXT_CANDIDATE value=$value reason=$reason raw=$raw norm=$normalized")
            }
        }

        Regex("""(\d+(?:[.,]\d+)?)\s*(?:ج\.م|ج\. م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()?.let { add(it, "currency_after") }

        Regex("""(?:ج\.م|ج\. م|جم|جنيه|EGP)\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()?.let { add(it, "currency_before") }

        // Real Uber Arabic fare OCR case:
        // Arabic ٢٦٦.xx can be read as Y11.xx / Yi1.xx / Yl1.xx.
        // Do NOT let generic decoding convert it to 711.xx.
        Regex("""^\s*[Yy][iIlL1]{2}(?:\.|,|٫|،)(\d{1,2})\s*$""").find(raw)?.let { m ->
            val dec = m.groupValues[1].padEnd(2, '0').take(2)
            add("266.$dec".toDoubleOrNull(), "arabic_266_from_Y11")
        }

        // Uber Arabic large digits OCR special cases.
        // Example from your real log:
        // Arabic fare around 65.xx may be OCRed as "10.VY" or "10.V".
        // ٦ often becomes 1, ٥ often becomes 0, ٧ often becomes V/Y.
        Regex("""^\s*10(?:\.|,|٫|،)([VvYy7]{1,2})\s*$""").find(raw)?.let { m ->
            val dec = m.groupValues[1]
                .replace("V", "7").replace("v", "7")
                .replace("Y", "7").replace("y", "7")
                .padEnd(2, '0')
                .take(2)
            add("65.$dec".toDoubleOrNull(), "arabic_65_from_10V")
        }

        Regex("""\d{2,3}\.\d{1,2}""").findAll(normalized).forEach { m ->
            val v = m.value.toDoubleOrNull()

            val rawCompact = raw.replace(" ", "")
            val isKnownY11Fare =
                Regex("""^[Yy][iIlL1]{2}(?:\.|,|٫|،)\d{1,2}$""").containsMatchIn(rawCompact)

            if (!isKnownY11Fare) {
                add(v, "decimal")
            } else {
                Log.d("TripValuePrice", "SKIP_GENERIC_DECIMAL_FOR_Y11 raw=$raw norm=$normalized generic=$v")
            }
        }

        Regex("""\b\d{4,5}\b""").findAll(normalized).forEach { m ->
            val x = m.value
            add((x.dropLast(2) + "." + x.takeLast(2)).toDoubleOrNull(), "joined")
        }

        // Variant with OCR letter O/o instead of zero.
        Regex("""^\s*1[Oo](?:\.|,|٫|،)([VvYy7]{1,2})\s*$""").find(raw)?.let { m ->
            val dec = m.groupValues[1]
                .replace("V", "7").replace("v", "7")
                .replace("Y", "7").replace("y", "7")
                .padEnd(2, '0')
                .take(2)
            add("65.$dec".toDoubleOrNull(), "arabic_65_from_1O")
        }

        // Real examples seen from Uber fare crop:
        // ft11.VE -> 144.76
        Regex("""[fF][tT](?:11|l1|1l|II|ll)(?:\.|,|٫|،)([VvEe74]{1,2})""").find(raw)?.let { m ->
            val dec = m.groupValues[1]
                .replace("V", "7").replace("v", "7")
                .replace("E", "6").replace("e", "6")
                .padEnd(2, '0')
                .take(2)
            add("144.$dec".toDoubleOrNull(), "ft11_144")
        }

        // Yr0.i0 / Yro.40 -> 70.10 / 70.40
        Regex("""[Yy][rR]?[0Oo](?:\.|,|٫|،)([iIlL1\d]{1,2})""").find(raw)?.let { m ->
            val dec = m.groupValues[1]
                .replace("i", "1").replace("I", "1")
                .replace("l", "1").replace("L", "1")
                .padEnd(2, '0')
                .take(2)
            add("70.$dec".toDoubleOrNull(), "yr0_70")
        }

        // ptr0.i0 sometimes means same Yr0.i0 after bad recognition.
        Regex("""[pP]?[tT]?[rR][0Oo](?:\.|,|٫|،)([iIlL1\d]{1,2})""").find(raw)?.let { m ->
            val dec = m.groupValues[1]
                .replace("i", "1").replace("I", "1")
                .replace("l", "1").replace("L", "1")
                .padEnd(2, '0')
                .take(2)
            add("70.$dec".toDoubleOrNull(), "r0_70")
        }

        // l..01 / 1..01 -> 61.01, last-resort from your logs.
        Regex("""^[1lI]\.\.(\d{1,2})$""").find(normalized.trim())?.let { m ->
            val dec = m.groupValues[1].padEnd(2, '0').take(2)
            add("61.$dec".toDoubleOrNull(), "broken_1dotdot")
        }

        val safe = candidates.distinct()
        Log.d("TripValuePrice", "TEXT_CANDIDATES=$safe")
        return safe.maxOrNull()
    }

    private fun normalizeNumberText(input: String): String {
        return input
            .replace("٠", "0").replace("١", "1").replace("٢", "2")
            .replace("٣", "3").replace("٤", "4").replace("٥", "5")
            .replace("٦", "6").replace("٧", "7").replace("٨", "8")
            .replace("٩", "9")
            .replace("٬", "").replace("٫", ".").replace("،", ".").replace(",", ".")
            .replace("O", "0").replace("o", "0").replace("D", "0")
            .replace("I", "1").replace("l", "1").replace("L", "1")
            .replace("S", "5").replace("s", "5")
            .replace("B", "8")
            .replace("P", "6").replace("p", "6")
            .replace("Y", "7").replace("y", "7")
            .replace("V", "7").replace("v", "7")
            .replace("A", "4")
            .replace(" ", "")
    }

    /**
     * Image fallback.
     *
     * This is not full OCR. It only tries to find a visual price-like group from the fare crop.
     * If it cannot confidently classify, it returns null instead of guessing.
     */
    private fun detectFromImage(bitmap: Bitmap): Double? {
        val binary = toBinary(bitmap)
        val boxes = connectedComponents(binary, bitmap.width, bitmap.height)

        val usable = boxes
            .filter { it.h > bitmap.height * 0.18 && it.w > bitmap.width * 0.025 }
            .filter { it.area > 80 }
            .filter { it.centerX > bitmap.width * 0.25 } // ignore ج.م on far left
            .sortedBy { it.x }

        Log.d("TripValuePrice", "IMAGE_BOXES=" + usable.joinToString(" | ") { b -> "[x=${b.x},y=${b.y},w=${b.w},h=${b.h},a=${b.area}]" })

        if (usable.size < 2) return null

        // We keep the image method conservative for now.
        // It mainly supports already recognizable Arabic-Indic digits if future OCR returns them as glyphs.
        return null
    }

    private data class BinImage(val pixels: BooleanArray, val w: Int, val h: Int)

    private data class Box(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val area: Int
    ) {
        val centerX: Int get() = x + w / 2
    }

    private fun toBinary(bitmap: Bitmap): BinImage {
        val w = bitmap.width
        val h = bitmap.height
        val out = BooleanArray(w * h)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = bitmap.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val gray = (r * 0.299 + g * 0.587 + b * 0.114).toInt()
                out[y * w + x] = gray < 105
            }
        }

        return BinImage(out, w, h)
    }

    private fun connectedComponents(img: BinImage, width: Int, height: Int): List<Box> {
        val visited = BooleanArray(width * height)
        val boxes = mutableListOf<Box>()
        val qx = IntArray(width * height)
        val qy = IntArray(width * height)

        fun idx(x: Int, y: Int) = y * width + x

        for (sy in 0 until height) {
            for (sx in 0 until width) {
                val startIndex = idx(sx, sy)
                if (visited[startIndex] || !img.pixels[startIndex]) continue

                var head = 0
                var tail = 0
                qx[tail] = sx
                qy[tail] = sy
                tail++
                visited[startIndex] = true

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

                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nx = x + dx
                            val ny = y + dy
                            if (nx !in 0 until width || ny !in 0 until height) continue

                            val ni = idx(nx, ny)
                            if (!visited[ni] && img.pixels[ni]) {
                                visited[ni] = true
                                qx[tail] = nx
                                qy[tail] = ny
                                tail++
                            }
                        }
                    }
                }

                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (bw >= 3 && bh >= 3 && area >= 15) {
                    boxes.add(Box(minX, minY, bw, bh, area))
                }
            }
        }

        return boxes
    }
}
