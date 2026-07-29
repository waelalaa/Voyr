package com.example.tripvalue

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import java.io.DataInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reads the Arabic-Indic digits in Uber's large fare line from pixels only.
 *
 * The templates describe the ten individual digits, not known fare values.
 * Every glyph is scale-normalized before matching, so the same classifier can
 * read new prices while rejecting clock, battery and distance text elsewhere.
 */
object ArabicDigitImageReader {
    private const val TAG = "TripValueDigits"
    private const val TEMPLATE_ASSET = "digit_templates.bin"
    private const val TEMPLATE_WIDTH = 48
    private const val TEMPLATE_HEIGHT = 56
    private const val MIN_MATCH_SCORE = 0.72

    private data class Component(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val area: Int
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val aspect: Double get() = width.toDouble() / height.coerceAtLeast(1)
    }

    private data class DigitTemplate(
        val digit: Char,
        val pixels: BooleanArray,
        val darkPixelCount: Int
    )
    private data class Match(
        val digit: Char,
        val score: Double,
        val alternateDigit: Char,
        val alternateScore: Double
    )
    private data class FareCandidate(
        val value: Double,
        val digits: String,
        val matches: List<Match>,
        val quality: Double
    )

    @Volatile
    private var cachedTemplates: List<DigitTemplate>? = null

    fun preload(context: Context) {
        templates(context.applicationContext)
    }

