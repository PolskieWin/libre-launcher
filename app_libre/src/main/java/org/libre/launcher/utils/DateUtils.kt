package org.libre.launcher.utils

import org.libre.launcher.JVersionList
import org.libre.launcher.RustManifestParser
import org.libre.launcher.Tools
import java.text.DateFormat
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale

/** Utils for date-based activation of launcher compatibility workarounds. */
object DateUtils {
    private val isoDateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    }
    private val displayDateFormat = object : ThreadLocal<DateFormat>() {
        override fun initialValue(): DateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)
    }

    @JvmStatic
    fun formatIsoDisplayDate(iso: String?): String? {
        if (iso == null || iso.length < 10) return null
        val day = iso.substring(0, 10)
        return try {
            val date = isoDateFormat.get()?.parse(day)
            if (date == null) day else displayDateFormat.get()?.format(date) ?: day
        } catch (_: ParseException) {
            day
        }
    }

    @JvmStatic
    @Throws(ParseException::class)
    fun parseReleaseDate(releaseTime: String?): Date? {
        if (releaseTime == null) return null
        val tIndex = releaseTime.indexOf('T')
        val datePart = if (tIndex != -1) releaseTime.substring(0, tIndex) else releaseTime
        return isoDateFormat.get()?.parse(datePart)
    }

    @JvmStatic
    fun dateBefore(date: Date?, year: Int, month: Int, dayOfMonth: Int): Boolean {
        if (date == null) return false
        return date.before(Date(GregorianCalendar(year, month, dayOfMonth).timeInMillis))
    }

    @JvmStatic
    fun isIsoDateBefore(releaseTime: String?, year: Int, month: Int, dayOfMonth: Int): Boolean {
        if (releaseTime == null) return false
        if (RustManifestParser.isAvailable()) {
            return RustManifestParser.isIsoDateBefore(releaseTime, year, month, dayOfMonth)
        }
        return try {
            dateBefore(parseReleaseDate(releaseTime), year, month, dayOfMonth)
        } catch (_: ParseException) {
            false
        }
    }

    @JvmStatic
    @Throws(ParseException::class)
    fun getOriginalReleaseDate(gameVersion: JVersionList.Version?): Date? {
        var version = gameVersion ?: return null
        version = if (Tools.isValidString(version.inheritsFrom)) {
            Tools.getVersionInfo(version.inheritsFrom, true) ?: version
        } else {
            // Re-read without inheriting so modded metadata doesn't overwrite original releaseTime.
            Tools.getVersionInfo(version.id, true) ?: version
        }
        return if (version.releaseTime == null) null else parseReleaseDate(version.releaseTime)
    }
}
