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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

public class NewJREUtil {
    private static final String DOWNLOAD_URL = "https://mojolauncher.github.io/jre-download/";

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
        String installedVersion = MultiRTUtils.readInternalRuntimeVersion(runtimeName);
        if (installedVersion != null && checkLastUpdateTime(runtimeName)) return;
        String remoteVersion;
        try {
            remoteVersion = getRemoteRuntimeVersion(runtimePath);
        } catch (IOException exc) {
            Log.i("NewJreUtil", "Failed to get remote runtime version", exc);
            if (installedVersion == null) {
                throw new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INTERNAL_RUNTIME_MISSING, majorVersion);
            }
            return;
        }
        if (!remoteVersion.equals(installedVersion)) {
            unpackRuntime(assetManager, runtimeName, runtimePath, majorVersion, remoteVersion);
        }
        writeLastUpdateTime(runtimeName);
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
        Map<String, byte[]> signatures = SignatureCheckUtil.decodeSignatureBundle(versionSignatures);
        String platformBinFile = "bin-" + archAsString(Tools.DEVICE_ARCHITECTURE) + ".tar.xz";
        if (!signatures.containsKey("universal.tar.xz") || !signatures.containsKey(platformBinFile)) {
            throwInstallFail(majorVersion, null);
        }

        File universalCache = null, platformCache = null;
        try {
            SignatureCheckUtil signatureCheckUtil = SignatureCheckUtil.create(assetManager);
            universalCache = File.createTempFile("jre-install-", "-universal", Tools.DIR_CACHE);
            platformCache = File.createTempFile("jre-install-", "-platform", Tools.DIR_CACHE);
            RuntimeDownloaderVerifier verifier = new RuntimeDownloaderVerifier(
                    signatures, DOWNLOAD_URL + runtimePath + "/", signatureCheckUtil);
            if (!verifier.downloadAndVerify("universal.tar.xz", universalCache, R.string.downloading_java_runtime_uni) ||
                    !verifier.downloadAndVerify(platformBinFile, platformCache, R.string.downloading_java_runtime_platform)) {
                throwInstallFail(majorVersion, null);
            }

            try (FileInputStream universal = new FileInputStream(universalCache);
                 FileInputStream platform = new FileInputStream(platformCache)) {
                MultiRTUtils.installRuntimeNamedBinpack(universal, platform, runtimeName, versionSignatures);
                MultiRTUtils.postPrepare(runtimeName);
                MultiRTUtils.forceReread(runtimeName);
            }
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

    public static void installNewJreIfNeeded(AssetManager assetManager, JVersionList.Version versionInfo) throws IOException, RuntimeSelectionException {
        Instance instance = Instances.loadSelectedInstance();
        String profileRuntime = Tools.getSelectedRuntime(instance);
        Runtime runtime = MultiRTUtils.read(profileRuntime);
        List<Runtime> installed = MultiRTUtils.getRuntimes();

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

        if ("select".equals(action)) {
            instance.selectedRuntime = plan.optString("selectedName", "");
            instance.write();
        }
    }

    public enum ExternalRuntime {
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
            try {
                String remoteVersion = getRemoteRuntimeVersion(this.path);
                unpackRuntime(assetManager, this.name, this.path, this.majorVersion, remoteVersion);
            } catch (IOException e) {
                throw new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INSTALLATION_FAILED, this.majorVersion);
            }
        }
    }
}
