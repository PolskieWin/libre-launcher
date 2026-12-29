package org.libre.launcher.game.renderer.impl;

import android.content.Context;
import android.util.Log;

import org.libre.launcher.Tools;
import org.libre.launcher.extra.ExtraConstants;
import org.libre.launcher.extra.ExtraCore;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.game.renderer.GameRenderer;
import org.libre.launcher.game.renderer.RenderSpec;
import org.libre.launcher.game.renderer.addon.GpuAddonManager;
import org.libre.launcher.game.renderer.def.Renderers;
import org.libre.launcher.game.renderer.extra.GLESProvider;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.JREUtils;
import org.libre.launcher.utils.jre.GameRunner;

import java.io.File;
import java.util.Map;

import org.libre.launcher.R;
import git.artdeell.mojoexec.MojoExec;

/**
 * Base GLES RenderSpec. Represents a desktop OpenGL wrapper running on-top of {@link GLESProvider}
 */
public abstract class GLESRenderSpec implements RenderSpec {
    private boolean nsBypass = false;
    private String angleGlesPreloadPath = null;
    private String angleLibrarySearchPath = null;
    protected abstract int glesVersion();
    @Override
    public String librarySearchPath() {
        return angleLibrarySearchPath;
    }
    public void setupEnvironment(Context context, Map<String, String> envMap) {
        GLESProvider provider = GLESProvider.getGlesProvider(context, LauncherPreferences.PREF_USE_ANGLE, LauncherPreferences.PREF_USE_SYSTEM_ANGLE);
        Log.i("GLESRenderSpec", "Using GLESProvider: " + provider.type());
        provider.setEnvironment(envMap);
        this.nsBypass = provider.requiresNamespace();
        this.angleGlesPreloadPath = null;
        this.angleLibrarySearchPath = null;
        if (provider instanceof GLESProvider.ExternalAngleProvider) {
            GLESProvider.ExternalAngleProvider ext = (GLESProvider.ExternalAngleProvider) provider;
            if (ext.isAddonDir()) {
                this.angleGlesPreloadPath = ext.glesPath();
                File dir = ext.libraryDir();
                this.angleLibrarySearchPath = dir != null ? dir.getAbsolutePath() : null;
            }
        }
        if (LauncherPreferences.PREF_DUMP_SHADERS)
            envMap.put("LIBGL_VGPU_DUMP", "1");
        envMap.put("force_glsl_extensions_warn", "true");
        envMap.put("allow_higher_compat_version", "true");
        envMap.put("allow_glsl_extension_directive_midshader", "true");
        // Prevent OptiFine (and other error-reporting stuff in Minecraft) from balooning the log
        envMap.put("LIBGL_NOERROR", "1");
    }
    public boolean setupRenderer() {
        if (!nsBypass && angleGlesPreloadPath != null) {
            try {
                System.load(angleGlesPreloadPath);
            } catch (UnsatisfiedLinkError e) {
                Log.w("GLESRenderSpec", "Failed to preload addon ANGLE GLES library: " + angleGlesPreloadPath, e);
            }
        }
        return MojoExec.prepareEgl(library(), nsBypass, true, glesVersion());
    }

    public static class LTWRenderSpec extends GLESRenderSpec {
        @Override
        public void setupEnvironment(Context context, Map<String, String> envMap) {
            super.setupEnvironment(context, envMap);
            envMap.put("LIBGL_NOERROR", "1");
            envMap.put("LTW_COHERENT_DYNAMIC_STORAGE", "1");
        }
        public boolean compatibleDevice(Context context) {
            return JREUtils.getDetectedVersion() >= 3
                    && Tools.NATIVE_LIB_DIR != null
                    && new File(Tools.NATIVE_LIB_DIR, this.library()).exists();
        }
        public String name() {
            return "OpenLTW";
        }
        public int displayName() {
            return R.string.mcl_setting_renderer_ltw;
        }
        public String tag() {
            return Renderers.LTW_RENDERER;
        }
        public String library() {
            return "libltw.so";
        }
        protected int glesVersion() {
            return 3;
        }
    }

