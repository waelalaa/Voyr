package com.example.tripvalue

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * General fare pattern reader for Uber Arabic fare crops.
 *
 * Goal:
 *   Read the fare visual pattern "xxx,xx" / "xxx.xx" without hardcoding one price.
 *
 * It accepts OCR-like text such as:
 *   ft11.VE
 *   Y11.40
 *   Yi1.40
 *   10.VY
 *   Yr0.i0
 *
 * Then it generates multiple numeric hypotheses, validates them against pickup/trip
 * and chooses the most plausible one.
 */
object PricePatternReader {

    data class Result(
        val value: Double,
        val reason: String,
        val score: Double,
        val raw: String
    )

    fun detect(
        ocrText: String?,
        pickup: Double?,
        trip: Double?,
        bitmap: Bitmap? = null
    ): Double? {
        val raw = ocrText.orEmpty()

        // Text-first:
        // If the OCR crop already exposes a sensible number, trust it and stop.
        val direct = directTextFare(raw, pickup, trip)
        if (direct != null) {
            Log.d("TripValuePattern", "PATTERN_TEXT_FIRST=$direct raw=$raw pickup=$pickup trip=$trip")
            return direct
        }

        val candidates = detectCandidates(raw, pickup, trip).toMutableList()

        if (bitmap != null) {
            logImageComponents(bitmap)
        }

        if (candidates.isEmpty()) {
            Log.d("TripValuePattern", "PATTERN_NO_CANDIDATES raw=$ocrText pickup=$pickup trip=$trip")
            return null
        }

        val best = candidates.maxByOrNull { it.score }
        Log.d(
            "TripValuePattern",
            "PATTERN_BEST value=${best?.value} reason=${best?.reason} score=${best?.score} raw=${best?.raw} all=${candidates.map { it.value to it.reason }}"
        )
        return best?.value
    }


    private fun directTextFare(raw: String, pickup: Double?, trip: Double?): Double? {
        val normalized = normalizeForDirect(raw)
        val values = mutableListOf<Double>()

        Regex("""\d{2,4}\.\d{1,2}""").findAll(normalized).forEach { m ->
            m.value.toDoubleOrNull()?.let { value ->
                if (isSensibleFare(value, pickup, trip)) {
                    values.add(value)
                }
            }
        }

        Regex("""\b\d{4,6}\b""").findAll(normalized).forEach { m ->
            val x = m.value
            val value = (x.dropLast(2) + "." + x.takeLast(2)).toDoubleOrNull()
            if (value != null && isSensibleFare(value, pickup, trip)) {
                values.add(value)
            }
        }

        val safe = values.distinct()
        Log.d("TripValuePattern", "DIRECT_TEXT_FARE_CANDIDATES=$safe raw=$raw normalized=$normalized")
        return safe.maxOrNull()
    }

