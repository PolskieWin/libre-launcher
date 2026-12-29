package org.libre.launcher.game.renderer.extra;

import static org.libre.launcher.game.renderer.def.GLESConstants.ANGLE_EGL;
import static org.libre.launcher.game.renderer.def.GLESConstants.ANGLE_GLES;
import static org.libre.launcher.game.renderer.def.GLESConstants.ENV_EGL;
import static org.libre.launcher.game.renderer.def.GLESConstants.ENV_GLES;
import static org.libre.launcher.game.renderer.def.GLESConstants.NATIVE_EGL;
import static org.libre.launcher.game.renderer.def.GLESConstants.NATIVE_GLES;

import android.content.Context;

import org.libre.launcher.Architecture;
import org.libre.launcher.Tools;
import org.libre.launcher.game.renderer.addon.GpuAddonManager;
import org.libre.launcher.game.renderer.impl.GLESRenderSpec;
import org.libre.launcher.utils.plugins.LibraryPlugin;

import java.io.File;
import java.util.Map;

/**
 * OpenGL ES driver provider for {@link GLESRenderSpec} based renderers (a.k.a. wrappers on-top of OpenGL ES)
 */
public interface GLESProvider {
    /**
     * Get fitting OpenGL ES provider for the current device
     *
     * @param context     Application context
     * @param preferAngle Whether the ANGLE provider should be selected
     * @return OpenGL ES provider
     */
    static GLESProvider getGlesProvider(Context context, boolean preferAngle, boolean preferSystemAngle) {
        GLESProvider provider;
        if (preferSystemAngle) {
            provider = new GLESProvider.SystemAngleProvider();
            if (provider.supported()) {
                return provider;
            }
            return new NativeGLESProvider();
        }
        if (!preferAngle) return new NativeGLESProvider();
        // External ANGLE takes priority over system ANGLE so we can override it easily
        provider = new GLESProvider.ExternalAngleProvider(context);
        if (provider.supported()) {
            return provider;
        }
        return new NativeGLESProvider();
    }

    /**
     * Name of the provider
     *
     * @return name
     */
    String type();

    /**
     * OpenGL EGL library name or the absolute path to it
     *
     * @return path
     */

    String eglPath();

    /**
     * OpenGL ES driver library name or the absolute path to it
     *
     * @return path
     */
    String glesPath();

    /**
     * {@link File} of the EGL library. You can use this to check if the library exists
     *
     * @return instance of {@link File}
     */
    File egl();

    /**
     * {@link File} of the OpenGL ES library. ou can use this to check if the library exists
     *
     * @return instance of {@link File}
     */
    File gles();

    /**
     * Set environment needed for this OpenGL ES provider
     *
     * @param envMap environment map
     */
    default void setEnvironment(Map<String, String> envMap) {
        envMap.put(ENV_EGL, eglPath());
        envMap.put(ENV_GLES, glesPath());
    }

    /**
     * Check if the current device supports this OpenGL ES provider
     *
     * @return state
     */
    boolean supported();

    /**
     * Check if the current OpenGL ES provider requires to load its libraries in a global/unrestricted namespace to avoid linker issues
     *
     * @return state
     */
    boolean requiresNamespace();

    /**
     * Native OpenGL ES provider. Doesn't do much as the wrappers already use it automatically if no EGL/GLES override was given, but we still implement this
     * for the correctness
     */
    class NativeGLESProvider implements GLESProvider {
        public String type() {
            return "Native OpenGL ES Driver";
        }
        public String eglPath() {
            return NATIVE_EGL;
        }
        public String glesPath() {
            return NATIVE_GLES;
        }
        public File egl() {
            return null;
        }
        public File gles() {
            return null;
        }
        public void setEnvironment(Map<String, String> envMap) {
        }
        public boolean supported() {
            return true; // Native GLES is always present even in a form of ANGLE (hello Samsung)
        }
        public boolean requiresNamespace() {
            return false;
        }
    }

