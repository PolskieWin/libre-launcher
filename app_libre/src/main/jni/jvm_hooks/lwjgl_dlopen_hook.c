//
// Created by maks on 06.01.2025.
//

#define _GNU_SOURCE
#include "jvm_hooks.h"

#include <android/api-level.h>

#include <dlfcn.h>
#include <string.h>
#include <strings.h>
#include <stdlib.h>
#include <stdio.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdatomic.h>
#include <vulkan/vulkan.h>

#define TAG __FILE_NAME__
#include <log.h>

#include <mojoexec.h>

extern const void* libre_glGetString(unsigned int name);
extern void libre_glEnable(unsigned int cap);
extern void libre_glDisable(unsigned int cap);
extern void libre_glTexImage1D(unsigned int target, int level, int internalformat, int width, int border, unsigned int format, unsigned int type, const void* pixels);
extern void libre_glTexImage2D(unsigned int target, int level, int internalformat, int width, int height, int border, unsigned int format, unsigned int type, const void* pixels);
extern void libre_glTexImage3D(unsigned int target, int level, int internalformat, int width, int height, int depth, int border, unsigned int format, unsigned int type, const void* pixels);
extern void libre_glGetTexLevelParameteriv(unsigned int target, int level, unsigned int pname, int* params);
extern void libre_glGetTexLevelParameterfv(unsigned int target, int level, unsigned int pname, float* params);
extern void libre_glBindFramebuffer(unsigned int target, unsigned int framebuffer);
extern void libre_glDeleteFramebuffers(int n, const unsigned int* framebuffers);
extern void libre_glPopAttrib(void);
extern void libre_glViewport(int x, int y, int width, int height);
extern bool libre_gl_backend_is_active(void);
extern void libre_fsr1_postprocess_before_swap(void* dpy, void* surf);
extern void libre_tbdr_invalidate_if_default_fbo(void);
extern void* libre_eglGetProcAddress(const char *procname);
extern unsigned int libre_eglMakeCurrent(void* dpy, void* draw, void* read, void* ctx);
extern void libre_on_present_swap(void);
extern void libre_swap_scope_enter(void);
extern void libre_swap_scope_exit(void);
extern void libre_adpf_report_swap(void);
extern void libre_audio_hook_install(void);
extern unsigned int eglSwapBuffers(void* dpy, void* surf);

typedef void (*pfn_glfwSwapBuffers_t)(void* window);
typedef void (*pfn_glfwSwapInterval_t)(int interval);
typedef void (*pfn_glfwGetWindowSize_t)(void* window, int* width, int* height);
typedef bool (*pfn_SDL_GL_SwapWindow_t)(void* window);
typedef void* (*pfn_glfwGetProcAddress_t)(const char* procname);
typedef void* (*pfn_SDL_GL_GetProcAddress_t)(const char* procname);
typedef PFN_vkVoidFunction (*pfn_glfwGetInstanceProcAddress_t)(VkInstance instance, const char* procname);
typedef void* (*pfn_SDL_Vulkan_GetVkGetInstanceProcAddr_t)(void);

static pfn_glfwSwapBuffers_t s_orig_glfwSwapBuffers = NULL;
static pfn_glfwSwapInterval_t s_orig_glfwSwapInterval = NULL;
static pfn_glfwGetWindowSize_t s_orig_glfwGetWindowSize = NULL;
static _Atomic int s_last_glfw_win_w = 0;
static _Atomic int s_last_glfw_win_h = 0;
static pfn_SDL_GL_SwapWindow_t s_orig_SDL_GL_SwapWindow = NULL;
static pfn_glfwGetProcAddress_t s_orig_glfwGetProcAddress = NULL;
static pfn_SDL_GL_GetProcAddress_t s_orig_SDL_GL_GetProcAddress = NULL;
static pfn_glfwGetInstanceProcAddress_t s_orig_glfwGetInstanceProcAddress = NULL;
static pfn_SDL_Vulkan_GetVkGetInstanceProcAddr_t s_orig_SDL_Vulkan_GetVkGetInstanceProcAddr = NULL;

static _Atomic int s_lm_env_cached = 0; // 0 = unknown, 1 = active

static bool is_libremobile_env_active(void) {
    if (atomic_load_explicit(&s_lm_env_cached, memory_order_acquire) == 1) {
        return true;
    }
    const char* lm = getenv("LIBRE_MOBILE_ACTIVE");
    if (lm != NULL && (strcmp(lm, "1") == 0 || strcasecmp(lm, "true") == 0)) {
        atomic_store_explicit(&s_lm_env_cached, 1, memory_order_release);
        return true;
    }
    return false;
}

static bool is_libregl_cached_proc_name(const char* procname) {
    return strcmp(procname, "glUseProgram") == 0 ||
           strcmp(procname, "glBindVertexArray") == 0 ||
           strcmp(procname, "glBindBuffer") == 0 ||
           strcmp(procname, "glActiveTexture") == 0 ||
           strcmp(procname, "glBindTexture") == 0 ||
           strcmp(procname, "glBindSampler") == 0 ||
           strcmp(procname, "glDepthMask") == 0 ||
           strcmp(procname, "glColorMask") == 0 ||
           strcmp(procname, "glDepthFunc") == 0 ||
           strcmp(procname, "glCullFace") == 0 ||
           strcmp(procname, "glFrontFace") == 0 ||
           strcmp(procname, "glBlendFunc") == 0 ||
           strcmp(procname, "glBlendFuncSeparate") == 0 ||
           strcmp(procname, "glBlendEquation") == 0 ||
           strcmp(procname, "glBlendEquationSeparate") == 0 ||
           strcmp(procname, "glScissor") == 0 ||
           strcmp(procname, "glEnablei") == 0 ||
           strcmp(procname, "glDisablei") == 0 ||
           strcmp(procname, "glDeleteProgram") == 0 ||
           strcmp(procname, "glDeleteVertexArrays") == 0 ||
           strcmp(procname, "glDeleteBuffers") == 0 ||
           strcmp(procname, "glDeleteTextures") == 0 ||
           strcmp(procname, "glDeleteSamplers") == 0 ||
           strcmp(procname, "glFinish") == 0 ||
           strcmp(procname, "glPolygonOffset") == 0;
}

