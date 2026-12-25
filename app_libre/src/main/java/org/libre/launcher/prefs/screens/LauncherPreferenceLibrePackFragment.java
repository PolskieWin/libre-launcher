package org.libre.launcher.prefs.screens;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.preference.ListPreference;
import androidx.preference.Preference;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.libre.launcher.LibreApplication;
import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.contracts.OpenDocumentWithExtension;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.librepack.LibrePackExporter;
import org.libre.launcher.librepack.LibrePackImporter;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Settings screen for LibrePack — Libre Launcher's native instance backup format.
 * Provides instance export (creates a .librepack archive) and import (restores from one).
 */
public class LauncherPreferenceLibrePackFragment extends LauncherPreferenceFragment {

    private final AtomicBoolean mOperationInProgress = new AtomicBoolean(false);

    private final ActivityResultLauncher<Object> mImportLauncher = registerForActivityResult(
            new OpenDocumentWithExtension("librepack"),
            uri -> {
                if (uri == null) return;
                runImport(uri);
            }
    );

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        addPreferencesFromResource(R.xml.pref_librepack);
        populateInstanceList();
        setupImport();
        setupExport();
    }

    private void populateInstanceList() {
        ListPreference instancePref = requirePreference("librepack_instance_selector", ListPreference.class);
        List<Instance> instances;
        try {
            instances = Instances.loadAllInstances();
        } catch (IOException e) {
            instances = new ArrayList<>();
        }

        if (instances.isEmpty()) {
            instancePref.setEnabled(false);
            instancePref.setSummary(R.string.librepack_no_instances);
            return;
        }

        String[] entries = new String[instances.size()];
        String[] values  = new String[instances.size()];
        for (int i = 0; i < instances.size(); i++) {
            Instance inst = instances.get(i);
            String label = Tools.isValidString(inst.name) ? inst.name : inst.getKey();
            entries[i] = label;
            values[i]  = inst.getKey();
        }

        instancePref.setEnabled(true);
        instancePref.setEntries(entries);
        instancePref.setEntryValues(values);
        instancePref.setOnPreferenceChangeListener((pref, newValue) -> {
            String key = newValue instanceof String ? (String) newValue : null;
            int idx = key != null ? instancePref.findIndexOfValue(key) : -1;
            instancePref.setSummary(idx >= 0 ? entries[idx] : getString(R.string.librepack_instance_selector_summary));
            return true;
        });
        if (instances.size() == 1) {
            instancePref.setValue(values[0]);
            instancePref.setSummary(entries[0]);
        } else {
            String currentVal = instancePref.getValue();
            int currentIdx = currentVal != null ? instancePref.findIndexOfValue(currentVal) : -1;
            instancePref.setSummary(currentIdx >= 0 ? entries[currentIdx] : getString(R.string.librepack_instance_selector_summary));
        }
    }

    private void setupImport() {
        Preference importPref = requirePreference("librepack_import");
        importPref.setOnPreferenceClickListener(p -> {
            mImportLauncher.launch(null);
            return true;
        });
    }

    private void setupExport() {
        Preference exportPref = requirePreference("librepack_export");
        exportPref.setOnPreferenceClickListener(p -> {
            ListPreference instancePref = requirePreference(
                    "librepack_instance_selector", ListPreference.class);
            String selectedKey = instancePref.getValue();
            if (selectedKey == null || selectedKey.isEmpty()) {
                Toast.makeText(requireContext(),
                        R.string.librepack_select_instance_first, Toast.LENGTH_SHORT).show();
                return true;
            }

            Instance instance = Instances.loadInstance(selectedKey);
            if (instance == null) {
                Toast.makeText(requireContext(),
                        R.string.librepack_instance_load_error, Toast.LENGTH_SHORT).show();
                return true;
            }

            String safeName = (Tools.isValidString(instance.name)
                    ? instance.name.trim() : selectedKey)
                    .replaceAll("[^a-zA-Z0-9._\\- ]", "_")
                    .trim();
            if (safeName.isEmpty() || ".".equals(safeName) || "..".equals(safeName)) {
                safeName = selectedKey.replaceAll("[^a-zA-Z0-9._\\-]", "_");
            }
            if (safeName.isEmpty()) safeName = "instance";
            File outputFile = new File(Tools.DIR_GAME_HOME, safeName + ".librepack");

            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.librepack_export_confirm_title)
                    .setMessage(getString(R.string.librepack_export_confirm_message, outputFile.getAbsolutePath()))
                    .setPositiveButton(R.string.librepack_export_button, (d, w) ->
                            startExport(instance, outputFile))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
    }

    private void startExport(Instance instance, File outputFile) {
        if (!mOperationInProgress.compareAndSet(false, true)) return;
        final Context appContext = requireContext().getApplicationContext();
        LibreApplication.sExecutorService.execute(() -> {
            try {
                LibrePackExporter.export(instance, outputFile, null);
                Tools.runOnUiThread(() ->
                        Toast.makeText(appContext,
                                appContext.getString(R.string.librepack_export_success, outputFile.getName()),
                                Toast.LENGTH_LONG).show());
            } catch (IOException e) {
                Tools.showErrorRemote(appContext,
                        R.string.librepack_export_error, e);
            } finally {
                mOperationInProgress.set(false);
            }
        });
    }

    private void runImport(Uri uri) {
        if (!mOperationInProgress.compareAndSet(false, true)) return;
        final Context appContext = requireContext().getApplicationContext();
        LibreApplication.sExecutorService.execute(() -> {
            try {
                LibrePackImporter.importAsync(appContext, uri, new LibrePackImporter.ResultListener() {
                    @Override
                    public void onSuccess(String instanceName) {
                        Tools.runOnUiThread(() -> {
                            Toast.makeText(appContext,
                                    appContext.getString(R.string.librepack_import_success, instanceName),
                                    Toast.LENGTH_LONG).show();
                            if (isAdded()) populateInstanceList();
                        });
                    }

                    @Override
                    public void onError(String message) {
                        Tools.runOnUiThread(() ->
                                Toast.makeText(appContext, message, Toast.LENGTH_LONG).show());
                    }
                });
            } finally {
                mOperationInProgress.set(false);
            }
        });
    }
}