    /**
     * System ANGLE provider. Android 15+ devices often have ANGLE libraries located in their system partition, so we can take advantage of them
     */
    class SystemAngleProvider implements GLESProvider {
        private static final String BASE_PATH = Architecture.is64BitsDevice() ? "/system/lib64/" : "/system/lib/";
        public String type() {
            return "System ANGLE";
        }
        public String eglPath() {
            return egl().getAbsolutePath();
        }
        public String glesPath() {
            return gles().getAbsolutePath();
        }
        public File egl() {
            return new File(BASE_PATH, ANGLE_EGL);
        }
        public File gles() {
            return new File(BASE_PATH, ANGLE_GLES);
        }
        public boolean supported() {
            return egl().exists() && gles().exists();
        }
        public boolean requiresNamespace() {
            return true;
        }
    }

    /**
     * External ANGLE provider. Checks bundled {@code nativeLibraryDir} first, then the downloadable
     * GPU add-on directory, then {@link LibraryPlugin} ({@code ID_ANGLE_PLUGIN}).
     */
    class ExternalAngleProvider implements GLESProvider {
        private final File egl;
        private final File gles;
        private final File libDir;
        private final boolean addonDir;
        private final String sourceLabel;

        public ExternalAngleProvider(Context context) {
            File foundEgl = null;
            File foundGles = null;
            File foundDir = null;
            boolean isAddon = false;
            String label = "External ANGLE";

            String nativeLibDir = null;
            if (context != null && context.getApplicationInfo() != null) {
                nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
            }
            if ((nativeLibDir == null || nativeLibDir.isEmpty()) && Tools.NATIVE_LIB_DIR != null) {
                nativeLibDir = Tools.NATIVE_LIB_DIR;
            }
            if (nativeLibDir != null && !nativeLibDir.isEmpty()) {
                File dir = new File(nativeLibDir);
                File candidateEgl = new File(dir, ANGLE_EGL);
                File candidateGles = new File(dir, ANGLE_GLES);
                if (isReadableFile(candidateEgl) && isReadableFile(candidateGles)) {
                    foundEgl = candidateEgl;
                    foundGles = candidateGles;
                    foundDir = dir;
                    label = "External ANGLE";
                }
            }

            if (foundEgl == null) {
                File addon = GpuAddonManager.getAngleAddonDir(context);
                if (addon != null) {
                    File candidateEgl = new File(addon, ANGLE_EGL);
                    File candidateGles = new File(addon, ANGLE_GLES);
                    if (isReadableFile(candidateEgl) && isReadableFile(candidateGles)) {
                        foundEgl = candidateEgl;
                        foundGles = candidateGles;
                        foundDir = addon;
                        isAddon = true;
                        label = "External ANGLE (Add-on)";
                    }
                }
            }

            if (foundEgl == null && context != null) {
                LibraryPlugin plugin = LibraryPlugin.discoverPlugin(context, LibraryPlugin.ID_ANGLE_PLUGIN);
                if (plugin != null && plugin.getLibraryPath() != null) {
                    File dir = new File(plugin.getLibraryPath());
                    File candidateEgl = new File(dir, ANGLE_EGL);
                    File candidateGles = new File(dir, ANGLE_GLES);
                    if (isReadableFile(candidateEgl) && isReadableFile(candidateGles)) {
                        foundEgl = candidateEgl;
                        foundGles = candidateGles;
                        foundDir = dir;
                        label = "External ANGLE (Plugin)";
                    }
                }
            }

            this.egl = foundEgl;
            this.gles = foundGles;
            this.libDir = foundDir;
            this.addonDir = isAddon;
            this.sourceLabel = label;
        }

        private static boolean isReadableFile(File file) {
            return file != null && file.isFile() && file.canRead();
        }

        public boolean isAddonDir() {
            return addonDir;
        }

        public File libraryDir() {
            return libDir;
        }

        public String type() {
            return sourceLabel;
        }
        public String eglPath() {
            return egl != null ? egl.getAbsolutePath() : null;
        }
        public String glesPath() {
            return gles != null ? gles.getAbsolutePath() : null;
        }
        public File egl() {
            return egl;
        }
        public File gles() {
            return gles;
        }
        public boolean supported() {
            return isReadableFile(egl) && isReadableFile(gles);
        }
        public boolean requiresNamespace() {
            return false;
        }
    }
    // One might add other OpenGLES providers (such as Mesa and/or bundled ANGLE), but this is not something we want right now
}