    fun detect(
        context: Context,
        source: Bitmap,
        fareRect: Rect,
        pickup: Double,
        trip: Double,
        reservationMode: Boolean = false
    ): Double? {
        val startedAtMs = SystemClock.elapsedRealtime()
        val safeRect = Rect(
            fareRect.left.coerceIn(0, source.width - 1),
            fareRect.top.coerceIn(0, source.height - 1),
            fareRect.right.coerceIn(1, source.width),
            fareRect.bottom.coerceIn(1, source.height)
        )
        if (safeRect.width() < 60 || safeRect.height() < 25) return null

        val crop = Bitmap.createBitmap(
            source,
            safeRect.left,
            safeRect.top,
            safeRect.width(),
            safeRect.height()
        )

        return try {
            val mask = darkPixelMask(crop)
            val minArea = max(15, crop.height / 3)
            val components = connectedComponents(mask, crop.width, crop.height)
                .filter { it.area >= minArea }
                .filter { it.width >= 4 && it.height >= max(6, crop.height / 12) }
                .filter { it.aspect < 2.2 }
                .sortedBy { it.left }

            if (components.size < 2) {
                Log.d(TAG, "DIGIT_COMPONENT_COUNT_REJECT count=${components.size} rect=$safeRect boxes=${components.componentLog()}")
                return null
            }

            val maxHeight = components.maxOf { it.height }
            val templates = templates(context)
            if (templates.isEmpty()) return null

            fun looksLikeDigit(component: Component): Boolean {
                val normalHeight = component.height >= maxHeight * 0.65
                val zeroShape =
                    component.height >= maxHeight * 0.25 &&
                        component.aspect in 0.85..1.15
                return normalHeight || zeroShape
            }

            val decimalIndexes = components.indices
                .filter { components[it].height >= maxHeight * 0.25 }
                .filter { components[it].height <= maxHeight * 0.58 }
                .filter { components[it].aspect <= 0.82 }
            if (decimalIndexes.isEmpty()) {
                val possibleDigits = components.filter(::looksLikeDigit)
                for (wholeCount in min(4, possibleDigits.size) downTo 2) {
                    val digitComponents = possibleDigits.takeLast(wholeCount)
                    val groupTop = digitComponents.minOf { it.top }
                    val groupBottom = digitComponents.maxOf { it.bottom }
                    val matches = digitComponents.map { component ->
                        val normalized = normalizeGlyph(
                            mask,
                            crop.width,
                            component,
                            groupTop,
                            groupBottom
                        )
                        findBestMatch(normalized, templates)
                    }
                    if (matches.any { it.score < MIN_MATCH_SCORE }) continue

                    val digits = matches.joinToString("") { it.digit.toString() }
                    val value = digits.toDoubleOrNull() ?: continue
                    if (!isPlausible(value, pickup, trip, reservationMode)) continue

                    Log.d(
                        TAG,
                        "DIGIT_INTEGER_FARE=$value digits=$digits matches=${matches.matchLog()} rect=$safeRect"
                    )
                    return value
                }

                Log.d(
                    TAG,
                    "DIGIT_INTEGER_NO_SAFE_CANDIDATE pickup=$pickup trip=$trip boxes=${components.componentLog()}"
                )
                return null
            }

            val candidates = mutableListOf<FareCandidate>()

            for (decimalIndex in decimalIndexes) {
                val rightDigits = components
                    .drop(decimalIndex + 1)
                    .filter(::looksLikeDigit)
                    .take(2)
                if (rightDigits.size != 2) continue

                val leftDigits = components
                    .take(decimalIndex)
                    .filter(::looksLikeDigit)

                for (wholeCount in 2..min(4, leftDigits.size)) {
                    val digitComponents = leftDigits.takeLast(wholeCount) + rightDigits
                    val groupTop = digitComponents.minOf { it.top }
                    val groupBottom = digitComponents.maxOf { it.bottom }
                    val matches = digitComponents.map { component ->
                        val normalized = normalizeGlyph(
                            mask,
                            crop.width,
                            component,
                            groupTop,
                            groupBottom
                        )
                        findBestMatch(normalized, templates)
                    }
                    if (matches.any { it.score < MIN_MATCH_SCORE }) continue

                    val digits = matches.joinToString("") { it.digit.toString() }
                    val valueText = digits.dropLast(2) + "." + digits.takeLast(2)
                    if (!Regex("""\d{2,4}\.\d{2}""").matches(valueText)) continue
                    val value = valueText.toDoubleOrNull() ?: continue
                    if (!isPlausible(value, pickup, trip, reservationMode)) continue

                    val minScore = matches.minOf { it.score }
                    val averageScore = matches.map { it.score }.average()
                    val rate = value / (pickup + trip).coerceAtLeast(0.1)
                    val rateBonus = when {
                        rate in 5.0..25.0 -> 0.030
                        rate in 4.0..35.0 -> 0.012
                        else -> 0.0
                    }
                    // Do not silently drop a clear leading fare digit merely
                    // because the shorter candidate has a fractionally higher
                    // template average (for example 170.98 -> 70.98).
                    val leadingDigitBonus = wholeCount * 0.012
                    val quality =
                        (minScore * 0.7) +
                            (averageScore * 0.3) +
                            leadingDigitBonus +
                            rateBonus
                    candidates.add(FareCandidate(value, digits, matches, quality))
                }
            }

            val best = if (reservationMode) {
                // When both 21.03 and 221.03 are valid interpretations of the
                // same glyph row, a reservation must retain the clear leading
                // digit. The dedicated fare crop and two-frame confirmation
                // make the longer candidate authoritative.
                candidates.maxWithOrNull(
                    compareBy<FareCandidate> { it.digits.length }
                        .thenBy { it.quality }
                        .thenBy { it.value }
                )
            } else {
                candidates.maxByOrNull { it.quality }
            }
            if (best == null) {
                Log.d(
                    TAG,
                    "DIGIT_NO_SAFE_CANDIDATE pickup=$pickup trip=$trip boxes=${components.componentLog()}"
                )
                return null
            }

            Log.d(
                TAG,
                "DIGIT_CANDIDATES=${candidates.joinToString { "${it.value}:${"%.3f".format(it.quality)}" }}"
            )

            Log.d(
                TAG,
                "DIGIT_FARE=${best.value} digits=${best.digits} quality=${"%.3f".format(best.quality)} matches=${best.matches.matchLog()} rect=$safeRect"
            )
            best.value
        } finally {
            crop.recycle()
            Log.d(TAG, "DIGIT_DETECT_DURATION_MS=${SystemClock.elapsedRealtime() - startedAtMs}")
        }
    }

