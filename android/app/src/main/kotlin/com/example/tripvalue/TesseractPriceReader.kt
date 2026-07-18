package com.example.tripvalue

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Lightweight Arabic/Indic digit OCR for TripValue fare crop only.
 *
 * This does NOT run on the full screen.
 * It runs only on the small fare crop and only when ML Kit/fast text fails or gives an implausible fare.
 *
 * Required:
 * 1) Gradle dependency:
 *    implementation("com.rmtheis:tess-two:9.1.0")
 *
 * 2) Put the official Tesseract 3.04 Arabic traineddata + Cube files in:
 *    android/app/src/main/assets/tessdata/
 */
object TesseractPriceReader {

    private const val TAG = "TripValueTess"
    private const val LANG = "ara"
    private const val DATA_VERSION = "ara_cube_3_04_v1"

    private val DATA_FILES = listOf(
        "ara.traineddata",
        "ara.cube.bigrams",
        "ara.cube.fold",
        "ara.cube.lm",
        "ara.cube.nn",
        "ara.cube.params",
        "ara.cube.size",
        "ara.cube.word-freq"
    )

    private var tess: TessBaseAPI? = null
    private var isReady = false
    private var lastInitError: String? = null

    @Synchronized
    fun readFare(
        context: Context,
        bitmap: Bitmap?,
        pickup: Double,
        trip: Double
    ): Double? {
        if (bitmap == null) return null

        if (!ensureReady(context)) {
            Log.d(TAG, "TESS_NOT_READY error=$lastInitError")
            return null
        }

        return try {
            val processed = preprocessForTess(bitmap)

            val api = tess ?: return null
            api.setImage(processed)
            val raw = api.utF8Text.orEmpty()
            api.clear()

            val normalized = normalizeArabicDigits(raw)
            val fare = extractBestFare(normalized, pickup, trip)

            Log.d(TAG, "TESS_RAW=$raw")
            Log.d(TAG, "TESS_NORMALIZED=$normalized")
            Log.d(TAG, "TESS_FARE=$fare pickup=$pickup trip=$trip")

            fare
        } catch (e: Exception) {
            Log.e(TAG, "TESS_READ_FAILED", e)
            null
        }
    }

    @Synchronized
    private fun ensureReady(context: Context): Boolean {
        if (isReady && tess != null) return true

        return try {
            val dataPath = prepareTessData(context)
            val api = TessBaseAPI()

            val initialized = api.init(
                dataPath.absolutePath,
                LANG,
                TessBaseAPI.OEM_CUBE_ONLY
            )
            if (!initialized) {
                api.end()
                error("Arabic Cube OCR initialization returned false")
            }

            // Keep it focused on the single, large fare line.
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)

            // Whitelist Arabic-Indic + Western digits and separators only.
            api.setVariable(
                TessBaseAPI.VAR_CHAR_WHITELIST,
                "0123456789\u0660\u0661\u0662\u0663\u0664\u0665\u0666\u0667\u0668\u0669\u066B\u060C.,"
            )

            tess = api
            isReady = true
            lastInitError = null

            Log.d(TAG, "TESS_READY dataPath=${dataPath.absolutePath}")
            true
        } catch (e: Exception) {
            lastInitError = e.message
            Log.e(TAG, "TESS_INIT_FAILED", e)
            false
        }
    }

    private fun prepareTessData(context: Context): File {
        val root = File(context.filesDir, "tesseract")
        val tessDataDir = File(root, "tessdata")

        if (!tessDataDir.exists()) tessDataDir.mkdirs()

        val versionFile = File(root, "tessdata.version")
        val needsInstall = versionFile.readTextOrNull() != DATA_VERSION ||
            DATA_FILES.any { !File(tessDataDir, it).exists() }

        if (needsInstall) {
            for (fileName in DATA_FILES) {
                val outFile = File(tessDataDir, fileName)
                context.assets.open("tessdata/$fileName").use { input ->
                    FileOutputStream(outFile, false).use { output ->
                        input.copyTo(output)
                    }
                }
            }
            versionFile.writeText(DATA_VERSION)
        }

        return root
    }

    private fun File.readTextOrNull(): String? =
        try {
            if (exists()) readText() else null
        } catch (_: Exception) {
            null
        }

    private fun preprocessForTess(src: Bitmap): Bitmap {
        // Upscale only the crop, not the whole screen.
        val scale = when {
            src.width < 700 -> 3
            src.width < 1200 -> 2
            else -> 1
        }

        val scaled = if (scale > 1) {
            Bitmap.createScaledBitmap(src, src.width * scale, src.height * scale, true)
        } else {
            src.copy(Bitmap.Config.ARGB_8888, false)
        }

        val out = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)

        for (y in 0 until scaled.height) {
            for (x in 0 until scaled.width) {
                val c = scaled.getPixel(x, y)
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff
                val gray = (r * 0.299 + g * 0.587 + b * 0.114).roundToInt()

                // Strong black/white threshold. Uber fare is high contrast.
                val bw = if (gray < 150) 0xff000000.toInt() else 0xffffffff.toInt()
                out.setPixel(x, y, bw)
            }
        }

        return out
    }

    private fun normalizeArabicDigits(input: String): String {
        return input
            .replace("\u0660", "0")
            .replace("\u0661", "1")
            .replace("\u0662", "2")
            .replace("\u0663", "3")
            .replace("\u0664", "4")
            .replace("\u0665", "5")
            .replace("\u0666", "6")
            .replace("\u0667", "7")
            .replace("\u0668", "8")
            .replace("\u0669", "9")
            .replace("\u066B", ".")
            .replace("\u060C", ".")
            .replace(",", ".")
            .replace(" ", "")
            .trim()
    }

    private fun extractBestFare(text: String, pickup: Double, trip: Double): Double? {
        val candidates = mutableListOf<Double>()

        Regex("""\d{2,4}\.\d{1,2}""").findAll(text).forEach { m ->
            m.value.toDoubleOrNull()?.let(candidates::add)
        }

        Regex("""\b\d{4,6}\b""").findAll(text).forEach { m ->
            val x = m.value
            (x.dropLast(2) + "." + x.takeLast(2)).toDoubleOrNull()?.let(candidates::add)
        }

        val safe = candidates
            .filter { isPlausible(it, pickup, trip) }
            .distinct()

        Log.d(TAG, "TESS_CANDIDATES=$candidates safe=$safe text=$text")

        return safe.maxOrNull()
    }

    private fun isPlausible(fare: Double, pickup: Double, trip: Double): Boolean {
        val total = pickup + trip
        if (total <= 0.0) return false

        val rate = fare / total

        if (fare !in 20.0..7000.0) return false
        if (rate < 3.0 || rate > 45.0) return false
        if (total > 20.0 && rate > 22.0) return false
        if (total > 40.0 && rate > 12.5) return false

        return true
    }
}