    public static class GL4ESRenderSpec extends GLESRenderSpec {
        public boolean compatibleDevice(Context context) {
            if (LauncherPreferences.isStrippedMode()) return false;
            return Tools.NATIVE_LIB_DIR != null && new File(Tools.NATIVE_LIB_DIR, this.library()).exists();
        }
        public String name() {
            return "GL4ES";
        }
        public int displayName() {
            return R.string.mcl_setting_renderer_gles2_4;
        }
        public String tag() {
            return Renderers.GL4ES_RENDERER;
        }
        public String library() {
            return "libgl4es_114.so";
        }
        protected int glesVersion() {
            return 2;
        }
    }

     public static class MgRenderSpec extends GLESRenderSpec {
       public boolean compatibleDevice(Context context) {
         return JREUtils.getDetectedVersion() >= 3
                 && Tools.NATIVE_LIB_DIR != null
                 && new File(Tools.NATIVE_LIB_DIR, this.library()).exists();
      }
       public String name() {
         return "MobileGlues";
       }

       public int displayName() {
         return R.string.mcl_setting_renderer_mobileglues;
       }

       public void setupEnvironment(Context context, Map<String, String> envMap) {
          envMap.put("MG_DIR_PATH", Tools.DIR_DATA + "/MobileGlues");
          if (!GpuAddonManager.isBundledAngle(context) && GpuAddonManager.isAddonAngle(context)) {
              File angleDir = GpuAddonManager.getAngleAddonDir(context);
              if (angleDir != null) {
                  envMap.put("MG_ANGLE_DIR", angleDir.getAbsolutePath());
              }
          }
          if (org.libre.launcher.GpuRendererPicker.isMaliDevice()) {
              org.libre.launcher.GpuRendererPicker.applyMobileGluesMaliSafety(context);
              envMap.put("LIBGL_NOERROR", "1");
          }
       }

       public String tag() {
         return Renderers.MOBILEGLUES_RENDERER;
       }

       public String library() {
         return "libmobileglues.so";
       }

       protected int glesVersion() {
        return 3;
       }

     }

     public static class SFPEWRenderSpec extends GLESRenderSpec {
       public boolean compatibleDevice(Context context) {
         if (LauncherPreferences.isStrippedMode()) return false;
         return Tools.NATIVE_LIB_DIR != null && new File(Tools.NATIVE_LIB_DIR, this.library()).exists();
       }

       public String name() {
         return "SFPEW";
       }

       public int displayName() {
         return R.string.mcl_setting_renderer_sfpew;
       }

       public void setupEnvironment(Context context, Map<String, String> envMap) {
         // Check if Angelica mod is present
         Instance instance = Instances.loadSelectedInstance();
         File gamedir = instance != null ? instance.getGameDirectory() : null;
         boolean hasAngelica = gamedir != null && GameRunner.hasAngelica(gamedir);

         if (!hasAngelica) {
           // SFPEW wraps MobileGlues for better stability but why not LTW? Idk
           envMap.put("SFPEW_EGL", "libmobileglues.so");
           envMap.put("MG_DIR_PATH", Tools.DIR_DATA + "/MobileGlues");
           if (!GpuAddonManager.isBundledAngle(context) && GpuAddonManager.isAddonAngle(context)) {
               File angleDir = GpuAddonManager.getAngleAddonDir(context);
               if (angleDir != null) {
                   envMap.put("MG_ANGLE_DIR", angleDir.getAbsolutePath());
               }
           }
         }
         // If Angelica is present, don't set SFPEW_EGL (Angelica provides its own FPE)
       }

       public String tag() {
         return Renderers.SFPEW_RENDERER;
       }

       public String library() {
         return "libSimpleFPEWrapper.so";
       }

       protected int glesVersion() {
         return 3;
       }
     }
}