    private fun darkPixelMask(bitmap: Bitmap): BooleanArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val mask = BooleanArray(pixels.size)
        for (index in pixels.indices) {
            val color = pixels[index]
            // Integer approximation of the previous 0.299/0.587/0.114
            // luminance formula, without a getPixel JNI call per pixel.
            val gray = (
                Color.red(color) * 77 +
                    Color.green(color) * 150 +
                    Color.blue(color) * 29
                ) shr 8
            mask[index] = gray < 100
        }
        return mask
    }

    private fun connectedComponents(
        mask: BooleanArray,
        width: Int,
        height: Int
    ): List<Component> {
        val visited = BooleanArray(mask.size)
        val queueX = IntArray(mask.size)
        val queueY = IntArray(mask.size)
        val output = mutableListOf<Component>()

        fun index(x: Int, y: Int): Int = y * width + x

        for (startY in 0 until height) {
            for (startX in 0 until width) {
                val start = index(startX, startY)
                if (!mask[start] || visited[start]) continue

                var head = 0
                var tail = 0
                queueX[tail] = startX
                queueY[tail] = startY
                tail++
                visited[start] = true

                var minX = startX
                var maxX = startX
                var minY = startY
                var maxY = startY
                var area = 0

                while (head < tail) {
                    val x = queueX[head]
                    val y = queueY[head]
                    head++
                    area++
                    minX = min(minX, x)
                    maxX = max(maxX, x)
                    minY = min(minY, y)
                    maxY = max(maxY, y)

                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nextX = x + dx
                            val nextY = y + dy
                            if (nextX !in 0 until width || nextY !in 0 until height) continue
                            val next = index(nextX, nextY)
                            if (mask[next] && !visited[next]) {
                                visited[next] = true
                                queueX[tail] = nextX
                                queueY[tail] = nextY
                                tail++
                            }
                        }
                    }
                }

                output.add(Component(minX, minY, maxX + 1, maxY + 1, area))
            }
        }
        return output
    }

    private fun normalizeGlyph(
        sourceMask: BooleanArray,
        sourceWidth: Int,
        component: Component,
        groupTop: Int,
        groupBottom: Int
    ): BooleanArray {
        val output = BooleanArray(TEMPLATE_WIDTH * TEMPLATE_HEIGHT)
        val groupHeight = (groupBottom - groupTop).coerceAtLeast(1)
        val scale = 48.0 / groupHeight
        val targetWidth = max(1, (component.width * scale).roundToInt())
        val targetHeight = max(1, (component.height * scale).roundToInt())
        val offsetX = (TEMPLATE_WIDTH - targetWidth) / 2
        val offsetY = ((component.top - groupTop) * scale).roundToInt() + 4

        for (targetY in 0 until targetHeight) {
            val outputY = offsetY + targetY
            if (outputY !in 0 until TEMPLATE_HEIGHT) continue
            val sourceY = component.top + (targetY * component.height / targetHeight)
            for (targetX in 0 until targetWidth) {
                val outputX = offsetX + targetX
                if (outputX !in 0 until TEMPLATE_WIDTH) continue
                val sourceX = component.left + (targetX * component.width / targetWidth)
                if (sourceMask[sourceY * sourceWidth + sourceX]) {
                    output[outputY * TEMPLATE_WIDTH + outputX] = true
                }
            }
        }
        return output
    }

    private fun findBestMatch(
        glyph: BooleanArray,
        templates: List<DigitTemplate>
    ): Match {
        var bestDigit = '?'
        var bestScore = 0.0
        val scoreByDigit = mutableMapOf<Char, Double>()
        val darkGlyphPixels = IntArray(glyph.count { it })
        var writeIndex = 0
        for (index in glyph.indices) {
            if (glyph[index]) darkGlyphPixels[writeIndex++] = index
        }
        for (template in templates) {
            val score = shiftedDiceScore(
                darkGlyphPixels,
                template.pixels,
                template.darkPixelCount
            )
            if (score > (scoreByDigit[template.digit] ?: 0.0)) {
                scoreByDigit[template.digit] = score
            }
            if (score > bestScore) {
                bestScore = score
                bestDigit = template.digit
            }
        }
        val alternate = scoreByDigit.entries
            .filter { it.key != bestDigit }
            .maxByOrNull { it.value }
        return Match(
            digit = bestDigit,
            score = bestScore,
            alternateDigit = alternate?.key ?: '?',
            alternateScore = alternate?.value ?: 0.0
        )
    }

    private fun shiftedDiceScore(
        darkGlyphPixels: IntArray,
        templatePixels: BooleanArray,
        templateDarkPixelCount: Int
    ): Double {
        var best = 0.0
        val denominator = darkGlyphPixels.size + templateDarkPixelCount
        if (denominator == 0) return 0.0
        for (shiftY in -2..2) {
            for (shiftX in -2..2) {
                var intersection = 0
                for (pixelIndex in darkGlyphPixels) {
                    val x = pixelIndex % TEMPLATE_WIDTH
                    val y = pixelIndex / TEMPLATE_WIDTH
                    val bx = x - shiftX
                    val by = y - shiftY
                    if (
                        bx in 0 until TEMPLATE_WIDTH &&
                        by in 0 until TEMPLATE_HEIGHT &&
                        templatePixels[by * TEMPLATE_WIDTH + bx]
                    ) {
                        intersection++
                    }
                }
                val score = (2.0 * intersection) / denominator
                if (score > best) best = score
            }
        }
        return best
    }

    @Synchronized
    private fun templates(context: Context): List<DigitTemplate> {
        cachedTemplates?.let { return it }

        val loaded = try {
            DataInputStream(context.assets.open(TEMPLATE_ASSET)).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!magic.contentEquals(byteArrayOf('T'.code.toByte(), 'V'.code.toByte(), 'D'.code.toByte(), '1'.code.toByte()))) {
                    error("Invalid digit template magic")
                }
                val count = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
                val width = input.readUnsignedByte()
                val height = input.readUnsignedByte()
                if (width != TEMPLATE_WIDTH || height != TEMPLATE_HEIGHT) {
                    error("Unexpected digit template size ${width}x$height")
                }

                val byteCount = (width * height + 7) / 8
                List(count) {
                    val digit = input.readUnsignedByte().toChar()
                    val packed = ByteArray(byteCount)
                    input.readFully(packed)
                    val pixels = BooleanArray(width * height) { index ->
                        ((packed[index / 8].toInt() ushr (index % 8)) and 1) == 1
                    }
                    DigitTemplate(digit, pixels, pixels.count { it })
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "DIGIT_TEMPLATES_FAILED", error)
            emptyList()
        }

        cachedTemplates = loaded
        Log.d(TAG, "DIGIT_TEMPLATES_READY count=${loaded.size}")
        return loaded
    }

    private fun isPlausible(
        fare: Double,
        pickup: Double,
        trip: Double,
        reservationMode: Boolean
    ): Boolean {
        val total = pickup + trip
        if (fare !in 20.0..7000.0 || total <= 0.0) return false
        // Reservation fares can legitimately be much larger than instant
        // request fares. Their crop is anchored to the dedicated fare row and
        // confirmed on two frames, so only the explicit 7000 EGP ceiling is
        // applied here.
        if (reservationMode) return true
        val rate = fare / total
        return rate in 3.0..45.0 &&
            !(total > 20.0 && rate > 22.0)
    }

    private fun List<Component>.componentLog(): String =
        joinToString(" | ") { "[x=${it.left},y=${it.top},w=${it.width},h=${it.height},a=${it.area}]" }

    private fun List<Match>.matchLog(): String =
        joinToString(" | ") {
            "${it.digit}:${"%.3f".format(it.score)}" +
                "(alt=${it.alternateDigit}:${"%.3f".format(it.alternateScore)})"
        }
}