static void* libre_intercept_gl_proc(const char* procname) {
    if (procname == NULL || !is_libremobile_env_active()) return NULL;
    if (strcmp(procname, "glGetString") == 0) {
        return (void*)libre_glGetString;
    }
    if (strcmp(procname, "eglGetProcAddress") == 0 ||
        strcmp(procname, "glXGetProcAddress") == 0 ||
        strcmp(procname, "glXGetProcAddressARB") == 0) {
        return (void*)libre_eglGetProcAddress;
    }
    if (strcmp(procname, "eglSwapBuffers") == 0) {
        return (void*)eglSwapBuffers;
    }
    if (strcmp(procname, "glEnable") == 0) {
        return (void*)libre_glEnable;
    }
    if (strcmp(procname, "glDisable") == 0) {
        return (void*)libre_glDisable;
    }
    if (strcmp(procname, "glTexImage1D") == 0) {
        return (void*)libre_glTexImage1D;
    }
    if (strcmp(procname, "glTexImage2D") == 0) {
        return (void*)libre_glTexImage2D;
    }
    if (strcmp(procname, "glTexImage3D") == 0) {
        return (void*)libre_glTexImage3D;
    }
    if (strcmp(procname, "glGetTexLevelParameteriv") == 0) {
        return (void*)libre_glGetTexLevelParameteriv;
    }
    if (strcmp(procname, "glGetTexLevelParameterfv") == 0) {
        return (void*)libre_glGetTexLevelParameterfv;
    }
    if (strcmp(procname, "glBindFramebuffer") == 0) {
        return (void*)libre_glBindFramebuffer;
    }
    if (strcmp(procname, "glDeleteFramebuffers") == 0 ||
        strcmp(procname, "glDeleteFramebuffersEXT") == 0) {
        return (void*)libre_glDeleteFramebuffers;
    }
    if (strcmp(procname, "glPopAttrib") == 0) {
        return (void*)libre_glPopAttrib;
    }
    if (strcmp(procname, "glViewport") == 0) {
        return (void*)libre_glViewport;
    }
    if (strcmp(procname, "eglMakeCurrent") == 0) {
        return (void*)libre_eglMakeCurrent;
    }
    if (libre_gl_backend_is_active() && is_libregl_cached_proc_name(procname)) {
        return libre_eglGetProcAddress(procname);
    }
    if (strcmp(procname, "glDispatchCompute") == 0 ||
        strcmp(procname, "glBlitFramebuffer") == 0 ||
        strcmp(procname, "glLineWidth") == 0 ||
        strcmp(procname, "glPolygonOffset") == 0 ||
        strcmp(procname, "glShaderSource") == 0 ||
        strcmp(procname, "glFinish") == 0) {
        return libre_eglGetProcAddress(procname);
    }
    if (strcmp(procname, "glMultiDrawElements") == 0 ||
        strcmp(procname, "glMultiDrawArrays") == 0 ||
        strcmp(procname, "glMultiDrawElementsBaseVertex") == 0 ||
        strcmp(procname, "glMultiDrawElementsIndirect") == 0 ||
        strcmp(procname, "glMultiDrawArraysIndirect") == 0) {
        const char* disable_md = getenv("LIBREMOBILE_DISABLE_MULTIDRAW");
        if (disable_md && (strcmp(disable_md, "1") == 0 || strcasecmp(disable_md, "true") == 0)) {
            return libre_eglGetProcAddress(procname);
        }
    }
    return NULL;
}

static void* libre_glfwGetProcAddress(const char* procname) {
    void* hooked = libre_intercept_gl_proc(procname);
    if (hooked != NULL) return hooked;
    return s_orig_glfwGetProcAddress ? s_orig_glfwGetProcAddress(procname) : NULL;
}

static void* libre_SDL_GL_GetProcAddress(const char* procname) {
    void* hooked = libre_intercept_gl_proc(procname);
    if (hooked != NULL) return hooked;
    return s_orig_SDL_GL_GetProcAddress ? s_orig_SDL_GL_GetProcAddress(procname) : NULL;
}

static void libre_glfwGetWindowSize(void* window, int* width, int* height) {
    if (s_orig_glfwGetWindowSize) {
        s_orig_glfwGetWindowSize(window, width, height);
        if (width && height && *width > 0 && *height > 0) {
            atomic_store_explicit(&s_last_glfw_win_w, *width, memory_order_relaxed);
            atomic_store_explicit(&s_last_glfw_win_h, *height, memory_order_relaxed);
        }
    }
}

static void libre_glfwSwapBuffers(void* window) {
    if (is_libremobile_env_active()) {
        libre_fsr1_postprocess_before_swap(NULL, NULL);
        libre_tbdr_invalidate_if_default_fbo();
    }
    libre_swap_scope_enter();
    if (s_orig_glfwSwapBuffers) {
        s_orig_glfwSwapBuffers(window);
    }
    libre_swap_scope_exit();
    // Refresh cached GLFW window size after swap so EGLSurface recreation inside
    // swapBuffersEGL is immediately visible to touch mapping on the next frame.
    if (window != NULL) {
        if (!s_orig_glfwGetWindowSize) {
            void* sym = dlsym(RTLD_DEFAULT, "glfwGetWindowSize");
            if (sym && (pfn_glfwGetWindowSize_t)sym != libre_glfwGetWindowSize) {
                s_orig_glfwGetWindowSize = (pfn_glfwGetWindowSize_t)sym;
            }
        }
        if (s_orig_glfwGetWindowSize) {
            int gw = 0, gh = 0;
            s_orig_glfwGetWindowSize(window, &gw, &gh);
            if (gw > 0 && gh > 0) {
                atomic_store_explicit(&s_last_glfw_win_w, gw, memory_order_relaxed);
                atomic_store_explicit(&s_last_glfw_win_h, gh, memory_order_relaxed);
            }
        }
    }
    libre_on_present_swap();
    libre_adpf_report_swap();
}

static void libre_glfwSwapInterval(int interval) {
    const char* uncapped = getenv("LIBRE_UNCAPPED_FPS");
    const char* force_vsync = getenv("FORCE_VSYNC");
    bool vsync_forced = force_vsync && (strcmp(force_vsync, "1") == 0 || strcmp(force_vsync, "true") == 0);
    if (!vsync_forced && uncapped && (strcmp(uncapped, "1") == 0 || strcmp(uncapped, "true") == 0)) {
        interval = 0;
    }
    if (s_orig_glfwSwapInterval) {
        s_orig_glfwSwapInterval(interval);
    }
}

static bool libre_SDL_GL_SwapWindow(void* window) {
    if (is_libremobile_env_active()) {
        libre_fsr1_postprocess_before_swap(NULL, NULL);
        libre_tbdr_invalidate_if_default_fbo();
    }
    libre_swap_scope_enter();
    bool ok = false;
    if (s_orig_SDL_GL_SwapWindow) {
        ok = s_orig_SDL_GL_SwapWindow(window);
    }
    libre_swap_scope_exit();
    libre_on_present_swap();
    libre_adpf_report_swap();
    return ok;
}

