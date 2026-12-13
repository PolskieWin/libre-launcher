package git.artdeell.mojo.utils.plugins;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Discovers renderer plugins installed as separate APKs.
 * Compatible with the ZalithLauncher and FCL plugin formats.
 */
public final class PluginManager {
    public static final String RENDERER_TAG_PREFIX = "plugin_";
    private static final String TAG = "PluginManager";
    private static final String LIBREMOBILE_PLUGIN_PACKAGE = "org.libre.mobile.renderer";
    private static final String LIBREMOBILE_OFFICIAL_CERT_SHA256 =
            "0b154207e675133157ce083b325c644b116b465cc4b0c3e801ac301b677d9d97";

    private static List<RendererPlugin> sRendererPlugins;

    private PluginManager() {}

    /**
     * Rescan installed packages for plugins. The result is cached until the next refresh.
     */
    public static synchronized void refresh(Context context) {
        List<RendererPlugin> rendererPlugins = new ArrayList<>();
        PackageManager packageManager = context.getPackageManager();
        List<ResolveInfo> activities = packageManager.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN),
                PackageManager.GET_META_DATA | PackageManager.GET_SHARED_LIBRARY_FILES);
        Set<String> visitedPackages = new HashSet<>();
        for (ResolveInfo resolveInfo : activities) {
            ApplicationInfo info = resolveInfo.activityInfo == null ? null
                    : resolveInfo.activityInfo.applicationInfo;
            if (info == null) continue;
            if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
            if (!visitedPackages.add(info.packageName)) continue;

            Bundle metaData = info.metaData;
            if (metaData == null) metaData = loadMetaData(packageManager, info.packageName);
            if (metaData == null) continue;

            if (metaData.getBoolean("fclPlugin") || metaData.getBoolean("zalithRendererPlugin")) {
                if (LIBREMOBILE_PLUGIN_PACKAGE.equals(info.packageName)
                        && !hasPinnedCertificate(packageManager, info.packageName, LIBREMOBILE_OFFICIAL_CERT_SHA256)) {
                    Log.w(TAG, "Rejected unverified LibreMobile plugin APK: " + info.packageName);
                    continue;
                }
                RendererPlugin plugin = RendererPlugin.parse(context, info, metaData);
                if (plugin != null) rendererPlugins.add(plugin);
            }
        }
        sRendererPlugins = rendererPlugins;
    }

    @SuppressWarnings("deprecation")
    private static boolean hasPinnedCertificate(PackageManager packageManager,
                                                String packageName,
                                                String expectedSha256Hex) {
        try {
            Signature[] signatures;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageInfo pkgInfo = packageManager.getPackageInfo(
                        packageName, PackageManager.GET_SIGNING_CERTIFICATES);
                SigningInfo signingInfo = pkgInfo.signingInfo;
                if (signingInfo == null || signingInfo.hasMultipleSigners()) return false;
                signatures = signingInfo.getApkContentsSigners();
            } else {
                PackageInfo pkgInfo = packageManager.getPackageInfo(
                        packageName, PackageManager.GET_SIGNATURES);
                signatures = pkgInfo.signatures;
            }
            if (signatures == null || signatures.length != 1 || signatures[0] == null) {
                return false;
            }
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(signatures[0].toByteArray());
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return expectedSha256Hex.equalsIgnoreCase(hex.toString());
        } catch (Throwable t) {
            Log.w(TAG, "Failed to verify plugin signature for " + packageName, t);
            return false;
        }
    }

    private static Bundle loadMetaData(PackageManager packageManager, String packageName) {
        try {
            return packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA).metaData;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    public static List<RendererPlugin> getRendererPlugins(Context context) {
        if (sRendererPlugins == null) refresh(context);
        return sRendererPlugins;
    }

    public static RendererPlugin findRendererPlugin(Context context, String packageName) {
        for (RendererPlugin plugin : getRendererPlugins(context)) {
            if (plugin.packageName.equals(packageName)) return plugin;
        }
        return null;
    }
}
