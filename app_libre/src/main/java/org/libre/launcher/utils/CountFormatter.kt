package org.libre.launcher.utils

import org.libre.launcher.RustManifestParser
import java.util.Locale

/** Short counts for download and favorite numbers: 950, 1.2K, 159M. */
object CountFormatter {
    @JvmStatic
    fun compact(count: Long): String {
        if (RustManifestParser.isAvailable()) {
            return RustManifestParser.formatCompactCount(count)
        }
        if (count < 1_000) return count.toString()
        val value: Double
        val suffix: String
        when {
            count < 1_000_000 -> { value = count / 1_000.0; suffix = "K" }
            count < 1_000_000_000L -> { value = count / 1_000_000.0; suffix = "M" }
            else -> { value = count / 1_000_000_000.0; suffix = "B" }
        }
        if (value >= 100) return String.format(Locale.US, "%.0f%s", value, suffix)
        val text = String.format(Locale.US, "%.1f", value).removeSuffix(".0")
        return text + suffix
    }
}