static void* s_shaderc_handle = NULL;
static void* s_spvc_handle = NULL;
static void* s_vulkan_handle = NULL;

const char* mojo_get_native_lib_dir(void) {
    const char* nativeLibDir = getenv("POJAV_NATIVE_LIB_DIR");
    if(nativeLibDir != NULL && nativeLibDir[0] != '\0') {
        return nativeLibDir;
    }
    if(mojoexec_native_dir != NULL && mojoexec_native_dir[0] != '\0') {
        return mojoexec_native_dir;
    }
    return NULL;
}

static void* mojo_try_dlopen(const char* path, int mode) {
    if(path == NULL || path[0] == '\0') return NULL;
    void* h = dlopen(path, mode);
    if(h == NULL) {
        h = mojoexec_dlopen(path, mode);
    }
    return h;
}

static void* mojo_load_shaderc(int mode) {
    if(s_shaderc_handle != NULL) return s_shaderc_handle;
    const char* nativeLibDir = mojo_get_native_lib_dir();
    char pathBuf[512];
    void* handle = NULL;

    if(nativeLibDir != NULL && nativeLibDir[0] != '\0') {
        snprintf(pathBuf, sizeof(pathBuf), "%s/libshaderc.so", nativeLibDir);
        handle = mojo_try_dlopen(pathBuf, mode | RTLD_GLOBAL);
    }
    if(handle == NULL) {
        handle = mojo_try_dlopen("libshaderc.so", mode | RTLD_GLOBAL);
    }
    if(handle != NULL) {
        s_shaderc_handle = handle;
    }
    return handle;
}

static void* mojo_load_spvc(int mode) {
    if(s_spvc_handle != NULL) return s_spvc_handle;
    const char* nativeLibDir = mojo_get_native_lib_dir();
    char pathBuf[512];
    void* handle = NULL;

    if(nativeLibDir != NULL && nativeLibDir[0] != '\0') {
        snprintf(pathBuf, sizeof(pathBuf), "%s/libspirv-cross-c-shared.so", nativeLibDir);
        handle = mojo_try_dlopen(pathBuf, mode | RTLD_GLOBAL);
        if(handle == NULL) {
            snprintf(pathBuf, sizeof(pathBuf), "%s/libspvc.so", nativeLibDir);
            handle = mojo_try_dlopen(pathBuf, mode | RTLD_GLOBAL);
        }
    }
    if(handle == NULL) {
        handle = mojo_try_dlopen("libspirv-cross-c-shared.so", mode | RTLD_GLOBAL);
        if(handle == NULL) {
            handle = mojo_try_dlopen("libspvc.so", mode | RTLD_GLOBAL);
        }
    }
    if(handle != NULL) {
        s_spvc_handle = handle;
    }
    return handle;
}

/**
 * Basically a verbatim implementation of ndlopen(), found at
 * https://github.com/PojavLauncherTeam/lwjgl3/blob/3.3.1/modules/lwjgl/core/src/generated/c/linux/org_lwjgl_system_linux_DynamicLinkLoader.c#L11
 * with robust active-namespace loading for shaderc and spvc.
 */
