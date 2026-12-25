package org.libre.launcher.utils;

import android.os.Build;
import android.system.Os;
import android.util.Log;

import org.libre.launcher.RustManifestParser;

import java.io.File;
import java.lang.reflect.Method;

public class SocUtils {
    private static final String TAG = "SocUtils";
    public static String getSystemProperty(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method m = c.getMethod("get", String.class);
            String val = (String) m.invoke(null, key);
            return (val != null && !val.isEmpty()) ? val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String getSocModel() {
        String raw = null;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                java.lang.reflect.Field f = Build.class.getField("SOC_MODEL");
                Object val = f.get(null);
                if (val instanceof String && !((String) val).isEmpty() && !Build.UNKNOWN.equals(val)) {
                    raw = (String) val;
                }
            } catch (Throwable ignored) {}
        }
        if (raw == null) raw = getSystemProperty("ro.soc.model");
        if (raw == null) raw = getSystemProperty("ro.board.platform");
        if (raw == null) raw = Build.HARDWARE;

        if (raw != null) {
            return RustManifestParser.lookupSocName(raw);
        }
        return "ARM64 Processor";
    }

    public static File setupFakeProc(File cacheDir) {
        if (cacheDir == null) return null;
        File fakeProcDir = new File(cacheDir, "fake_proc");
        if (!fakeProcDir.exists() && !fakeProcDir.mkdirs()) {
            return null;
        }

        File procReal = new File("/proc");
        File[] entries = procReal.listFiles();
        if (entries != null) {
            for (File entry : entries) {
                String name = entry.getName();
                if ("cpuinfo".equals(name) || "stat".equals(name) || "version".equals(name) || "uptime".equals(name)) continue;
                File link = new File(fakeProcDir, name);
                if (!link.exists()) {
                    try {
                        Os.symlink(entry.getAbsolutePath(), link.getAbsolutePath());
                    } catch (Throwable ignored) {}
                }
            }
        }

        String soc = getSocModel();
        String kernelVer = System.getProperty("os.version", "5.10.0");
        int cpus = Runtime.getRuntime().availableProcessors();
        long nowSec = System.currentTimeMillis() / 1000L;
        long uptimeSec = android.os.SystemClock.elapsedRealtime() / 1000L;
        try {
            if (!RustManifestParser.setupFakeProcFiles(fakeProcDir.getAbsolutePath(), soc, kernelVer, cpus, nowSec, uptimeSec)) {
                Log.w(TAG, "Failed to generate fake /proc files in Rust");
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to setup fake /proc files", t);
        }

        return fakeProcDir;
    }
}
