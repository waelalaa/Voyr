package com.example.tripvalue.detection

import com.example.tripvalue.PriceDetector

/**
 * Detects OCR blocks in the fare band that look like ratings or other noise
 * (Samsung A71: 4.xx rating misread as fare).
 */
object MisleadingFareDetector {
    fun isMisleadingBlock(text: String, normalizeText: (String) -> String): Boolean {
        val compact = normalizeText(text)
            .replace("O", "0").replace("o", "0")
            .replace(" ", "")
        if (Regex("""^\d\.\d{2}$""").matches(compact)) return true
        val parsed = PriceDetector.detectFromText(text)
        if (parsed != null && parsed < 10.0) return true
        if (parsed != null && parsed in 3.5..5.0) return true
        return Regex("""(\d+(?:\.\d+)?)""")
            .findAll(compact)
            .mapNotNull { it.groupValues.getOrNull(1)?.toDoubleOrNull() }
            .any { it in 3.5..5.0 }
    }
}