static jlong ndlopen_bugfix(__attribute__((unused)) JNIEnv *env,
                     __attribute__((unused)) jclass class,
                     jlong filename_ptr,
                     jint jmode) {
    const char* filename = (const char*) filename_ptr;
    if(filename == NULL) return 0;

    // Override vulkan loading only when a compatible custom driver was explicitly configured.
    // On non-Adreno GPUs (e.g. Mali/Immortalis) or default builtin mode, load system libvulkan.so.
    if(strstr(filename, "libvulkan.so") != NULL || strcmp(filename, "vulkan") == 0) {
        const char* customVk = getenv("LIBRE_CUSTOM_VULKAN_DRIVER");
        bool usedCustom = false;
        void* vkHandle = NULL;
        if (customVk != NULL && customVk[0] != '\0') {
            vkHandle = mojoexec_acq_vulkan_handle();
            if (vkHandle != NULL) {
                usedCustom = true;
            } else {
                const char* err = dlerror();
                LOGW("LWJGL linkerhook: custom Vulkan driver '%s' returned NULL (%s); falling back to system libvulkan.so",
                     customVk, err ? err : "unknown");
                printf("LWJGL linkerhook: custom Vulkan driver '%s' returned NULL (%s); falling back to system libvulkan.so\n",
                       customVk, err ? err : "unknown");
            }
        }
        if (vkHandle == NULL) {
#if defined(__LP64__)
            const char* sysVkPath = "/system/lib64/libvulkan.so";
#else
            const char* sysVkPath = "/system/lib/libvulkan.so";
#endif
            vkHandle = dlopen(sysVkPath, RTLD_NOW | RTLD_LOCAL);
            if (vkHandle == NULL) {
                const char* err1 = dlerror();
                vkHandle = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
                if (vkHandle == NULL) {
                    const char* err2 = dlerror();
                    LOGE("LWJGL linkerhook: failed to load system Vulkan (%s: %s; libvulkan.so: %s)",
                         sysVkPath, err1 ? err1 : "unknown", err2 ? err2 : "unknown");
                    printf("LWJGL linkerhook: failed to load system Vulkan (%s: %s; libvulkan.so: %s)\n",
                           sysVkPath, err1 ? err1 : "unknown", err2 ? err2 : "unknown");
                    return 0;
                }
            }
        }
        s_vulkan_handle = vkHandle;
        const char* resolvedPath = "unknown";
        Dl_info dli;
        void* gipaSym = dlsym(vkHandle, "vkGetInstanceProcAddr");
        if (gipaSym != NULL && dladdr(gipaSym, &dli) != 0 && dli.dli_fname != NULL) {
            resolvedPath = dli.dli_fname;
        }
        LOGI("LWJGL linkerhook: Vulkan request='%s' custom=%d resolved='%s' handle=%p",
             filename, usedCustom ? 1 : 0, resolvedPath, vkHandle);
        printf("LWJGL linkerhook: Vulkan request='%s' custom=%d resolved='%s' handle=%p\n",
               filename, usedCustom ? 1 : 0, resolvedPath, vkHandle);
        return (jlong) vkHandle;
    }
    // Load renderer using egl_acquire
    if(strstr(filename, "libGLMojo.so") != NULL) {
        printf("LWJGL linkerhook: replacing OpenGL with renderspec driver\n");
        return (jlong) mojoexec_acq_egl_handle();
    }

    int mode = (int)jmode;
    const char* baseName = strrchr(filename, '/');
    baseName = baseName ? baseName + 1 : filename;

    // Handle shaderc: open in active linker namespace and cache handle
    if(strstr(baseName, "shaderc") != NULL) {
        void* handle = mojo_try_dlopen(filename, mode | RTLD_GLOBAL);
        if(handle == NULL) {
            handle = mojo_load_shaderc(mode);
        } else {
            s_shaderc_handle = handle;
        }
        if(handle != NULL) {
            printf("LWJGL linkerhook: resolved shaderc handle %p for %s\n", handle, filename);
            return (jlong) handle;
        }
        printf("LWJGL linkerhook: failed to load shaderc for %s: %s\n", filename, dlerror());
        return 0;
    }

    // Handle spvc: open in active linker namespace and cache handle
    if(strstr(baseName, "spvc") != NULL || strstr(baseName, "spirv-cross") != NULL) {
        void* handle = mojo_try_dlopen(filename, mode | RTLD_GLOBAL);
        if(handle == NULL) {
            handle = mojo_load_spvc(mode);
        } else {
            s_spvc_handle = handle;
        }
        if(handle != NULL) {
            printf("LWJGL linkerhook: resolved spvc handle %p for %s\n", handle, filename);
            return (jlong) handle;
        }
        printf("LWJGL linkerhook: failed to load spvc for %s: %s\n", filename, dlerror());
        return 0;
    }

    void* handle = mojo_try_dlopen(filename, mode);
    if(handle == NULL) {
        char pathBuf[512];
        const char* nativeLibDir = mojo_get_native_lib_dir();
        if(nativeLibDir != NULL && nativeLibDir[0] != '\0') {
            // 1. Direct match with basename in nativeLibDir
            snprintf(pathBuf, sizeof(pathBuf), "%s/%s", nativeLibDir, baseName);
            handle = mojo_try_dlopen(pathBuf, mode);

            // 2. Try prefixing "lib" and/or suffixing ".so" if missing
            if(handle == NULL) {
                if(strncmp(baseName, "lib", 3) != 0) {
                    snprintf(pathBuf, sizeof(pathBuf), "%s/lib%s.so", nativeLibDir, baseName);
                    handle = mojo_try_dlopen(pathBuf, mode);
                } else if(strstr(baseName, ".so") == NULL) {
                    snprintf(pathBuf, sizeof(pathBuf), "%s/%s.so", nativeLibDir, baseName);
                    handle = mojo_try_dlopen(pathBuf, mode);
                }
            }

            // 3. Known aliases for other libraries (SDL)
            if(handle == NULL && (strstr(baseName, "SDL") != NULL || strstr(baseName, "sdl") != NULL)) {
                snprintf(pathBuf, sizeof(pathBuf), "%s/libSDL3.so", nativeLibDir);
                handle = mojo_try_dlopen(pathBuf, mode);
            }
        }

        // 4. Global process fallback for other bootstrap libraries (excluding shaderc, spvc, and vma)
        if(handle == NULL) {
            if(strstr(baseName, "SDL") != NULL || strstr(baseName, "sdl") != NULL) {
                handle = dlopen(NULL, RTLD_NOW);
                if(handle != NULL) {
                    printf("LWJGL linkerhook: fell back to global handle for %s\n", filename);
                }
            }
        }
        if(handle != NULL) {
            printf("LWJGL linkerhook: resolved %s from nativeLibDir (%s)\n", filename, pathBuf);
        } else {
            printf("LWJGL linkerhook: dlopen failed for %s: %s\n", filename, dlerror());
        }
    }
    if(handle != NULL && (strstr(filename, "openal") != NULL || strstr(filename, "OpenAL") != NULL)) {
        libre_audio_hook_install();
    }
    return (jlong) handle;
}

/**
 * Hook ndlsym to intercept glGetString and eglGetProcAddress, ensuring
 * Libre Mobile is identified cleanly in the Minecraft F3 debug overlay,
 * and ensuring shaderc and spvc symbols always resolve cleanly.
 */

// Vulkan F3 driverInfo trimmer + LibreMobile physical device branding hook
typedef struct {
    int32_t sType;
    void* pNext;
} LibreVkBaseOutStructure;

typedef struct {
    int32_t sType;
    void* pNext;
    uint32_t driverID;
    char driverName[256];
    char driverInfo[256];
    uint8_t conformanceVersion[4];
} LibreVkPhysicalDeviceDriverProperties;

static const char* const kLibreVulkanBrandingPrefix = "LibreMobile-4.30 | ";

static PFN_vkGetInstanceProcAddr s_orig_vkGetInstanceProcAddr = NULL;
static PFN_vkGetDeviceProcAddr s_orig_vkGetDeviceProcAddr = NULL;
static PFN_vkQueuePresentKHR s_orig_vkQueuePresentKHR = NULL;
static PFN_vkGetPhysicalDeviceProperties s_orig_vkGetPhysicalDeviceProperties = NULL;
static PFN_vkGetPhysicalDeviceProperties2 s_orig_vkGetPhysicalDeviceProperties2 = NULL;
static PFN_vkGetPhysicalDeviceProperties2 s_orig_vkGetPhysicalDeviceProperties2KHR = NULL;
static PFN_vkEnumeratePhysicalDevices s_orig_vkEnumeratePhysicalDevices = NULL;

