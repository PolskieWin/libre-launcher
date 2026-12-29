package org.libre.launcher.prefs.screens

import android.content.SharedPreferences
import android.os.Bundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.libre.launcher.R
import org.libre.launcher.Tools
import org.libre.launcher.game.renderer.impl.MesaRenderSpec
import org.libre.launcher.prefs.CustomSeekBarPreference
import org.libre.launcher.prefs.LauncherPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * LibreMobile renderer settings: OpenGL version override, multidraw fallback,
 * mobile-tuned FP16 FSR 1 upscaling, GLSL precision patching, and shader cache management.
 */
class LibreMobileSettingsFragment : LauncherPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_libremobile)

        val backendPref = requirePreference(
            LauncherPreferences.PREF_KEY_LM_BACKEND,
            ListPreference::class.java
        )
        val mesaAvailable = hasMesa()
        val backendEntries = mutableListOf(getString(R.string.lm_backend_auto))
        val backendValues = mutableListOf("auto")
        if (mesaAvailable) {
            backendEntries.add(getString(R.string.lm_backend_zink))
            backendValues.add("zink")
        }
        backendEntries.add(getString(R.string.lm_backend_mobileglues))
        backendValues.add("mobileglues")
        if (mesaAvailable) {
            backendEntries.add(getString(R.string.lm_backend_libregl))
            backendValues.add("libregl")
        }
        backendPref.entries = backendEntries.toTypedArray()
        backendPref.entryValues = backendValues.toTypedArray()
        if (!mesaAvailable && (LauncherPreferences.PREF_LM_BACKEND == "zink" || LauncherPreferences.PREF_LM_BACKEND == "libregl")) {
            LauncherPreferences.PREF_LM_BACKEND = "auto"
            LauncherPreferences.DEFAULT_PREF?.edit()
                ?.putString(LauncherPreferences.PREF_KEY_LM_BACKEND, "auto")
                ?.apply()
        }

        val glVersionPref = requirePreference(
            LauncherPreferences.PREF_KEY_LM_GL_VERSION,
            ListPreference::class.java
        )
        glVersionPref.entries = arrayOf(
            getString(R.string.lm_gl_version_auto),
            getString(R.string.lm_gl_version_46),
            getString(R.string.lm_gl_version_45),
            getString(R.string.lm_gl_version_43),
            getString(R.string.lm_gl_version_41),
            getString(R.string.lm_gl_version_33),
            getString(R.string.lm_gl_version_32),
        )
        glVersionPref.entryValues = arrayOf("auto", "4.6", "4.5", "4.3", "4.1", "3.3", "3.2")

        val sharpnessPref = requirePreference(
            LauncherPreferences.PREF_KEY_LM_FSR1_SHARPNESS,
            CustomSeekBarPreference::class.java
        )
        sharpnessPref.setSuffix(" %")

        requirePreference("libremobile_clear_cache").setOnPreferenceClickListener {
            confirmClearCache()
            true
        }

        requirePreference("libremobile_reset").setOnPreferenceClickListener {
            confirmResetDefaults()
            true
        }

        syncFromPreferences()
    }

    override fun onResume() {
        super.onResume()
        syncFromPreferences()
        refreshCacheSize()
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences, s: String?) {
        super.onSharedPreferenceChanged(p, s)
        if (s == null || s.startsWith("libremobile_") || s == "resolutionRatio") {
            updateDynamicSummaries()
        }
    }

    private fun hasMesa(): Boolean =
        MesaRenderSpec.hasMesaInstalled(context)

    private fun syncFromPreferences() {
        if (!hasMesa() && (LauncherPreferences.PREF_LM_BACKEND == "zink" || LauncherPreferences.PREF_LM_BACKEND == "libregl")) {
            LauncherPreferences.PREF_LM_BACKEND = "auto"
            LauncherPreferences.DEFAULT_PREF?.edit()
                ?.putString(LauncherPreferences.PREF_KEY_LM_BACKEND, "auto")
                ?.apply()
        }
        findPreference<SwitchPreferenceCompat>(LauncherPreferences.PREF_KEY_LM_FORCE_BACKEND)?.isChecked =
            LauncherPreferences.PREF_LM_FORCE_BACKEND
        findPreference<ListPreference>(LauncherPreferences.PREF_KEY_LM_BACKEND)?.value =
            LauncherPreferences.PREF_LM_BACKEND
        findPreference<ListPreference>(LauncherPreferences.PREF_KEY_LM_GL_VERSION)?.value =
            LauncherPreferences.PREF_LM_GL_VERSION
        findPreference<SwitchPreferenceCompat>(LauncherPreferences.PREF_KEY_LM_DISABLE_MULTIDRAW)?.isChecked =
            LauncherPreferences.PREF_LM_DISABLE_MULTIDRAW
        findPreference<SwitchPreferenceCompat>(LauncherPreferences.PREF_KEY_LM_FSR1)?.isChecked =
            LauncherPreferences.PREF_LM_FSR1
        findPreference<CustomSeekBarPreference>(LauncherPreferences.PREF_KEY_LM_FSR1_SHARPNESS)?.value =
            LauncherPreferences.PREF_LM_FSR1_SHARPNESS
        findPreference<SwitchPreferenceCompat>(LauncherPreferences.PREF_KEY_LM_GLSL_PRECISION)?.isChecked =
            LauncherPreferences.PREF_LM_GLSL_PRECISION
        findPreference<SwitchPreferenceCompat>(LauncherPreferences.PREF_KEY_LM_SINGLE_FILE_CACHE)?.isChecked =
            LauncherPreferences.PREF_LM_SINGLE_FILE_CACHE
        updateDynamicSummaries()
    }

    private fun updateDynamicSummaries() {
        val scalePercent = (LauncherPreferences.PREF_SCALE_FACTOR * 100f).roundToInt()
        val fsr1Enabled = LauncherPreferences.PREF_LM_FSR1
        val forceBackend = LauncherPreferences.PREF_LM_FORCE_BACKEND
        val backendPref = findPreference<ListPreference>(LauncherPreferences.PREF_KEY_LM_BACKEND)
        val backendLabel = when (LauncherPreferences.PREF_LM_BACKEND) {
            "zink" -> getString(R.string.lm_backend_zink)
            "mobileglues" -> getString(R.string.lm_backend_mobileglues)
            "libregl" -> getString(R.string.lm_backend_libregl)
            else -> getString(R.string.lm_backend_auto)
        }
        findPreference<SwitchPreferenceCompat>(LauncherPreferences.PREF_KEY_LM_FORCE_BACKEND)?.summary =
            if (forceBackend && LauncherPreferences.PREF_LM_BACKEND != "auto") {
                getString(R.string.lm_force_backend_summary_on, backendLabel)
            } else {
                getString(R.string.lm_force_backend_summary_off)
            }
        backendPref?.isEnabled = true

        findPreference<SwitchPreferenceCompat>(LauncherPreferences.PREF_KEY_LM_FSR1)?.summary = when {
            !fsr1Enabled -> getString(R.string.lm_fsr1_summary_off)
            scalePercent < 95 -> getString(R.string.lm_fsr1_summary_active, scalePercent)
            else -> getString(R.string.lm_fsr1_summary_autoskip, scalePercent)
        }

        findPreference<CustomSeekBarPreference>(LauncherPreferences.PREF_KEY_LM_FSR1_SHARPNESS)?.apply {
            isEnabled = fsr1Enabled
            val sharpness = (LauncherPreferences.PREF_LM_FSR1_SHARPNESS.coerceIn(0, 100)) / 100f
            summary = String.format(Locale.ROOT, getString(R.string.lm_fsr1_sharpness_summary), sharpness)
        }
    }

    private fun shaderCacheDir(): File? {
        val cacheRoot = Tools.DIR_CACHE ?: return null
        return File(cacheRoot, "libre_shaders")
    }

    private fun refreshCacheSize() {
        val pref = findPreference<Preference>("libremobile_clear_cache") ?: return
        val dir = shaderCacheDir()
        if (dir == null) {
            pref.summary = getString(R.string.lm_clear_cache_summary_empty)
            pref.isEnabled = false
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { computeDirSize(dir) }
            if (!isAdded) return@launch
            if (bytes > 0L) {
                pref.summary = getString(
                    R.string.lm_clear_cache_summary_size,
                    Formatter.formatShortFileSize(requireContext(), bytes)
                )
                pref.isEnabled = true
            } else {
                pref.summary = getString(R.string.lm_clear_cache_summary_empty)
                pref.isEnabled = false
            }
        }
    }

    private fun confirmClearCache() {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.lm_clear_cache_title)
            .setMessage(R.string.lm_clear_cache_confirm)
            .setPositiveButton(R.string.ok) { _, _ -> clearCache() }
            .setNegativeButton(R.string.dialog_negative, null)
            .show()
    }

    private fun clearCache() {
        val dir = shaderCacheDir() ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                if (dir.exists()) {
                    dir.deleteRecursively()
                }
            }
            if (!isAdded) return@launch
            Toast.makeText(requireContext(), R.string.lm_clear_cache_done, Toast.LENGTH_SHORT).show()
            refreshCacheSize()
        }
    }

    private fun confirmResetDefaults() {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.lm_reset_title)
            .setMessage(R.string.lm_reset_confirm)
            .setPositiveButton(R.string.ok) { _, _ ->
                LauncherPreferences.resetLibreMobileDefaults()
                syncFromPreferences()
                Toast.makeText(requireContext(), R.string.lm_reset_done, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.dialog_negative, null)
            .show()
    }

    private fun computeDirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        val children = file.listFiles() ?: return 0L
        var total = 0L
        for (child in children) {
            total += computeDirSize(child)
        }
        return total
    }
}