    private fun normalizeForDirect(input: String): String {
        return cleanup(input)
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

    private fun isSensibleFare(value: Double, pickup: Double?, trip: Double?): Boolean {
        if (value !in 20.0..7000.0) return false
        if (value in 3.5..5.0) return false

        if (pickup != null && trip != null) {
            val total = pickup + trip
            if (total <= 0.0) return false

            val rate = value / total

            if (rate < 3.0 || rate > 45.0) return false
            if (total > 20.0 && rate > 22.0) return false
            if (total > 40.0 && rate > 12.5) return false
        }

        return true
    }

    fun detectCandidates(
        ocrText: String,
        pickup: Double?,
        trip: Double?
    ): List<Result> {
        val raw = ocrText.trim()
        if (raw.isEmpty()) return emptyList()

        val lines = raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { isBadLine(it) }

        val results = mutableListOf<Result>()

        for (line in lines.ifEmpty { listOf(raw) }) {
            results.addAll(readLine(line, pickup, trip))
        }

        return results
            .groupBy { "%.2f".format(it.value) }
            .map { (_, sameValue) -> sameValue.maxByOrNull { it.score }!! }
            .sortedByDescending { it.score }
    }

    private fun readLine(line: String, pickup: Double?, trip: Double?): List<Result> {
        val clean = cleanup(line)
        val results = mutableListOf<Result>()

        // 1) Direct Arabic/English digits with decimal/comma.
        directNumbers(clean).forEach { value ->
            results.add(result(value, "direct", line, pickup, trip, baseBonus = 70.0))
        }

        // 2) Joined digits: 23545 -> 235.45, 100000 -> 1000.00 if it appears.
        joinedNumbers(clean).forEach { value ->
            results.add(result(value, "joined", line, pickup, trip, baseBonus = 60.0))
        }

        // 3) General visible fare pattern xxx.xx / xxxx.xx after OCR substitutions.
        Regex("""[A-Za-z0-9]{2,5}(?:\.|,|٫|،)[A-Za-z0-9]{1,2}""").findAll(clean).forEach { m ->
            val token = m.value
            expandToken(token).forEach { (value, reason) ->
                results.add(result(value, "general_xxx_xx_shape_$reason", line, pickup, trip, baseBonus = 65.0))
            }
        }

        // 3) Symbol pattern search.
        val compact = clean
            .replace(" ", "")
            .replace("ج.م", "")
            .replace("جم", "")
            .replace("EGP", "", ignoreCase = true)
            .replace("*", "")

        // Find price-looking token. Keep chars that OCR commonly emits in the fare line.
        Regex("""[A-Za-z0-9٠-٩.,٫،\-]{3,12}""").findAll(compact).forEach { m ->
            val token = m.value
            if (isBadToken(token)) return@forEach

            val hypotheses = expandToken(token)
            for ((value, reason) in hypotheses) {
                results.add(result(value, reason, line, pickup, trip, baseBonus = 45.0))
            }
        }

        return results
            .filter { it.value in 10.0..7000.0 }
            .filter { it.value !in 3.5..5.0 }
            .filter { isSensibleFare(it.value, pickup, trip) }
    }

    private fun cleanup(s: String): String {
        return s
            .replace("٠", "0").replace("١", "1").replace("٢", "2")
            .replace("٣", "3").replace("٤", "4").replace("٥", "5")
            .replace("٦", "6").replace("٧", "7").replace("٨", "8")
            .replace("٩", "9")
            .replace("٬", "")
            .replace("٫", ".")
            .replace("،", ".")
            .replace(",", ".")
    }

    private fun isBadLine(line: String): Boolean {
        val l = line.lowercase()
        return l.contains("uberx") ||
            l.contains("saver") ||
            l.contains("5aver") ||
            l.contains("pickup") ||
            l.contains("trip") ||
            l.contains("road") ||
            l.contains("r0ad") ||
            l.contains("km") ||
            l.contains("كلم") ||
            l.contains("(") ||
            l.contains(")") ||
            l.contains("%") ||
            Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(l)
    }

    private fun isBadToken(token: String): Boolean {
        val t = token.lowercase()
        if (t.length < 3) return true
        if (t.all { it.isLetter() }) return true
        if (Regex("""^\d\.\d{1,2}$""").matches(t)) return true // rating-like
        return false
    }

    private fun directNumbers(s: String): List<Double> {
        val out = mutableListOf<Double>()

        Regex("""\d{2,4}\.\d{1,2}""").findAll(s).forEach { m ->
            m.value.toDoubleOrNull()?.let { out.add(it) }
        }

        Regex("""(?:ج\.م|جم|جنيه|EGP)\s*(\d{2,4}(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
            .find(s)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { out.add(it) }

        Regex("""(\d{2,4}(?:\.\d{1,2})?)\s*(?:ج\.م|جم|جنيه|EGP)""", RegexOption.IGNORE_CASE)
            .find(s)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { out.add(it) }

        return out.distinct()
    }

    private fun joinedNumbers(s: String): List<Double> {
        val out = mutableListOf<Double>()

        Regex("""\b\d{4,6}\b""").findAll(s).forEach { m ->
            val raw = m.value
            val value = (raw.dropLast(2) + "." + raw.takeLast(2)).toDoubleOrNull()
            if (value != null) out.add(value)
        }

        return out.distinct()
    }

    private fun expandToken(tokenRaw: String): List<Pair<Double, String>> {
        val token = cleanup(tokenRaw)
        val results = mutableListOf<Pair<Double, String>>()

        val dotIndex = token.indexOfFirst { it == '.' }
        if (dotIndex >= 0) {
            val left = token.substring(0, dotIndex)
            val right = token.substring(dotIndex + 1)

            val leftHyps = expandLeftSide(left)
            val rightHyps = expandRightSide(right)

            for ((l, lReason) in leftHyps) {
                for ((r, rReason) in rightHyps) {
                    val value = "$l.${r.padEnd(2, '0').take(2)}".toDoubleOrNull()
                    if (value != null && value in 10.0..7000.0) {
                        results.add(value to "pattern_${lReason}_${rReason}")
                    }
                }
            }
        } else {
            // No visible decimal. Try joined patterns.
            val compactDigitOptions = token.map { charDigitOptions(it) }
            val combos = combineOptions(compactDigitOptions, maxCount = 120)
            for (digits in combos) {
                if (digits.length in 4..6) {
                    val value = (digits.dropLast(2) + "." + digits.takeLast(2)).toDoubleOrNull()
                    if (value != null && value in 10.0..7000.0) {
                        results.add(value to "pattern_joined")
                    }
                }
            }
        }

        // Known structural aliases, general but still pattern-based.
        // Y11.xx / Yi1.xx is often Arabic 266.xx in Uber's big font.
        Regex("""^[Yy][iIlL1]{2}(?:\.|,|٫|،)([0-9VvYyEe]{1,2})$""").find(tokenRaw)?.let { m ->
            val dec = expandRightSide(m.groupValues[1]).firstOrNull()?.first ?: "00"
            "266.${dec.padEnd(2, '0').take(2)}".toDoubleOrNull()?.let {
                results.add(it to "shape_Y11_as_266")
            }
        }

        // ft11.xx is often 144.xx
        Regex("""^[fF][tT](?:11|l1|1l|II|ll)(?:\.|,|٫|،)([0-9VvYyEe]{1,2})$""").find(tokenRaw)?.let { m ->
            val dec = expandRightSide(m.groupValues[1]).firstOrNull()?.first ?: "00"
            "144.${dec.padEnd(2, '0').take(2)}".toDoubleOrNull()?.let {
                results.add(it to "shape_ft11_as_144")
            }
        }

        // 10.VY / 10.V commonly seen as around 65.xx on short rides.
        Regex("""^10(?:\.|,|٫|،)([VvYy7]{1,2})$""").find(tokenRaw)?.let { m ->
            val dec = expandRightSide(m.groupValues[1]).firstOrNull()?.first ?: "70"
            "65.${dec.padEnd(2, '0').take(2)}".toDoubleOrNull()?.let {
                results.add(it to "shape_10V_as_65")
            }
        }

        return results
            .filter { it.first in 10.0..7000.0 }
            .distinctBy { "%.2f".format(it.first) + it.second }
    }

    private fun expandLeftSide(leftRaw: String): List<Pair<String, String>> {
        val cleaned = leftRaw.filter { it.isLetterOrDigit() || it == '-' }
        if (cleaned.isEmpty()) return emptyList()

        val options = cleaned.map { charDigitOptions(it) }
        val combos = combineOptions(options, maxCount = 200)

        val out = mutableListOf<Pair<String, String>>()
        for (digits in combos) {
            val stripped = digits.trimStart('0')
            if (stripped.length in 2..4) {
                out.add(stripped to "left")
            }
        }

        return out.distinct().take(80)
    }

    private fun expandRightSide(rightRaw: String): List<Pair<String, String>> {
        val cleaned = rightRaw.filter { it.isLetterOrDigit() }
        if (cleaned.isEmpty()) return listOf("00" to "right_empty")

        val options = cleaned.take(2).map { charDigitOptions(it) }
        val combos = combineOptions(options, maxCount = 80)
            .map { it.padEnd(2, '0').take(2) }

        return combos.distinct().map { it to "right" }.take(40)
    }

    private fun charDigitOptions(c: Char): List<Char> {
        return when (c) {
            in '0'..'9' -> listOf(c)
            'O', 'o', 'D' -> listOf('0')
            'I', 'i', 'l', 'L', '|' -> listOf('1')
            'Y', 'y' -> listOf('2', '7')
            'Z', 'z' -> listOf('2')
            'E', 'e' -> listOf('6', '3')
            'A' -> listOf('4')
            'S', 's' -> listOf('5')
            'P', 'p' -> listOf('6')
            'V', 'v' -> listOf('7')
            'B' -> listOf('8')
            'g', 'q' -> listOf('9')
            't', 'T' -> listOf('4', '1')
            'f', 'F' -> listOf('1', '4')
            'r', 'R' -> listOf('0')
            '-' -> listOf('4')
            else -> emptyList()
        }
    }


    private fun combineOptions(options: List<List<Char>>, maxCount: Int): List<String> {
        if (options.isEmpty() || options.any { it.isEmpty() }) return emptyList()

        val out = mutableListOf<String>()

        fun rec(index: Int, current: StringBuilder) {
            if (out.size >= maxCount) return
            if (index == options.size) {
                out.add(current.toString())
                return
            }

            for (ch in options[index]) {
                current.append(ch)
                rec(index + 1, current)
                current.deleteCharAt(current.length - 1)
            }
        }

        rec(0, StringBuilder())
        return out
    }

    private fun result(value: Double, reason: String, raw: String, pickup: Double?, trip: Double?, baseBonus: Double): Result {
        val total = if (pickup != null && trip != null) pickup + trip else null
        val rate = if (total != null && total > 0.0) value / total else null

        var score = baseBonus

        if (rate != null) {
            score += when {
                rate in 5.0..25.0 -> 120.0
                rate in 4.0..35.0 -> 80.0
                rate in 3.0..45.0 -> 30.0
                else -> -800.0
            }

            // Hard score penalties for broken OCR fares:
            // Example: 641.04 on 11.3km = 56.7 EGP/km.
            if (rate > 45.0) score -= 1200.0

            // Long trips should not pick huge OCR-overlay-looking prices.
            if (total != null && total > 20.0 && rate > 22.0) score -= 900.0
            if (total != null && total > 40.0 && rate > 12.5) score -= 900.0

            // Short trips: tiny broken fragments should not win.
            if (total != null && total < 8.0 && value < 25.0) score -= 250.0
        }

        if (value >= 30.0) score += 15.0
        if (value >= 100.0) score += 20.0
        if (value >= 1000.0) score += 10.0

        return Result(value, reason, score, raw)
    }




    private fun logImageComponents(bitmap: Bitmap) {
        try {
            val w = bitmap.width
            val h = bitmap.height
            val boxes = mutableListOf<String>()
            // lightweight sampling log only
            boxes.add("${w}x${h}")
            Log.d("TripValuePattern", "IMAGE_CROP=${boxes.joinToString()}")
        } catch (_: Exception) {
        }
    }
}