static VKAPI_ATTR VkResult VKAPI_CALL libre_vkEnumeratePhysicalDevices(
        VkInstance instance,
        uint32_t* pPhysicalDeviceCount,
        VkPhysicalDevice* pPhysicalDevices) {
    if (!s_orig_vkEnumeratePhysicalDevices) {
        LOGE("vkEnumeratePhysicalDevices: original symbol is NULL");
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    VkResult res = s_orig_vkEnumeratePhysicalDevices(instance, pPhysicalDeviceCount, pPhysicalDevices);
    uint32_t count = pPhysicalDeviceCount ? *pPhysicalDeviceCount : 0;
    LOGI("vkEnumeratePhysicalDevices(list=%d) -> VkResult=%d count=%u",
         pPhysicalDevices != NULL ? 1 : 0, (int)res, count);
    printf("LWJGL vkdiag: vkEnumeratePhysicalDevices(list=%d) -> VkResult=%d count=%u\n",
           pPhysicalDevices != NULL ? 1 : 0, (int)res, count);
    if ((res == VK_SUCCESS || res == VK_INCOMPLETE) && pPhysicalDevices != NULL && count > 0) {
        PFN_vkGetPhysicalDeviceProperties fnProps = s_orig_vkGetPhysicalDeviceProperties;
        if (!fnProps && s_orig_vkGetInstanceProcAddr) {
            fnProps = (PFN_vkGetPhysicalDeviceProperties)s_orig_vkGetInstanceProcAddr(
                instance, "vkGetPhysicalDeviceProperties");
        }
        if (!fnProps && s_vulkan_handle) {
            fnProps = (PFN_vkGetPhysicalDeviceProperties)dlsym(
                s_vulkan_handle, "vkGetPhysicalDeviceProperties");
        }
        PFN_vkGetPhysicalDeviceQueueFamilyProperties fnQueues = NULL;
        if (s_orig_vkGetInstanceProcAddr) {
            fnQueues = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)s_orig_vkGetInstanceProcAddr(
                instance, "vkGetPhysicalDeviceQueueFamilyProperties");
        }
        if (!fnQueues && s_vulkan_handle) {
            fnQueues = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)dlsym(
                s_vulkan_handle, "vkGetPhysicalDeviceQueueFamilyProperties");
        }
        uint32_t inspect = count > 8 ? 8 : count;
        for (uint32_t i = 0; i < inspect; i++) {
            VkPhysicalDeviceProperties props;
            memset(&props, 0, sizeof(props));
            if (fnProps) fnProps(pPhysicalDevices[i], &props);
            uint32_t qCount = 0;
            uint32_t qFlagsOr = 0;
            if (fnQueues) {
                fnQueues(pPhysicalDevices[i], &qCount, NULL);
                if (qCount > 0) {
                    uint32_t cap = qCount > 16 ? 16 : qCount;
                    VkQueueFamilyProperties qProps[16];
                    fnQueues(pPhysicalDevices[i], &cap, qProps);
                    for (uint32_t q = 0; q < cap; q++) {
                        qFlagsOr |= qProps[q].queueFlags;
                    }
                }
            }
            LOGI("  GPU[%u]: name='%s' type=%u api=%u.%u.%u vendor=0x%04x device=0x%04x queues=%u queueFlags=0x%x",
                 i, props.deviceName, (unsigned)props.deviceType,
                 VK_VERSION_MAJOR(props.apiVersion), VK_VERSION_MINOR(props.apiVersion),
                 VK_VERSION_PATCH(props.apiVersion), props.vendorID, props.deviceID,
                 qCount, qFlagsOr);
            printf("LWJGL vkdiag: GPU[%u]: name='%s' type=%u api=%u.%u.%u vendor=0x%04x device=0x%04x queues=%u queueFlags=0x%x\n",
                   i, props.deviceName, (unsigned)props.deviceType,
                   VK_VERSION_MAJOR(props.apiVersion), VK_VERSION_MINOR(props.apiVersion),
                   VK_VERSION_PATCH(props.apiVersion), props.vendorID, props.deviceID,
                   qCount, qFlagsOr);
        }
    }
    return res;
}

