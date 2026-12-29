package org.libre.launcher;

import static org.libre.launcher.Architecture.archAsString;

import android.content.res.AssetManager;
import android.util.Log;

import com.kdt.mcgui.ProgressLayout;

import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.multirt.MultiRTUtils;
import org.libre.launcher.multirt.Runtime;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.progresskeeper.DownloaderProgressWrapper;
import org.libre.launcher.utils.DownloadUtils;
import org.libre.launcher.utils.SignatureCheckUtil;
import org.libre.launcher.utils.jre.RuntimeSelectionException;

import org.json.JSONArray;
import org.json.JSONObject;
import org.libre.launcher.RustManifestParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class NewJREUtil {
    private static final String DOWNLOAD_URL = "https://mojolauncher.github.io/jre-download/";
    private static final String JRE8_ZIP_URL = "https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/download/rolling/jre8-pojav.zip";
    private static final long MAX_JRE8_TAR_BYTES = 128L * 1024L * 1024L;
    private static final int MAX_JRE8_VERSION_BYTES = 4096;
    private static final Object sInstallLock = new Object();

    private static void maybeSetDefaultRuntime(String runtimeName) {
        if (runtimeName == null || runtimeName.isEmpty()) return;
        if (LauncherPreferences.PREF_DEFAULT_RUNTIME == null || LauncherPreferences.PREF_DEFAULT_RUNTIME.isEmpty()) {
            LauncherPreferences.PREF_DEFAULT_RUNTIME = runtimeName;
            if (LauncherPreferences.DEFAULT_PREF != null) {
                LauncherPreferences.DEFAULT_PREF.edit().putString("defaultRuntime", runtimeName).apply();
            }
        }
    }

    private static String getRemoteRuntimeVersion(String runtimePath) throws IOException {
        return DownloadUtils.downloadString(DOWNLOAD_URL + runtimePath + "/version");
    }

    private static boolean checkLastUpdateTime(String runtimeName) {
        long lastUpdateTime = MultiRTUtils.readLastUpdateTime(runtimeName);
        long currentTime = System.currentTimeMillis() / 1000L;
        return lastUpdateTime != -1 && currentTime - lastUpdateTime < 259200;
    }

    private static void writeLastUpdateTime(String runtimeName) {
        MultiRTUtils.writeLastUpdateTime(runtimeName, System.currentTimeMillis() / 1000L);
    }

    private static void checkInternalRuntime(AssetManager assetManager, String runtimeName, String runtimePath, int majorVersion) throws RuntimeSelectionException {
        synchronized (sInstallLock) {
            String installedVersion = MultiRTUtils.readInternalRuntimeVersion(runtimeName);
            boolean runtimeValid = installedVersion != null && MultiRTUtils.isRuntimeValid(MultiRTUtils.forceReread(runtimeName));
            if (majorVersion == 8) {
                if (runtimeValid) {
                    maybeSetDefaultRuntime(runtimeName);
                    return;
                }
                unpackJre8Zip(assetManager, runtimeName);
                writeLastUpdateTime(runtimeName);
                return;
            }
            if (runtimeValid && checkLastUpdateTime(runtimeName)) return;
            String remoteVersion;
            try {
                remoteVersion = getRemoteRuntimeVersion(runtimePath);
            } catch (IOException exc) {
                Log.i("NewJreUtil", "Failed to get remote runtime version", exc);
                if (!runtimeValid) {
                    RuntimeSelectionException rse = new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INTERNAL_RUNTIME_MISSING, majorVersion);
                    rse.initCause(exc);
                    throw rse;
                }
                return;
            }
            if (!runtimeValid || !remoteVersion.equals(installedVersion)) {
                unpackRuntime(assetManager, runtimeName, runtimePath, majorVersion, remoteVersion);
            }
            writeLastUpdateTime(runtimeName);
        }
    }

    private static class RuntimeDownloaderVerifier {
        private final Map<String, byte[]> mSignatures;
        private final String mRuntimePath;
        private final byte[] mDownloadBuffer = new byte[8192];
        private final SignatureCheckUtil mSignatureCheckUtil;

        public RuntimeDownloaderVerifier(Map<String, byte[]> signatures, String runtimePath, SignatureCheckUtil signatureCheckUtil) {
            this.mSignatures = signatures;
            this.mRuntimePath = runtimePath;
            this.mSignatureCheckUtil = signatureCheckUtil;
        }

        public boolean downloadAndVerify(String component, File output, int progressString) throws IOException {
            DownloadUtils.downloadFileMonitored(
                    mRuntimePath + component, output, mDownloadBuffer,
                    new DownloaderProgressWrapper(progressString, ProgressLayout.UNPACK_RUNTIME)
            );
            byte[] signature = mSignatures.get(component);
            try (FileInputStream fileInputStream = new FileInputStream(output)) {
                return mSignatureCheckUtil.verify(fileInputStream, signature);
            }
        }
    }

    private static void throwInstallFail(int majorVersion, Throwable cause) throws RuntimeSelectionException {
        RuntimeSelectionException e = new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INSTALLATION_FAILED, majorVersion);
        if (cause != null) e.initCause(cause);
        throw e;
    }

    private static void unpackRuntime(AssetManager assetManager, String runtimeName, String runtimePath, int majorVersion, String versionSignatures) throws RuntimeSelectionException {
        synchronized (sInstallLock) {
            Map<String, byte[]> signatures = SignatureCheckUtil.decodeSignatureBundle(versionSignatures);
            String platformBinFile = "bin-" + archAsString(Tools.DEVICE_ARCHITECTURE) + ".tar.xz";
            if (!signatures.containsKey("universal.tar.xz") || !signatures.containsKey(platformBinFile)) {
                throwInstallFail(majorVersion, new IOException("Signature bundle missing universal.tar.xz or " + platformBinFile));
            }

            File universalCache = null, platformCache = null;
            try {
                if (Tools.DIR_CACHE != null && !Tools.DIR_CACHE.isDirectory()) {
                    Tools.DIR_CACHE.mkdirs();
                }
                SignatureCheckUtil signatureCheckUtil = SignatureCheckUtil.create(assetManager);
                universalCache = File.createTempFile("jre-install-", "-universal", Tools.DIR_CACHE);
                platformCache = File.createTempFile("jre-install-", "-platform", Tools.DIR_CACHE);
                RuntimeDownloaderVerifier verifier = new RuntimeDownloaderVerifier(
                        signatures, DOWNLOAD_URL + runtimePath + "/", signatureCheckUtil);
                if (!verifier.downloadAndVerify("universal.tar.xz", universalCache, R.string.downloading_java_runtime_uni) ||
                        !verifier.downloadAndVerify(platformBinFile, platformCache, R.string.downloading_java_runtime_platform)) {
                    throwInstallFail(majorVersion, new IOException("Runtime archive signature verification failed for " + runtimeName));
                }

                try (FileInputStream universal = new FileInputStream(universalCache);
                     FileInputStream platform = new FileInputStream(platformCache)) {
                    MultiRTUtils.installRuntimeNamedBinpack(universal, platform, runtimeName, versionSignatures);
                    MultiRTUtils.postPrepare(runtimeName);
                    MultiRTUtils.forceReread(runtimeName);
                }
                maybeSetDefaultRuntime(runtimeName);
            } catch (IOException e) {
                throwInstallFail(majorVersion, e);
            } finally {
                ProgressLayout.clearProgress(ProgressLayout.UNPACK_RUNTIME);
                if (universalCache != null && universalCache.isFile()) //noinspection ResultOfMethodCallIgnored
                    universalCache.delete();
                if (platformCache != null && platformCache.isFile()) //noinspection ResultOfMethodCallIgnored
                    platformCache.delete();
            }
        }
    }

    private static void extractZipEntryToFile(ZipFile zipFile, String entryName, File dest, long maxBytes) throws IOException {
        ZipEntry entry = zipFile.getEntry(entryName);
        if (entry == null || entry.isDirectory()) {
            throw new IOException("Missing expected entry in jre8-pojav.zip: " + entryName);
        }
        long declaredSize = entry.getSize();
        if (declaredSize > maxBytes) {
            throw new IOException("Entry exceeds maximum allowed size: " + entryName);
        }
        byte[] buffer = new byte[8192];
        long total = 0;
        try (InputStream in = zipFile.getInputStream(entry);
             FileOutputStream out = new FileOutputStream(dest)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Entry expanded beyond maximum allowed size: " + entryName);
                }
                out.write(buffer, 0, read);
            }
        }
        if (total == 0) {
            throw new IOException("Entry is empty in jre8-pojav.zip: " + entryName);
        }
    }

    private static String readZipEntryText(ZipFile zipFile, String entryName, int maxBytes) throws IOException {
        ZipEntry entry = zipFile.getEntry(entryName);
        if (entry == null || entry.isDirectory()) {
            throw new IOException("Missing expected entry in jre8-pojav.zip: " + entryName);
        }
        byte[] buffer = new byte[512];
        int total = 0;
        try (InputStream in = zipFile.getInputStream(entry);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Version entry exceeds maximum allowed size");
                }
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        }
    }

    private static void unpackJre8Zip(AssetManager assetManager, String runtimeName) throws RuntimeSelectionException {
        synchronized (sInstallLock) {
            String platformBinFile = "bin-" + archAsString(Tools.DEVICE_ARCHITECTURE) + ".tar.xz";
            File zipCache = null, universalCache = null, platformCache = null;
            try {
                if (Tools.DIR_CACHE != null && !Tools.DIR_CACHE.isDirectory()) {
                    Tools.DIR_CACHE.mkdirs();
                }
                zipCache = File.createTempFile("jre8-install-", ".zip", Tools.DIR_CACHE);
                universalCache = File.createTempFile("jre8-install-", "-universal.tar.xz", Tools.DIR_CACHE);
                platformCache = File.createTempFile("jre8-install-", "-platform.tar.xz", Tools.DIR_CACHE);

                DownloadUtils.downloadFileMonitored(
                        JRE8_ZIP_URL,
                        zipCache,
                        new byte[8192],
                        new DownloaderProgressWrapper(R.string.downloading_java_runtime_uni, ProgressLayout.UNPACK_RUNTIME)
                );

                String version;
                try (ZipFile zipFile = new ZipFile(zipCache)) {
                    version = readZipEntryText(zipFile, "version", MAX_JRE8_VERSION_BYTES);
                    extractZipEntryToFile(zipFile, "universal.tar.xz", universalCache, MAX_JRE8_TAR_BYTES);
                    extractZipEntryToFile(zipFile, platformBinFile, platformCache, MAX_JRE8_TAR_BYTES);
                }

                try (FileInputStream universal = new FileInputStream(universalCache);
                     FileInputStream platform = new FileInputStream(platformCache)) {
                    MultiRTUtils.installRuntimeNamedBinpack(universal, platform, runtimeName, version);
                    MultiRTUtils.postPrepare(runtimeName);
                    MultiRTUtils.forceReread(runtimeName);
                }
                maybeSetDefaultRuntime(runtimeName);
            } catch (IOException e) {
                throwInstallFail(8, e);
            } finally {
                ProgressLayout.clearProgress(ProgressLayout.UNPACK_RUNTIME);
                if (zipCache != null && zipCache.isFile()) //noinspection ResultOfMethodCallIgnored
                    zipCache.delete();
                if (universalCache != null && universalCache.isFile()) //noinspection ResultOfMethodCallIgnored
                    universalCache.delete();
                if (platformCache != null && platformCache.isFile()) //noinspection ResultOfMethodCallIgnored
                    platformCache.delete();
            }
        }
    }

    public static boolean ensureInstallerRuntime(AssetManager assetManager, int minJavaVersion) {
        if (LauncherPreferences.isStrippedMode() && minJavaVersion < 21) {
            minJavaVersion = 21;
        }
        ExternalRuntime target;
        if (minJavaVersion <= 17) {
            target = ExternalRuntime.JRE_17;
        } else if (minJavaVersion <= 21) {
            target = ExternalRuntime.JRE_21;
        } else {
            target = ExternalRuntime.JRE_25;
        }
        try {
            checkInternalRuntime(assetManager, target.name, target.path, target.majorVersion);
            return MultiRTUtils.isRuntimeValid(MultiRTUtils.forceReread(target.name));
        } catch (RuntimeSelectionException e) {
            Log.e("NewJreUtil", "Failed to ensure installer runtime for Java " + minJavaVersion, e);
            return false;
        }
    }

    public static void installNewJreIfNeeded(AssetManager assetManager, JVersionList.Version versionInfo) throws IOException, RuntimeSelectionException {
        Instance instance = Instances.loadSelectedInstance();
        String profileRuntime = instance != null ? Tools.getSelectedRuntime(instance) : LauncherPreferences.PREF_DEFAULT_RUNTIME;
        Runtime runtime = (profileRuntime != null && !profileRuntime.isEmpty()) ? MultiRTUtils.read(profileRuntime) : null;
        if (runtime != null && !MultiRTUtils.isRuntimeValid(runtime)) {
            runtime = null;
        }
        List<Runtime> installed = MultiRTUtils.getValidRuntimes();

        JSONObject req = new JSONObject();
        JSONObject plan;
        try {
            JSONArray installedArr = new JSONArray();
            for (Runtime r : installed) {
                JSONObject item = new JSONObject();
                item.put("name", r.name == null ? "" : r.name);
                item.put("javaVersion", r.javaVersion);
                installedArr.put(item);
            }
            req.put("versionId", versionInfo.id == null ? "" : versionInfo.id);
            req.put("inheritsFrom", versionInfo.inheritsFrom == null ? "" : versionInfo.inheritsFrom);
            req.put("hasJavaVersion", versionInfo.javaVersion != null);
            req.put("declaredJavaMajor", versionInfo.javaVersion != null ? versionInfo.javaVersion.majorVersion : 0);
            req.put("declaredComponent", versionInfo.javaVersion != null && versionInfo.javaVersion.component != null ? versionInfo.javaVersion.component : "");
            req.put("profileRuntimeName", runtime != null && runtime.name != null ? runtime.name : "");
            req.put("profileRuntimeMajor", runtime != null ? runtime.javaVersion : 0);
            req.put("installedRuntimes", installedArr);
            req.put("strippedMode", LauncherPreferences.isStrippedMode());
            plan = new JSONObject(RustManifestParser.planJreSelectionJson(req.toString()));
        } catch (Throwable t) {
            throw new IOException("Failed to plan JRE selection", t);
        }

        int inferredMajor = plan.optInt("inferredJavaMajor", 0);
        if (versionInfo.javaVersion == null && inferredMajor > 8) {
            versionInfo.javaVersion = new JVersionList.JavaVersionInfo();
            versionInfo.javaVersion.majorVersion = inferredMajor;
            versionInfo.javaVersion.component = "java-runtime-alpha";
        }

        String action = plan.optString("action", "none");
        if ("none".equals(action)) return;

        int requiredMajor = plan.optInt("requiredMajor", 0);
        if ("fail".equals(action)) {
            throw new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_SELECTION_FAILED, requiredMajor);
        }

        String internalPath = plan.optString("internalPath", "");
        int internalMajor = plan.optInt("internalMajor", 0);
        if (!internalPath.isEmpty()) {
            checkInternalRuntime(assetManager, plan.optString("selectedName", ""), internalPath, internalMajor);
        }

        if ("select".equals(action) && instance != null) {
            instance.selectedRuntime = plan.optString("selectedName", "");
            instance.write();
        }
    }

    public enum ExternalRuntime {
        JRE_8(8, "Internal", "components/jre"),
        JRE_17(17, "Internal-17", "components/jre-new"),
        JRE_21(21, "Internal-21", "components/jre-21"),
        JRE_25(25, "Internal-25", "components/jre-25");

        public final int majorVersion;
        public final String name;
        public final String path;
        public boolean isDownloading = false;

        ExternalRuntime(int majorVersion, String name, String path) {
            this.majorVersion = majorVersion;
            this.name = name;
            this.path = path;
        }

        public void downloadRuntime(AssetManager assetManager) throws RuntimeSelectionException {
            if (this.majorVersion == 8) {
                unpackJre8Zip(assetManager, this.name);
                writeLastUpdateTime(this.name);
                return;
            }
            try {
                String remoteVersion = getRemoteRuntimeVersion(this.path);
                unpackRuntime(assetManager, this.name, this.path, this.majorVersion, remoteVersion);
                writeLastUpdateTime(this.name);
            } catch (IOException e) {
                throwInstallFail(this.majorVersion, e);
            }
        }
    }
}