static VKAPI_ATTR VkResult VKAPI_CALL libre_vkQueuePresentKHR(
        VkQueue queue,
        const VkPresentInfoKHR* pPresentInfo) {
    VkResult res = s_orig_vkQueuePresentKHR
            ? s_orig_vkQueuePresentKHR(queue, pPresentInfo)
            : VK_ERROR_INITIALIZATION_FAILED;
    if (res == VK_SUCCESS || res == VK_SUBOPTIMAL_KHR) {
        libre_on_present_swap();
        libre_adpf_report_swap();
    }
    return res;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL libre_vkGetDeviceProcAddr(
        VkDevice device,
        const char* pName) {
    if (!s_orig_vkGetDeviceProcAddr || !pName) return NULL;
    PFN_vkVoidFunction sym = s_orig_vkGetDeviceProcAddr(device, pName);
    if (!sym) return NULL;
    if (strcmp(pName, "vkQueuePresentKHR") == 0) {
        if ((PFN_vkQueuePresentKHR)sym != libre_vkQueuePresentKHR) {
            s_orig_vkQueuePresentKHR = (PFN_vkQueuePresentKHR)sym;
        }
        return (PFN_vkVoidFunction)libre_vkQueuePresentKHR;
    }
    return sym;
}

static void libre_apply_vk_branding(VkPhysicalDeviceProperties* pProperties) {
    if (pProperties == NULL || !is_libremobile_env_active()) return;
    size_t prefixLen = strlen(kLibreVulkanBrandingPrefix);
    if (strncmp(pProperties->deviceName, kLibreVulkanBrandingPrefix, prefixLen) == 0) return;

    char originalName[VK_MAX_PHYSICAL_DEVICE_NAME_SIZE];
    strncpy(originalName, pProperties->deviceName, VK_MAX_PHYSICAL_DEVICE_NAME_SIZE - 1);
    originalName[VK_MAX_PHYSICAL_DEVICE_NAME_SIZE - 1] = '\0';
    snprintf(pProperties->deviceName, VK_MAX_PHYSICAL_DEVICE_NAME_SIZE, "%s%s",
             kLibreVulkanBrandingPrefix, originalName);
}

static void libre_trim_vk_driver_props(VkPhysicalDeviceProperties2* pProperties2) {
    if (pProperties2 == NULL) return;
    LibreVkBaseOutStructure* cur = (LibreVkBaseOutStructure*)pProperties2->pNext;
    while (cur != NULL) {
        // VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES = 1000196001
        if (cur->sType == 1000196001) {
            LibreVkPhysicalDeviceDriverProperties* dp = (LibreVkPhysicalDeviceDriverProperties*)cur;
            dp->driverInfo[0] = '\0';
        }
        cur = cur->pNext;
    }
}

static VKAPI_ATTR void VKAPI_CALL libre_vkGetPhysicalDeviceProperties(
        VkPhysicalDevice physicalDevice,
        VkPhysicalDeviceProperties* pProperties) {
    if (s_orig_vkGetPhysicalDeviceProperties) {
        s_orig_vkGetPhysicalDeviceProperties(physicalDevice, pProperties);
        libre_apply_vk_branding(pProperties);
    }
}

static VKAPI_ATTR void VKAPI_CALL libre_vkGetPhysicalDeviceProperties2(
        VkPhysicalDevice physicalDevice,
        VkPhysicalDeviceProperties2* pProperties2) {
    if (s_orig_vkGetPhysicalDeviceProperties2) {
        s_orig_vkGetPhysicalDeviceProperties2(physicalDevice, pProperties2);
        if (pProperties2) {
            libre_apply_vk_branding(&pProperties2->properties);
            libre_trim_vk_driver_props(pProperties2);
        }
    }
}

static VKAPI_ATTR void VKAPI_CALL libre_vkGetPhysicalDeviceProperties2KHR(
        VkPhysicalDevice physicalDevice,
        VkPhysicalDeviceProperties2* pProperties2) {
    if (s_orig_vkGetPhysicalDeviceProperties2KHR) {
        s_orig_vkGetPhysicalDeviceProperties2KHR(physicalDevice, pProperties2);
        if (pProperties2) {
            libre_apply_vk_branding(&pProperties2->properties);
            libre_trim_vk_driver_props(pProperties2);
        }
    }
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL libre_vkGetInstanceProcAddr(
        VkInstance instance,
        const char* pName);

static PFN_vkVoidFunction wrap_vk_instance_proc(const char* pName, PFN_vkVoidFunction fn) {
    if (fn == NULL || pName == NULL) return fn;
    if (strcmp(pName, "vkGetInstanceProcAddr") == 0) {
        if ((PFN_vkGetInstanceProcAddr)fn != libre_vkGetInstanceProcAddr) {
            s_orig_vkGetInstanceProcAddr = (PFN_vkGetInstanceProcAddr)fn;
        }
        return (PFN_vkVoidFunction)libre_vkGetInstanceProcAddr;
    }
    if (strcmp(pName, "vkEnumeratePhysicalDevices") == 0) {
        if ((PFN_vkEnumeratePhysicalDevices)fn != libre_vkEnumeratePhysicalDevices) {
            s_orig_vkEnumeratePhysicalDevices = (PFN_vkEnumeratePhysicalDevices)fn;
        }
        return (PFN_vkVoidFunction)libre_vkEnumeratePhysicalDevices;
    }
    if (strcmp(pName, "vkGetPhysicalDeviceProperties") == 0) {
        if ((PFN_vkGetPhysicalDeviceProperties)fn != libre_vkGetPhysicalDeviceProperties) {
            s_orig_vkGetPhysicalDeviceProperties = (PFN_vkGetPhysicalDeviceProperties)fn;
        }
        return (PFN_vkVoidFunction)libre_vkGetPhysicalDeviceProperties;
    }
    if (strcmp(pName, "vkGetPhysicalDeviceProperties2") == 0) {
        if ((PFN_vkGetPhysicalDeviceProperties2)fn != libre_vkGetPhysicalDeviceProperties2) {
            s_orig_vkGetPhysicalDeviceProperties2 = (PFN_vkGetPhysicalDeviceProperties2)fn;
        }
        return (PFN_vkVoidFunction)libre_vkGetPhysicalDeviceProperties2;
    }
    if (strcmp(pName, "vkGetPhysicalDeviceProperties2KHR") == 0) {
        if ((PFN_vkGetPhysicalDeviceProperties2)fn != libre_vkGetPhysicalDeviceProperties2KHR) {
            s_orig_vkGetPhysicalDeviceProperties2KHR = (PFN_vkGetPhysicalDeviceProperties2)fn;
        }
        return (PFN_vkVoidFunction)libre_vkGetPhysicalDeviceProperties2KHR;
    }
    if (strcmp(pName, "vkGetDeviceProcAddr") == 0) {
        if ((PFN_vkGetDeviceProcAddr)fn != libre_vkGetDeviceProcAddr) {
            s_orig_vkGetDeviceProcAddr = (PFN_vkGetDeviceProcAddr)fn;
        }
        return (PFN_vkVoidFunction)libre_vkGetDeviceProcAddr;
    }
    if (strcmp(pName, "vkQueuePresentKHR") == 0) {
        if ((PFN_vkQueuePresentKHR)fn != libre_vkQueuePresentKHR) {
            s_orig_vkQueuePresentKHR = (PFN_vkQueuePresentKHR)fn;
        }
        return (PFN_vkVoidFunction)libre_vkQueuePresentKHR;
    }
    return fn;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL libre_vkGetInstanceProcAddr(
        VkInstance instance,
        const char* pName) {
    if (s_orig_vkGetInstanceProcAddr == NULL) return NULL;
    return wrap_vk_instance_proc(pName, s_orig_vkGetInstanceProcAddr(instance, pName));
}

static PFN_vkVoidFunction libre_glfwGetInstanceProcAddress(
        VkInstance instance,
        const char* pName) {
    if (s_orig_glfwGetInstanceProcAddress == NULL) return NULL;
    return wrap_vk_instance_proc(pName, s_orig_glfwGetInstanceProcAddress(instance, pName));
}

static void* libre_SDL_Vulkan_GetVkGetInstanceProcAddr(void) {
    if (s_orig_SDL_Vulkan_GetVkGetInstanceProcAddr == NULL) return NULL;
    void* fn = s_orig_SDL_Vulkan_GetVkGetInstanceProcAddr();
    if (fn == NULL) return NULL;
    if ((PFN_vkGetInstanceProcAddr)fn != libre_vkGetInstanceProcAddr) {
        s_orig_vkGetInstanceProcAddr = (PFN_vkGetInstanceProcAddr)fn;
    }
    return (void*)libre_vkGetInstanceProcAddr;
}

static jlong wrap_vk_symbol_if_needed(const char* name, void* sym) {
    if (sym == NULL || name == NULL) return (jlong)(uintptr_t)sym;
    if (strcmp(name, "glfwSwapBuffers") == 0) {
        if ((pfn_glfwSwapBuffers_t)sym != libre_glfwSwapBuffers) {
            s_orig_glfwSwapBuffers = (pfn_glfwSwapBuffers_t)sym;
        }
        return (jlong)(uintptr_t)libre_glfwSwapBuffers;
    }
    if (strcmp(name, "glfwSwapInterval") == 0) {
        if ((pfn_glfwSwapInterval_t)sym != libre_glfwSwapInterval) {
            s_orig_glfwSwapInterval = (pfn_glfwSwapInterval_t)sym;
        }
        return (jlong)(uintptr_t)libre_glfwSwapInterval;
    }
    if (strcmp(name, "glfwGetWindowSize") == 0) {
        if ((pfn_glfwGetWindowSize_t)sym != libre_glfwGetWindowSize) {
            s_orig_glfwGetWindowSize = (pfn_glfwGetWindowSize_t)sym;
        }
        return (jlong)(uintptr_t)libre_glfwGetWindowSize;
    }
    if (strcmp(name, "SDL_GL_SwapWindow") == 0) {
        if ((pfn_SDL_GL_SwapWindow_t)sym != libre_SDL_GL_SwapWindow) {
            s_orig_SDL_GL_SwapWindow = (pfn_SDL_GL_SwapWindow_t)sym;
        }
        return (jlong)(uintptr_t)libre_SDL_GL_SwapWindow;
    }
    if (strcmp(name, "glfwGetProcAddress") == 0) {
        if ((pfn_glfwGetProcAddress_t)sym != libre_glfwGetProcAddress) {
            s_orig_glfwGetProcAddress = (pfn_glfwGetProcAddress_t)sym;
        }
        return (jlong)(uintptr_t)libre_glfwGetProcAddress;
    }
    if (strcmp(name, "SDL_GL_GetProcAddress") == 0) {
        if ((pfn_SDL_GL_GetProcAddress_t)sym != libre_SDL_GL_GetProcAddress) {
            s_orig_SDL_GL_GetProcAddress = (pfn_SDL_GL_GetProcAddress_t)sym;
        }
        return (jlong)(uintptr_t)libre_SDL_GL_GetProcAddress;
    }
    if (strcmp(name, "glfwGetInstanceProcAddress") == 0) {
        if ((pfn_glfwGetInstanceProcAddress_t)sym != libre_glfwGetInstanceProcAddress) {
            s_orig_glfwGetInstanceProcAddress = (pfn_glfwGetInstanceProcAddress_t)sym;
        }
        return (jlong)(uintptr_t)libre_glfwGetInstanceProcAddress;
    }
    if (strcmp(name, "SDL_Vulkan_GetVkGetInstanceProcAddr") == 0) {
        if ((pfn_SDL_Vulkan_GetVkGetInstanceProcAddr_t)sym != libre_SDL_Vulkan_GetVkGetInstanceProcAddr) {
            s_orig_SDL_Vulkan_GetVkGetInstanceProcAddr = (pfn_SDL_Vulkan_GetVkGetInstanceProcAddr_t)sym;
        }
        return (jlong)(uintptr_t)libre_SDL_Vulkan_GetVkGetInstanceProcAddr;
    }
    if (strcmp(name, "vkGetInstanceProcAddr") == 0) {
        if ((PFN_vkGetInstanceProcAddr)sym != libre_vkGetInstanceProcAddr) {
            s_orig_vkGetInstanceProcAddr = (PFN_vkGetInstanceProcAddr)sym;
        }
        return (jlong)(uintptr_t)libre_vkGetInstanceProcAddr;
    }
    if (strcmp(name, "vkGetDeviceProcAddr") == 0) {
        if ((PFN_vkGetDeviceProcAddr)sym != libre_vkGetDeviceProcAddr) {
            s_orig_vkGetDeviceProcAddr = (PFN_vkGetDeviceProcAddr)sym;
        }
        return (jlong)(uintptr_t)libre_vkGetDeviceProcAddr;
    }
    if (strcmp(name, "vkQueuePresentKHR") == 0) {
        if ((PFN_vkQueuePresentKHR)sym != libre_vkQueuePresentKHR) {
            s_orig_vkQueuePresentKHR = (PFN_vkQueuePresentKHR)sym;
        }
        return (jlong)(uintptr_t)libre_vkQueuePresentKHR;
    }
    if (strcmp(name, "vkEnumeratePhysicalDevices") == 0) {
        if ((PFN_vkEnumeratePhysicalDevices)sym != libre_vkEnumeratePhysicalDevices) {
            s_orig_vkEnumeratePhysicalDevices = (PFN_vkEnumeratePhysicalDevices)sym;
        }
        return (jlong)(uintptr_t)libre_vkEnumeratePhysicalDevices;
    }
    if (strcmp(name, "vkGetPhysicalDeviceProperties") == 0) {
        if ((PFN_vkGetPhysicalDeviceProperties)sym != libre_vkGetPhysicalDeviceProperties) {
            s_orig_vkGetPhysicalDeviceProperties = (PFN_vkGetPhysicalDeviceProperties)sym;
        }
        return (jlong)(uintptr_t)libre_vkGetPhysicalDeviceProperties;
    }
    if (strcmp(name, "vkGetPhysicalDeviceProperties2") == 0) {
        if ((PFN_vkGetPhysicalDeviceProperties2)sym != libre_vkGetPhysicalDeviceProperties2) {
            s_orig_vkGetPhysicalDeviceProperties2 = (PFN_vkGetPhysicalDeviceProperties2)sym;
        }
        return (jlong)(uintptr_t)libre_vkGetPhysicalDeviceProperties2;
    }
    if (strcmp(name, "vkGetPhysicalDeviceProperties2KHR") == 0) {
        if ((PFN_vkGetPhysicalDeviceProperties2)sym != libre_vkGetPhysicalDeviceProperties2KHR) {
            s_orig_vkGetPhysicalDeviceProperties2KHR = (PFN_vkGetPhysicalDeviceProperties2)sym;
        }
        return (jlong)(uintptr_t)libre_vkGetPhysicalDeviceProperties2KHR;
    }
    return (jlong)(uintptr_t)sym;
}

static jlong ndlsym_bugfix(__attribute__((unused)) JNIEnv *env,
                           __attribute__((unused)) jclass class,
                           jlong handle_val,
                           jlong name_ptr) {
    const char* name = (const char*) name_ptr;
    if(name == NULL) return 0;

    if(strcmp(name, "glGetString") == 0) {
        return (jlong) libre_glGetString;
    }
    if(strcmp(name, "eglGetProcAddress") == 0 ||
       strcmp(name, "glXGetProcAddress") == 0 ||
       strcmp(name, "glXGetProcAddressARB") == 0) {
        return (jlong)(uintptr_t) libre_eglGetProcAddress;
    }
    if(strcmp(name, "eglSwapBuffers") == 0) {
        return (jlong)(uintptr_t) eglSwapBuffers;
    }
    if(is_libremobile_env_active()) {
        if(strcmp(name, "glEnable") == 0) {
            return (jlong)(uintptr_t) libre_glEnable;
        }
        if(strcmp(name, "glDisable") == 0) {
            return (jlong)(uintptr_t) libre_glDisable;
        }
        if(strcmp(name, "glTexImage1D") == 0) {
            return (jlong)(uintptr_t) libre_glTexImage1D;
        }
        if(strcmp(name, "glTexImage2D") == 0) {
            return (jlong)(uintptr_t) libre_glTexImage2D;
        }
        if(strcmp(name, "glTexImage3D") == 0) {
            return (jlong)(uintptr_t) libre_glTexImage3D;
        }
        if(strcmp(name, "glGetTexLevelParameteriv") == 0) {
            return (jlong)(uintptr_t) libre_glGetTexLevelParameteriv;
        }
        if(strcmp(name, "glGetTexLevelParameterfv") == 0) {
            return (jlong)(uintptr_t) libre_glGetTexLevelParameterfv;
        }
        if(strcmp(name, "glBindFramebuffer") == 0) {
            return (jlong)(uintptr_t) libre_glBindFramebuffer;
        }
        if(strcmp(name, "glDeleteFramebuffers") == 0 ||
           strcmp(name, "glDeleteFramebuffersEXT") == 0) {
            return (jlong)(uintptr_t) libre_glDeleteFramebuffers;
        }
        if(strcmp(name, "glPopAttrib") == 0) {
            return (jlong)(uintptr_t) libre_glPopAttrib;
        }
        if(strcmp(name, "glViewport") == 0) {
            return (jlong)(uintptr_t) libre_glViewport;
        }
        if(strcmp(name, "eglMakeCurrent") == 0) {
            return (jlong)(uintptr_t) libre_eglMakeCurrent;
        }
        if(libre_gl_backend_is_active() && is_libregl_cached_proc_name(name)) {
            return (jlong)(uintptr_t) libre_eglGetProcAddress(name);
        }
    }

    void* handle = (void*) (intptr_t) handle_val;
    void* sym = NULL;

    // Check target handle first if non-null and not RTLD_DEFAULT
    if(handle != NULL && handle != RTLD_DEFAULT) {
        sym = dlsym(handle, name);
        if(sym != NULL) return wrap_vk_symbol_if_needed(name, sym);
    }

    // Shaderc function resolution fallback
    if(strncmp(name, "shaderc_", 8) == 0) {
        if(s_shaderc_handle != NULL) {
            sym = dlsym(s_shaderc_handle, name);
        }
        if(sym == NULL) {
            s_shaderc_handle = mojo_load_shaderc(RTLD_NOW);
            if(s_shaderc_handle != NULL) {
                sym = dlsym(s_shaderc_handle, name);
            }
        }
        if(sym == NULL) {
            sym = dlsym(RTLD_DEFAULT, name);
        }
        if(sym != NULL) {
            return (jlong) sym;
        }
        const char* err = dlerror();
        LOGE("LWJGL linkerhook: shaderc symbol lookup failed for %s (%s)", name, err ? err : "not found");
        printf("LWJGL linkerhook: shaderc symbol lookup failed for %s (%s)\n", name, err ? err : "not found");
    }

    // SPVC / SPIRV-Cross function resolution fallback
    if(strncmp(name, "spvc_", 5) == 0 || strncmp(name, "spirv_", 6) == 0) {
        if(s_spvc_handle != NULL) {
            sym = dlsym(s_spvc_handle, name);
        }
        if(sym == NULL) {
            s_spvc_handle = mojo_load_spvc(RTLD_NOW);
            if(s_spvc_handle != NULL) {
                sym = dlsym(s_spvc_handle, name);
            }
        }
        if(sym == NULL) {
            sym = dlsym(RTLD_DEFAULT, name);
        }
        if(sym != NULL) {
            return (jlong) sym;
        }
        const char* err = dlerror();
        LOGE("LWJGL linkerhook: spvc symbol lookup failed for %s (%s)", name, err ? err : "not found");
        printf("LWJGL linkerhook: spvc symbol lookup failed for %s (%s)\n", name, err ? err : "not found");
    }

    // Global handle fallback
    return wrap_vk_symbol_if_needed(name, dlsym(handle ? handle : RTLD_DEFAULT, name));
}

/**
 * Install the LWJGL dlopen hook. This allows us to mitigate linker bugs and add custom library overrides.
 */

JNIEXPORT jintArray JNICALL Java_org_libre_launcher_game_GameView_nativeGetGlfwWindowSize(
        JNIEnv* env, jclass clazz) {
    (void)clazz;
    int w = atomic_load_explicit(&s_last_glfw_win_w, memory_order_relaxed);
    int h = atomic_load_explicit(&s_last_glfw_win_h, memory_order_relaxed);
    if (w <= 0 || h <= 0) return NULL;
    jint dims[2] = { w, h };
    jintArray out = (*env)->NewIntArray(env, 2);
    if (!out) return NULL;
    (*env)->SetIntArrayRegion(env, out, 0, 2, dims);
    return out;
}

__attribute__((visibility("default"), used)) void setutxent(void) {}
__attribute__((visibility("default"), used)) void* getutxent(void) { return NULL; }
__attribute__((visibility("default"), used)) void endutxent(void) {}

void installLwjglDlopenHook(JNIEnv *env) {
    // Promote libmojort.so to RTLD_GLOBAL so Java 25 FFM SymbolLookup.defaultLookup() finds setutxent/getutxent/endutxent
    dlopen("libmojort.so", RTLD_NOLOAD | RTLD_GLOBAL);
    const char* libDir = mojo_get_native_lib_dir();
    if (libDir != NULL && libDir[0] != '\0') {
        char mojortPath[512];
        snprintf(mojortPath, sizeof(mojortPath), "%s/libmojort.so", libDir);
        dlopen(mojortPath, RTLD_NOLOAD | RTLD_GLOBAL);
        mojoexec_dlopen(mojortPath, RTLD_NOW | RTLD_GLOBAL);
        char shimPath[512];
        snprintf(shimPath, sizeof(shimPath), "%s/libutxent_shim.so", libDir);
        dlopen(shimPath, RTLD_NOW | RTLD_GLOBAL);
        mojoexec_dlopen(shimPath, RTLD_NOW | RTLD_GLOBAL);
    }

    LOGI("Installing LWJGL dlopen() and dlsym() hooks");
    jclass dynamicLinkLoader = (*env)->FindClass(env, "org/lwjgl/system/linux/DynamicLinkLoader");
    if(dynamicLinkLoader == NULL) {
        LOGE("Failed to find the target class");
        (*env)->ExceptionClear(env);
        return;
    }
    JNINativeMethod loaderMethods[] = {
            {"ndlopen", "(JI)J", (void*) &ndlopen_bugfix},
            {"ndlsym", "(JJ)J", (void*) &ndlsym_bugfix}
    };
    if((*env)->RegisterNatives(env, dynamicLinkLoader, loaderMethods, 2) != 0) {
        LOGE("Failed to register the hooked methods");
        (*env)->ExceptionClear(env);
    }
}