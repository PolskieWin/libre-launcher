#include "libremobile.h"
#include "glsl_patcher.h"
#include "shader_cache_prewarm.h"

#include <android/log.h>
#include <sys/resource.h>
#include <sys/system_properties.h>
#include <unistd.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <stdint.h>
#include <math.h>
#include <pthread.h>
#include <time.h>
#include <atomic>
#include <EGL/egl.h>

#define TAG "LibreMobile"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define LIBREMOBILE_BRAND_VERSION "4.30"

#define GL_VENDOR                   0x1F00u
#define GL_RENDERER                 0x1F01u
#define GL_VERSION                  0x1F02u
#define GL_SHADING_LANGUAGE_VERSION 0x8B8Cu
#define GL_NO_ERROR                 0x0000u
#define GL_INVALID_OPERATION        0x0502u
#define GL_NEAREST                  0x2600u
#define GL_COLOR_BUFFER_BIT         0x00004000u
#define GL_DEPTH_BUFFER_BIT         0x00000100u
#define GL_STENCIL_BUFFER_BIT       0x00000400u
#define GL_ALIASED_LINE_WIDTH_RANGE 0x846Eu
#define GL_TEXTURE_FETCH_BARRIER_BIT        0x00000008u
#define GL_SHADER_IMAGE_ACCESS_BARRIER_BIT  0x00000020u
#define GL_BUFFER_UPDATE_BARRIER_BIT        0x00000200u
#define GL_SHADER_STORAGE_BARRIER_BIT       0x00002000u
#define GL_SHADER_TYPE                      0x8B4Fu
#define GL_FRAGMENT_SHADER                  0x8B30u
#define GL_FRAMEBUFFER                      0x8D40u
#define GL_DRAW_FRAMEBUFFER_BINDING         0x8CA6u
#define GL_DEPTH                            0x1801u
#define GL_STENCIL                          0x1802u

typedef unsigned char GLubyte;
typedef unsigned int GLenum;
typedef unsigned int GLuint;
typedef unsigned int GLbitfield;
typedef int GLint;
typedef int GLsizei;
typedef float GLfloat;
typedef const GLubyte* (*PFNGLGETSTRINGPROC)(GLenum);
typedef GLenum (*PFNGLGETERRORPROC)(void);
typedef void (*PFNGLGETFLOATVPROC)(GLenum, GLfloat*);
typedef void (*PFNGLDISPATCHCOMPUTEPROC)(GLuint, GLuint, GLuint);
typedef void (*PFNGLMEMORYBARRIERPROC)(GLbitfield);
typedef void (*PFNGLBLITFRAMEBUFFERPROC)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum);
typedef void (*PFNGLLINEWIDTHPROC)(GLfloat);
typedef void (*PFNGLPOLYGONOFFSETPROC)(GLfloat, GLfloat);
typedef void (*PFNGLSHADERSOURCEPROC)(GLuint, GLsizei, const char* const*, const GLint*);
typedef void (*PFNGLGETSHADERIVPROC)(GLuint, GLenum, GLint*);
typedef void (*PFNGLGETINTEGERVPROC)(GLenum, GLint*);
typedef void (*PFNGLINVALIDATEFRAMEBUFFERPROC)(GLenum, GLsizei, const GLenum*);
typedef void (*PFNGLFLUSHPROC)(void);
typedef void (*PFNGLFINISHPROC)(void);

// ADPF function prototypes from libandroid.so (API 33+)
struct APerformanceHintManager;
typedef struct APerformanceHintManager APerformanceHintManager;
struct APerformanceHintSession;
typedef struct APerformanceHintSession APerformanceHintSession;

typedef APerformanceHintManager* (*pfn_APerformanceHint_getManager)();
typedef APerformanceHintSession* (*pfn_APerformanceHint_createSession)(
        APerformanceHintManager*, const int32_t*, size_t, int64_t);
typedef int (*pfn_APerformanceHint_reportActualWorkDuration)(
        APerformanceHintSession*, int64_t);
typedef int (*pfn_APerformanceHint_updateTargetWorkDuration)(
        APerformanceHintSession*, int64_t);
typedef void (*pfn_APerformanceHint_closeSession)(APerformanceHintSession*);

extern "C" void make_big_core_affine();
extern "C" void* mojoexec_acq_egl_handle();
extern "C" EGLBoolean eglSwapBuffers(EGLDisplay dpy, EGLSurface surf);

static pthread_once_t s_init_once = PTHREAD_ONCE_INIT;
static bool s_libre_mobile_active = false;
static std::atomic<uint64_t> s_capability_mask{0};
static void* s_current_egl_handle = NULL;
static PFNGLGETSTRINGPROC s_real_glGetString = NULL;
static PFNEGLGETPROCADDRESSPROC s_real_eglGetProcAddress = NULL;
static pthread_mutex_t s_branding_mutex = PTHREAD_MUTEX_INITIALIZER;
static char s_branded_renderer[512] = {0};
static char s_branded_version[512] = {0};

static PFNGLGETERRORPROC s_real_glGetError = NULL;
static PFNGLGETFLOATVPROC s_real_glGetFloatv = NULL;
static PFNGLDISPATCHCOMPUTEPROC s_real_glDispatchCompute = NULL;
static PFNGLMEMORYBARRIERPROC s_real_glMemoryBarrier = NULL;
static PFNGLBLITFRAMEBUFFERPROC s_real_glBlitFramebuffer = NULL;
static PFNGLLINEWIDTHPROC s_real_glLineWidth = NULL;
static PFNGLPOLYGONOFFSETPROC s_real_glPolygonOffset = NULL;
static PFNGLSHADERSOURCEPROC s_real_glShaderSource = NULL;
static PFNGLGETSHADERIVPROC s_real_glGetShaderiv = NULL;
static PFNGLGETINTEGERVPROC s_real_glGetIntegerv = NULL;
static PFNGLINVALIDATEFRAMEBUFFERPROC s_real_glInvalidateFramebuffer = NULL;
static PFNGLFLUSHPROC s_real_glFlush = NULL;
static PFNGLFINISHPROC s_real_glFinish = NULL;
static std::atomic<bool> s_is_mali_gpu{false};

extern "C" __attribute__((visibility("default")))
void LibreMobile_SetCapabilityMask(uint64_t mask) {
    s_capability_mask.store(mask, std::memory_order_release);
}

extern "C" __attribute__((visibility("default")))
uint64_t LibreMobile_GetActiveCapabilities(void) {
    return s_capability_mask.load(std::memory_order_acquire);
}

extern "C" __attribute__((visibility("default")))
uint64_t LibreMobile_InitCapabilitiesFromEnv(void) {
    const char* mask_env = getenv("LIBREMOBILE_CAP_MASK");
    if (mask_env && mask_env[0] != '\0') {
        char* endptr = NULL;
        unsigned long long parsed = strtoull(mask_env, &endptr, 0);
        if (endptr != mask_env) {
            uint64_t prev = s_capability_mask.load(std::memory_order_acquire);
            uint64_t merged = prev | (uint64_t)parsed;
            s_capability_mask.store(merged, std::memory_order_release);
            return merged;
        }
    }
    return s_capability_mask.load(std::memory_order_acquire);
}

static pfn_APerformanceHint_getManager s_pfn_getManager = NULL;
static pfn_APerformanceHint_createSession s_pfn_createSession = NULL;
static pfn_APerformanceHint_reportActualWorkDuration s_pfn_reportActualWorkDuration = NULL;
static pfn_APerformanceHint_updateTargetWorkDuration s_pfn_updateTargetWorkDuration = NULL;
static pfn_APerformanceHint_closeSession s_pfn_closeSession = NULL;

static APerformanceHintManager* s_adpf_manager = NULL;
static APerformanceHintSession* s_adpf_session = NULL;
static bool s_adpf_session_attempted = false;
static int32_t s_adpf_session_tid = 0;
static int64_t s_adpf_target_duration_ns = 16666667LL; // 60 FPS default frame budget
static pthread_mutex_t s_adpf_mutex = PTHREAD_MUTEX_INITIALIZER;
static struct timespec s_last_swap_time = {0, 0};

// Flagship SoC Lookup Table (< 4 KB)
static const uint16_t s_flagship_soc_ids[] = {
    // Flagship 8xx & 7+ Gen Series
    339, 356, 361, 362, 367, 393, 400, 415, 439, 456, 457, 459, 482,
    501, 502, 519, 530, 531, 536, 540, 552, 557, 577, 603, 619, 621, 623,
    673, 674, 693, 709, 710,
    // Mid-range 7xx & 6 Gen 1/3/4 Series (excludes low-end 4xx & 680/685/695)
    475, 499, 506, 507, 537, 538, 546, 591, 592, 608, 609,
    645, 646, 649, 655, 656, 681, 682, 686, 687, 697
};
static const size_t s_flagship_soc_count = sizeof(s_flagship_soc_ids) / sizeof(s_flagship_soc_ids[0]);

static const uint16_t s_adreno_7xx_8xx_soc_ids[] = {
    457, 482, 519, 530, 531, 536, 540, 552, 557, 577, 603, 619, 621, 623, 673, 674, 693, 709, 710
};
static const size_t s_adreno_7xx_8xx_soc_count = sizeof(s_adreno_7xx_8xx_soc_ids) / sizeof(s_adreno_7xx_8xx_soc_ids[0]);

static const char* const s_flagship_platform_names[] = {
    // Flagships
    "sm8150", "sm8250", "sm8350", "sm8450", "sm8475", "sm8550", "sm8650", "sm8735", "sm8750", "sm8850",
    "sm7475", "sm7675", "kona", "lahaina", "taro", "kalama", "pineapple", "sun", "canoe",
    // Mid-range 7-series & 6 Gen 1/3/4 (excludes low-end 4xx / 680 / 685 / 695)
    "sm7325", "sm7350", "sm7435", "sm7450", "sm7550", "sm7635", "sm7750",
    "sm6435", "sm6450", "sm6475", "sm6635",
    "yupik", "cedros", "cape", "parrot", "crow", "volcano", "cliffs"
};
static const size_t s_flagship_platform_count = sizeof(s_flagship_platform_names) / sizeof(s_flagship_platform_names[0]);

static const char* const s_adreno_7xx_8xx_names[] = {
    "sm8450", "sm8475", "sm8550", "sm8650", "sm8735", "sm8750", "sm8850",
    "sm7475", "sm7550", "sm7635", "sm7675", "sm7750",
    "taro", "cape", "kalama", "pineapple", "sun", "canoe", "volcano", "cliffs"
};
static const size_t s_adreno_7xx_8xx_name_count = sizeof(s_adreno_7xx_8xx_names) / sizeof(s_adreno_7xx_8xx_names[0]);

static bool id_in_array(uint16_t id, const uint16_t* arr, size_t count) {
    for (size_t i = 0; i < count; i++) {
        if (arr[i] == id) return true;
    }
    return false;
}

static bool str_in_list(const char* target, const char* const* list, size_t count) {
    if (!target || !target[0]) return false;
    for (size_t i = 0; i < count; i++) {
        if (strcasestr(target, list[i]) != NULL) return true;
    }
    return false;
}

static uint16_t read_soc_id() {
    FILE* fp = fopen("/sys/devices/soc0/soc_id", "r");
    if (!fp) {
        fp = fopen("/sys/devices/system/soc/soc0/id", "r");
    }
    if (!fp) return 0;
    char buf[32];
    uint16_t id = 0;
    if (fgets(buf, sizeof(buf), fp) != NULL) {
        id = (uint16_t)atoi(buf);
    }
    fclose(fp);
    return id;
}

static bool detect_is_flagship_adreno() {
    uint16_t soc_id = read_soc_id();
    if (soc_id > 0 && id_in_array(soc_id, s_flagship_soc_ids, s_flagship_soc_count)) {
        return true;
    }
    static const char* const prop_keys[] = {
        "ro.soc.model",
        "ro.board.platform",
        "ro.hardware.chipname",
        "ro.chipname",
        "ro.product.board",
        "ro.hardware"
    };
    char prop[PROP_VALUE_MAX];
    for (size_t k = 0; k < sizeof(prop_keys) / sizeof(prop_keys[0]); k++) {
        if (__system_property_get(prop_keys[k], prop) > 0) {
            if (str_in_list(prop, s_flagship_platform_names, s_flagship_platform_count)) return true;
        }
    }
    return false;
}

static bool detect_is_adreno_7xx_8xx() {
    uint16_t soc_id = read_soc_id();
    if (soc_id > 0 && id_in_array(soc_id, s_adreno_7xx_8xx_soc_ids, s_adreno_7xx_8xx_soc_count)) {
        return true;
    }
    static const char* const prop_keys[] = {
        "ro.soc.model",
        "ro.board.platform",
        "ro.hardware.chipname",
        "ro.chipname",
        "ro.product.board",
        "ro.hardware"
    };
    char prop[PROP_VALUE_MAX];
    for (size_t k = 0; k < sizeof(prop_keys) / sizeof(prop_keys[0]); k++) {
        if (__system_property_get(prop_keys[k], prop) > 0) {
            if (str_in_list(prop, s_adreno_7xx_8xx_names, s_adreno_7xx_8xx_name_count)) return true;
        }
    }
    return false;
}

static void* s_libandroid_handle = NULL;

static void init_adpf() {
    if (s_libandroid_handle) return;
    void* libandroid = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
    if (!libandroid) return;

    s_pfn_getManager = (pfn_APerformanceHint_getManager)dlsym(libandroid, "APerformanceHint_getManager");
    s_pfn_createSession = (pfn_APerformanceHint_createSession)dlsym(libandroid, "APerformanceHint_createSession");
    s_pfn_reportActualWorkDuration = (pfn_APerformanceHint_reportActualWorkDuration)dlsym(libandroid, "APerformanceHint_reportActualWorkDuration");
    s_pfn_updateTargetWorkDuration = (pfn_APerformanceHint_updateTargetWorkDuration)dlsym(libandroid, "APerformanceHint_updateTargetWorkDuration");
    s_pfn_closeSession = (pfn_APerformanceHint_closeSession)dlsym(libandroid, "APerformanceHint_closeSession");

    if (s_pfn_getManager) {
        s_adpf_manager = s_pfn_getManager();
    }

    if (!s_adpf_manager || !s_pfn_createSession || !s_pfn_reportActualWorkDuration) {
        dlclose(libandroid);
        s_pfn_getManager = NULL;
        s_pfn_createSession = NULL;
        s_pfn_reportActualWorkDuration = NULL;
        s_pfn_updateTargetWorkDuration = NULL;
        s_pfn_closeSession = NULL;
        s_adpf_manager = NULL;
    } else {
        s_libandroid_handle = libandroid;
    }
}

static void refresh_egl_handles() {
    void* handle = mojoexec_acq_egl_handle();
    if (!handle) {
        handle = dlopen("libEGL_mesa.so", RTLD_NOLOAD);
    }
    if (handle && handle != s_current_egl_handle) {
        s_current_egl_handle = handle;
        s_real_glGetError = NULL;
        s_real_glGetFloatv = NULL;
        s_real_glDispatchCompute = NULL;
        s_real_glMemoryBarrier = NULL;
        s_real_glBlitFramebuffer = NULL;
        s_real_glLineWidth = NULL;
        s_real_glPolygonOffset = NULL;
        s_real_glShaderSource = NULL;
        s_real_glGetShaderiv = NULL;
        s_real_glGetIntegerv = NULL;
        s_real_glInvalidateFramebuffer = NULL;
        s_real_glFlush = NULL;
        s_real_glFinish = NULL;
        PFNEGLGETPROCADDRESSPROC egpa = (PFNEGLGETPROCADDRESSPROC)dlsym(handle, "eglGetProcAddress");
        if (egpa && egpa != (PFNEGLGETPROCADDRESSPROC)&eglGetProcAddress && egpa != (PFNEGLGETPROCADDRESSPROC)&libre_eglGetProcAddress) {
            s_real_eglGetProcAddress = egpa;
        }
        PFNGLGETSTRINGPROC glgs = (PFNGLGETSTRINGPROC)dlsym(handle, "glGetString");
        if (glgs && glgs != (PFNGLGETSTRINGPROC)&glGetString && glgs != (PFNGLGETSTRINGPROC)&libre_glGetString) {
            s_real_glGetString = glgs;
        }
    }
}

static void* resolve_real_gl_symbol(const char* name) {
    if (!name) return NULL;
    void* ptr = NULL;
    if (s_real_eglGetProcAddress &&
        s_real_eglGetProcAddress != (PFNEGLGETPROCADDRESSPROC)&libre_eglGetProcAddress &&
        s_real_eglGetProcAddress != (PFNEGLGETPROCADDRESSPROC)&eglGetProcAddress) {
        ptr = (void*)s_real_eglGetProcAddress(name);
    }
    if (!ptr && s_current_egl_handle) {
        ptr = dlsym(s_current_egl_handle, name);
    }
    return ptr;
}

static void libre_cap_glDispatchCompute(GLuint num_groups_x, GLuint num_groups_y, GLuint num_groups_z) {
    if (!s_real_glDispatchCompute) {
        s_real_glDispatchCompute = (PFNGLDISPATCHCOMPUTEPROC)resolve_real_gl_symbol("glDispatchCompute");
    }
    if (!s_real_glDispatchCompute) return;
    s_real_glDispatchCompute(num_groups_x, num_groups_y, num_groups_z);
    if (s_capability_mask.load(std::memory_order_acquire) & CAP_EXT_COMPUTE_EMULATION) {
        if (!s_real_glMemoryBarrier) {
            s_real_glMemoryBarrier = (PFNGLMEMORYBARRIERPROC)resolve_real_gl_symbol("glMemoryBarrier");
        }
        if (s_real_glMemoryBarrier) {
            s_real_glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT |
                                   GL_TEXTURE_FETCH_BARRIER_BIT |
                                   GL_BUFFER_UPDATE_BARRIER_BIT |
                                   GL_SHADER_STORAGE_BARRIER_BIT);
        }
    }
}

static void libre_cap_glBlitFramebuffer(GLint srcX0, GLint srcY0, GLint srcX1, GLint srcY1,
                                        GLint dstX0, GLint dstY0, GLint dstX1, GLint dstY1,
                                        GLbitfield mask, GLenum filter) {
    if (!s_real_glBlitFramebuffer) {
        s_real_glBlitFramebuffer = (PFNGLBLITFRAMEBUFFERPROC)resolve_real_gl_symbol("glBlitFramebuffer");
    }
    if (!s_real_glBlitFramebuffer) return;

    bool fallback_active = (s_capability_mask.load(std::memory_order_acquire) & CAP_FBO_BLIT_MULTISAMPLE_FALLBACK) != 0;
    if (!fallback_active) {
        s_real_glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
        return;
    }

    if (!s_real_glGetError) {
        s_real_glGetError = (PFNGLGETERRORPROC)resolve_real_gl_symbol("glGetError");
    }
    if (s_real_glGetError) {
        for (int tries = 0; tries < 16 && s_real_glGetError() != GL_NO_ERROR; ++tries) {}
    }

    // Mobile TBDR drivers reject combined color + depth/stencil multisample blits or GL_LINEAR on depth/stencil
    GLbitfield color_bit = mask & GL_COLOR_BUFFER_BIT;
    GLbitfield ds_bits = mask & (GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
    if (color_bit && ds_bits) {
        s_real_glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, color_bit, filter);
        if (s_real_glGetError && s_real_glGetError() == GL_INVALID_OPERATION) {
            s_real_glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, color_bit, GL_NEAREST);
        }
        s_real_glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, ds_bits, GL_NEAREST);
    } else {
        GLenum safe_filter = ds_bits ? GL_NEAREST : filter;
        s_real_glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, safe_filter);
        if (s_real_glGetError && s_real_glGetError() == GL_INVALID_OPERATION && safe_filter != GL_NEAREST) {
            s_real_glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, GL_NEAREST);
        }
    }
    if (s_real_glGetError) {
        for (int tries = 0; tries < 16 && s_real_glGetError() != GL_NO_ERROR; ++tries) {}
    }
}

static void libre_cap_glLineWidth(GLfloat width) {
    if (!s_real_glLineWidth) {
        s_real_glLineWidth = (PFNGLLINEWIDTHPROC)resolve_real_gl_symbol("glLineWidth");
    }
    if (!s_real_glLineWidth) return;
    if (s_capability_mask.load(std::memory_order_acquire) & CAP_IMMEDIATE_MODE_LINE_SMOOTH) {
        GLfloat clamped = width;
        if (!(clamped > 0.0f)) clamped = 1.0f;
        if (!s_real_glGetFloatv) {
            s_real_glGetFloatv = (PFNGLGETFLOATVPROC)resolve_real_gl_symbol("glGetFloatv");
        }
        GLfloat range[2] = {1.0f, 1.0f};
        if (s_real_glGetFloatv) {
            s_real_glGetFloatv(GL_ALIASED_LINE_WIDTH_RANGE, range);
            if (!(range[0] > 0.0f)) range[0] = 1.0f;
            if (!(range[1] >= range[0])) range[1] = range[0];
        }
        if (clamped < range[0]) clamped = range[0];
        if (clamped > range[1]) clamped = range[1];
        s_real_glLineWidth(clamped);
        return;
    }
    s_real_glLineWidth(width);
}

static void libre_cap_glPolygonOffset(GLfloat factor, GLfloat units) {
    if (!s_real_glPolygonOffset) {
        s_real_glPolygonOffset = (PFNGLPOLYGONOFFSETPROC)resolve_real_gl_symbol("glPolygonOffset");
    }
    if (!s_real_glPolygonOffset) return;
    if (s_capability_mask.load(std::memory_order_acquire) & CAP_POLYGON_OFFSET_FIX) {
        if (units != 0.0f && fabsf(units) < 2.0f) {
            units = (units < 0.0f) ? -2.0f : 2.0f;
        }
    }
    s_real_glPolygonOffset(factor, units);
}

static void libre_cap_glShaderSource(GLuint shader, GLsizei count, const char* const* string, const GLint* length) {
    if (!s_real_glShaderSource) {
        void* fn = resolve_real_gl_symbol("glShaderSource");
        if (fn && fn != (void*)&libre_cap_glShaderSource) {
            s_real_glShaderSource = (PFNGLSHADERSOURCEPROC)fn;
        }
    }
    if (!s_real_glShaderSource) return;

    uint64_t caps = s_capability_mask.load(std::memory_order_acquire);
    if ((caps & CAP_AUTO_GLSL_PRECISION) == 0 || count <= 0 || !string) {
        s_real_glShaderSource(shader, count, string, length);
        return;
    }

    if (!s_real_glGetShaderiv) {
        s_real_glGetShaderiv = (PFNGLGETSHADERIVPROC)resolve_real_gl_symbol("glGetShaderiv");
    }
    GLint shader_type = 0;
    if (s_real_glGetShaderiv) {
        s_real_glGetShaderiv(shader, GL_SHADER_TYPE, &shader_type);
    }
    bool is_fragment = (shader_type == (GLint)GL_FRAGMENT_SHADER);
    bool is_mali = s_is_mali_gpu.load(std::memory_order_acquire);
    bool force_core_330 = (caps & CAP_FORCE_CORE_PROFILE_330) != 0;

    libre::PatchedShader patched{};
    if (libre::maybe_patch_glsl_source(count, string, length, is_fragment, is_mali, force_core_330, &patched)) {
        const char* patched_ptr = patched.data;
        GLint patched_len = patched.length;
        s_real_glShaderSource(shader, 1, &patched_ptr, &patched_len);
        libre::release_patched_shader(&patched);
        return;
    }
    s_real_glShaderSource(shader, count, string, length);
}

static void libre_cap_glFinish(void) {
    if (!s_real_glFinish) {
        void* fn = resolve_real_gl_symbol("glFinish");
        if (fn && fn != (void*)&libre_cap_glFinish) s_real_glFinish = (PFNGLFINISHPROC)fn;
    }
    if (!s_real_glFlush) {
        void* fn = resolve_real_gl_symbol("glFlush");
        if (fn) s_real_glFlush = (PFNGLFLUSHPROC)fn;
    }
    const char* allow_finish = getenv("LIBRE_ALLOW_GLFINISH");
    bool finish_allowed = allow_finish && (strcmp(allow_finish, "1") == 0 || strcasecmp(allow_finish, "true") == 0);
    if (s_is_mali_gpu.load(std::memory_order_acquire) && !finish_allowed) {
        if (s_real_glFlush) s_real_glFlush();
        return;
    }
    if (s_real_glFinish) s_real_glFinish();
}

static void tbdr_invalidate_default_depth_stencil(void) {
    if (!s_is_mali_gpu.load(std::memory_order_acquire)) return;
    if (!s_real_glInvalidateFramebuffer) {
        s_real_glInvalidateFramebuffer = (PFNGLINVALIDATEFRAMEBUFFERPROC)resolve_real_gl_symbol("glInvalidateFramebuffer");
    }
    if (!s_real_glGetIntegerv) {
        s_real_glGetIntegerv = (PFNGLGETINTEGERVPROC)resolve_real_gl_symbol("glGetIntegerv");
    }
    if (!s_real_glInvalidateFramebuffer || !s_real_glGetIntegerv) return;
    GLint draw_fbo = -1;
    s_real_glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &draw_fbo);
    if (draw_fbo == 0) {
        static const GLenum kDiscardAttachments[2] = { GL_DEPTH, GL_STENCIL };
        s_real_glInvalidateFramebuffer(GL_FRAMEBUFFER, 2, kDiscardAttachments);
    }
}

static void init_libremobile_pointers_internal() {
    const char* lm = getenv("LIBRE_MOBILE_ACTIVE");
    s_libre_mobile_active = (lm != NULL && (strcmp(lm, "1") == 0 || strcasecmp(lm, "true") == 0));
    LibreMobile_InitCapabilitiesFromEnv();
    libre::start_shader_cache_prewarm();

    refresh_egl_handles();

    if (!s_real_eglGetProcAddress) {
        PFNEGLGETPROCADDRESSPROC next_egpa = (PFNEGLGETPROCADDRESSPROC)dlsym(RTLD_NEXT, "eglGetProcAddress");
        if (next_egpa && next_egpa != (PFNEGLGETPROCADDRESSPROC)&eglGetProcAddress && next_egpa != (PFNEGLGETPROCADDRESSPROC)&libre_eglGetProcAddress) {
            s_real_eglGetProcAddress = next_egpa;
        }
    }
    if (!s_real_eglGetProcAddress) {
        void* libegl = dlopen("libEGL.so", RTLD_GLOBAL | RTLD_LAZY);
        if (libegl) {
            PFNEGLGETPROCADDRESSPROC libegl_egpa = (PFNEGLGETPROCADDRESSPROC)dlsym(libegl, "eglGetProcAddress");
            if (libegl_egpa && libegl_egpa != (PFNEGLGETPROCADDRESSPROC)&eglGetProcAddress && libegl_egpa != (PFNEGLGETPROCADDRESSPROC)&libre_eglGetProcAddress) {
                s_real_eglGetProcAddress = libegl_egpa;
            }
            if (!s_real_glGetString) {
                PFNGLGETSTRINGPROC libegl_glgs = (PFNGLGETSTRINGPROC)dlsym(libegl, "glGetString");
                if (libegl_glgs && libegl_glgs != (PFNGLGETSTRINGPROC)&glGetString && libegl_glgs != (PFNGLGETSTRINGPROC)&libre_glGetString) {
                    s_real_glGetString = libegl_glgs;
                }
            }
        }
    }
    if (!s_real_glGetString && s_real_eglGetProcAddress) {
        PFNGLGETSTRINGPROC egpa_glgs = (PFNGLGETSTRINGPROC)s_real_eglGetProcAddress("glGetString");
        if (egpa_glgs && egpa_glgs != (PFNGLGETSTRINGPROC)&glGetString && egpa_glgs != (PFNGLGETSTRINGPROC)&libre_glGetString) {
            s_real_glGetString = egpa_glgs;
        }
    }
    if (!s_real_glGetString) {
        PFNGLGETSTRINGPROC next_glgs = (PFNGLGETSTRINGPROC)dlsym(RTLD_NEXT, "glGetString");
        if (next_glgs && next_glgs != (PFNGLGETSTRINGPROC)&glGetString && next_glgs != (PFNGLGETSTRINGPROC)&libre_glGetString) {
            s_real_glGetString = next_glgs;
        }
    }

    init_adpf();
}

static inline void ensure_initialized() {
    pthread_once(&s_init_once, init_libremobile_pointers_internal);
}

extern "C" __attribute__((visibility("default")))
const unsigned char* libre_glGetString(unsigned int name) {
    ensure_initialized();
    refresh_egl_handles();

    if (!s_libre_mobile_active) {
        const char* lm = getenv("LIBRE_MOBILE_ACTIVE");
        if (lm != NULL && (strcmp(lm, "1") == 0 || strcasecmp(lm, "true") == 0)) {
            s_libre_mobile_active = true;
            LibreMobile_InitCapabilitiesFromEnv();
        }
    }

    if (!s_real_glGetString) {
        PFNGLGETSTRINGPROC resolved = NULL;
        void* gl_handle = dlopen("libGL.so", RTLD_NOLOAD);
        if (!gl_handle) gl_handle = dlopen("libGL.so.1", RTLD_NOLOAD);
        if (!gl_handle) gl_handle = dlopen("libGLESv2.so", RTLD_NOLOAD);
        if (gl_handle) {
            resolved = (PFNGLGETSTRINGPROC)dlsym(gl_handle, "glGetString");
            if (resolved == (PFNGLGETSTRINGPROC)&glGetString || resolved == (PFNGLGETSTRINGPROC)&libre_glGetString) {
                resolved = NULL;
            }
        }
        if (!resolved && s_real_eglGetProcAddress) {
            resolved = (PFNGLGETSTRINGPROC)s_real_eglGetProcAddress("glGetString");
            if (resolved == (PFNGLGETSTRINGPROC)&glGetString || resolved == (PFNGLGETSTRINGPROC)&libre_glGetString) {
                resolved = NULL;
            }
        }
        if (!resolved) {
            resolved = (PFNGLGETSTRINGPROC)dlsym(RTLD_NEXT, "glGetString");
            if (resolved == (PFNGLGETSTRINGPROC)&glGetString || resolved == (PFNGLGETSTRINGPROC)&libre_glGetString) {
                resolved = NULL;
            }
        }
        s_real_glGetString = resolved;
    }

    const unsigned char* raw = s_real_glGetString ? s_real_glGetString(name) : NULL;

    if (s_libre_mobile_active && name == GL_RENDERER) {
        pthread_mutex_lock(&s_branding_mutex);
        const char* raw_c = (const char*)raw;
        if (raw_c && raw_c[0] != '\0') {
            if (strcasestr(raw_c, "Mali") != NULL || strcasestr(raw_c, "Immortalis") != NULL || strcasestr(raw_c, "ARM") != NULL) {
                s_is_mali_gpu.store(true, std::memory_order_release);
            }
            if (strstr(raw_c, "LibreMobile-") != NULL) {
                snprintf(s_branded_renderer, sizeof(s_branded_renderer), "%s", raw_c);
            } else {
                snprintf(s_branded_renderer, sizeof(s_branded_renderer),
                         "LibreMobile-%s (%s)", LIBREMOBILE_BRAND_VERSION, raw_c);
            }
        } else {
            snprintf(s_branded_renderer, sizeof(s_branded_renderer),
                     "LibreMobile-%s", LIBREMOBILE_BRAND_VERSION);
        }
        pthread_mutex_unlock(&s_branding_mutex);
        return (const unsigned char*)s_branded_renderer;
    }

    if (s_libre_mobile_active && name == GL_VERSION && raw != NULL) {
        const char* raw_c = (const char*)raw;
        if (raw_c[0] != '\0' && strstr(raw_c, "LibreMobile-") == NULL) {
            // Preserve leading numeric OpenGL version token for LWJGL 3 / Sodium / Iris parsers
            char lead_ver[32] = "4.6.0";
            if (raw_c[0] >= '0' && raw_c[0] <= '9') {
                size_t i = 0;
                while (raw_c[i] != '\0' && raw_c[i] != ' ' && i < sizeof(lead_ver) - 1) {
                    lead_ver[i] = raw_c[i];
                    i++;
                }
                lead_ver[i] = '\0';
            } else if (s_capability_mask.load(std::memory_order_acquire) & CAP_FORCE_CORE_PROFILE_330) {
                snprintf(lead_ver, sizeof(lead_ver), "3.3.0");
            }
            pthread_mutex_lock(&s_branding_mutex);
            snprintf(s_branded_version, sizeof(s_branded_version),
                     "%s LibreMobile-%s (%s)", lead_ver, LIBREMOBILE_BRAND_VERSION, raw_c);
            pthread_mutex_unlock(&s_branding_mutex);
            return (const unsigned char*)s_branded_version;
        }
    }

    if (raw != NULL) {
        return raw;
    }

    // Safe fallbacks to prevent crashes in Minecraft 26.4 / LWJGL
    if (name == GL_VENDOR) {
        static const unsigned char s_fallback_vendor[] = "Libre Launcher";
        return s_fallback_vendor;
    } else if (name == GL_RENDERER) {
        static const unsigned char s_fallback_renderer[] = "LibreMobile-" LIBREMOBILE_BRAND_VERSION;
        return s_fallback_renderer;
    } else if (name == GL_VERSION) {
        static const unsigned char s_fallback_version[] = "4.6.0 LibreMobile-" LIBREMOBILE_BRAND_VERSION;
        return s_fallback_version;
    } else if (name == GL_SHADING_LANGUAGE_VERSION) {
        static const unsigned char s_fallback_glsl[] = "4.60 LibreMobile-" LIBREMOBILE_BRAND_VERSION;
        return s_fallback_glsl;
    }
    static const unsigned char s_empty_str[] = "";
    return s_empty_str;
}

extern "C" __attribute__((visibility("default")))
const unsigned char* glGetString(unsigned int name) {
    return libre_glGetString(name);
}

extern "C" __attribute__((visibility("default")))
void libre_adpf_report_swap() {
    ensure_initialized();
    tbdr_invalidate_default_depth_stencil();

    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);

    int32_t tid = (int32_t)gettid();

    static int32_t s_adpf_candidate_tid = 0;
    static int s_adpf_candidate_swaps = 0;
    pthread_mutex_lock(&s_adpf_mutex);
    if (s_pfn_createSession && s_adpf_manager) {
        if (!s_adpf_session_attempted) {
            s_adpf_session_attempted = true;
            s_adpf_session_tid = tid;
            s_adpf_candidate_tid = 0;
            s_adpf_candidate_swaps = 0;
            s_adpf_session = s_pfn_createSession(s_adpf_manager, &tid, 1, s_adpf_target_duration_ns);
        } else if (tid != s_adpf_session_tid && s_pfn_closeSession) {
            if (tid == s_adpf_candidate_tid) {
                s_adpf_candidate_swaps++;
            } else {
                s_adpf_candidate_tid = tid;
                s_adpf_candidate_swaps = 1;
            }
            if (s_adpf_candidate_swaps >= 10) {
                if (s_adpf_session) {
                    s_pfn_closeSession(s_adpf_session);
                    s_adpf_session = NULL;
                }
                s_adpf_session_tid = tid;
                s_adpf_candidate_tid = 0;
                s_adpf_candidate_swaps = 0;
                s_adpf_session = s_pfn_createSession(s_adpf_manager, &tid, 1, s_adpf_target_duration_ns);
                s_last_swap_time.tv_sec = 0;
                s_last_swap_time.tv_nsec = 0;
            }
        } else {
            s_adpf_candidate_tid = 0;
            s_adpf_candidate_swaps = 0;
        }
    }

    if (s_last_swap_time.tv_sec != 0 && s_adpf_session && s_pfn_reportActualWorkDuration && tid == s_adpf_session_tid) {
        int64_t dur = (int64_t)(now.tv_sec - s_last_swap_time.tv_sec) * 1000000000LL +
                      (int64_t)(now.tv_nsec - s_last_swap_time.tv_nsec);
        if (dur > 1000000LL && dur < 100000000LL) {
            int64_t new_target = s_adpf_target_duration_ns;
            if (dur <= 4200000LL) {
                new_target = 4166666LL; // 240 FPS / uncapped
            } else if (dur <= 6200000LL) {
                new_target = 6060606LL; // 165 FPS
            } else if (dur <= 7200000LL) {
                new_target = 6944444LL; // 144 FPS
            } else if (dur <= 9000000LL) {
                new_target = 8333333LL; // 120 FPS
            } else if (dur <= 18000000LL) {
                new_target = 16666667LL; // 60 FPS
            } else if (dur <= 36000000LL) {
                new_target = 33333333LL; // 30 FPS
            }
            if (new_target != s_adpf_target_duration_ns && s_pfn_updateTargetWorkDuration) {
                s_adpf_target_duration_ns = new_target;
                s_pfn_updateTargetWorkDuration(s_adpf_session, new_target);
            }
            s_pfn_reportActualWorkDuration(s_adpf_session, dur);
        }
    }
    if (tid == s_adpf_session_tid) {
        s_last_swap_time = now;
    }
    pthread_mutex_unlock(&s_adpf_mutex);
}

extern "C" __attribute__((visibility("default")))
void* libre_eglGetProcAddress(const char* procname) {
    if (!procname) return NULL;
    ensure_initialized();
    refresh_egl_handles();

    if (strcmp(procname, "glGetString") == 0) {
        return (void*)&libre_glGetString;
    }
    if (strcmp(procname, "eglSwapBuffers") == 0) {
        return (void*)&eglSwapBuffers;
    }
    if (strcmp(procname, "eglGetProcAddress") == 0) {
        return (void*)&libre_eglGetProcAddress;
    }

    uint64_t caps = s_capability_mask.load(std::memory_order_acquire);
    if (caps != 0) {
        if ((caps & CAP_EXT_COMPUTE_EMULATION) && strcmp(procname, "glDispatchCompute") == 0) {
            void* real_fn = resolve_real_gl_symbol(procname);
            if (real_fn) {
                s_real_glDispatchCompute = (PFNGLDISPATCHCOMPUTEPROC)real_fn;
                return (void*)&libre_cap_glDispatchCompute;
            }
        }
        if ((caps & CAP_FBO_BLIT_MULTISAMPLE_FALLBACK) && strcmp(procname, "glBlitFramebuffer") == 0) {
            void* real_fn = resolve_real_gl_symbol(procname);
            if (real_fn) {
                s_real_glBlitFramebuffer = (PFNGLBLITFRAMEBUFFERPROC)real_fn;
                return (void*)&libre_cap_glBlitFramebuffer;
            }
        }
        if ((caps & CAP_IMMEDIATE_MODE_LINE_SMOOTH) && strcmp(procname, "glLineWidth") == 0) {
            void* real_fn = resolve_real_gl_symbol(procname);
            if (real_fn) {
                s_real_glLineWidth = (PFNGLLINEWIDTHPROC)real_fn;
                return (void*)&libre_cap_glLineWidth;
            }
        }
        if ((caps & CAP_POLYGON_OFFSET_FIX) && strcmp(procname, "glPolygonOffset") == 0) {
            void* real_fn = resolve_real_gl_symbol(procname);
            if (real_fn) {
                s_real_glPolygonOffset = (PFNGLPOLYGONOFFSETPROC)real_fn;
                return (void*)&libre_cap_glPolygonOffset;
            }
        }
        if ((caps & CAP_AUTO_GLSL_PRECISION) && strcmp(procname, "glShaderSource") == 0) {
            void* real_fn = resolve_real_gl_symbol(procname);
            if (real_fn && real_fn != (void*)&libre_cap_glShaderSource) {
                s_real_glShaderSource = (PFNGLSHADERSOURCEPROC)real_fn;
                return (void*)&libre_cap_glShaderSource;
            }
        }
    }
    if (s_is_mali_gpu.load(std::memory_order_acquire) && strcmp(procname, "glFinish") == 0) {
        void* real_fn = resolve_real_gl_symbol(procname);
        if (real_fn && real_fn != (void*)&libre_cap_glFinish) {
            s_real_glFinish = (PFNGLFINISHPROC)real_fn;
            return (void*)&libre_cap_glFinish;
        }
    }

    void* ptr = resolve_real_gl_symbol(procname);
    if (ptr) return ptr;

    // Never return fake DSA stubs for missing entrypoints: returning NULL lets LWJGL/mods take clean non-DSA paths
    return NULL;
}

extern "C" __attribute__((visibility("default")))
__eglMustCastToProperFunctionPointerType eglGetProcAddress(const char* procname) {
    return (__eglMustCastToProperFunctionPointerType)libre_eglGetProcAddress(procname);
}

static void apply_common_mobile_optimizations() {
    make_big_core_affine();
    setpriority(PRIO_PROCESS, 0, -10);

    // Raise open-file limit and trim allocator arenas to prevent stutter on 4-8GB MediaTek & Snapdragon devices
    struct rlimit rl;
    if (getrlimit(RLIMIT_NOFILE, &rl) == 0) {
        rlim_t target = (rl.rlim_max == RLIM_INFINITY || rl.rlim_max > 65536) ? 65536 : rl.rlim_max;
        if (rl.rlim_cur < target) {
            rl.rlim_cur = target;
            setrlimit(RLIMIT_NOFILE, &rl);
        }
    }
    setenv("MALLOC_ARENA_MAX", "2", 0);
    typedef int (*mallopt_fn_t)(int, int);
    mallopt_fn_t p_mallopt = (mallopt_fn_t)dlsym(RTLD_DEFAULT, "mallopt");
    if (p_mallopt) {
        p_mallopt(-100 /* M_DECAY_TIME */, 1);
    }

    setenv("LIBRE_MOBILE_ACTIVE", "1", 1);
    s_libre_mobile_active = true;
    uint64_t caps = LibreMobile_InitCapabilitiesFromEnv();

    const char* force_vsync = getenv("FORCE_VSYNC");
    bool vsync_forced = force_vsync && (strcmp(force_vsync, "1") == 0 || strcasecmp(force_vsync, "true") == 0);
    const char* gfx_api = getenv("LIBRE_GRAPHICS_API");
    bool native_vulkan = gfx_api && strcasecmp(gfx_api, "vulkan") == 0;

    setenv("MESA_DISK_CACHE_SINGLE_FILE", "1", 0);
    setenv("MESA_SHADER_CACHE_MAX_SIZE", "512M", 0);
    setenv("MESA_GLSL_CACHE_MAX_SIZE", "512M", 0);
    setenv("MESA_SHADER_CACHE_DISABLE", "false", 0);
    libre::start_shader_cache_prewarm();
    setenv("vblank_mode", vsync_forced ? "1" : "0", 0);
    setenv("LIBRE_UNCAPPED_FPS", vsync_forced ? "0" : "1", 0);

    if (native_vulkan) {
        setenv("LIBRE_VULKANMOD_ICD_BYPASS", "1", 1);
        unsetenv("MESA_LOADER_DRIVER_OVERRIDE");
        unsetenv("MESA_GLSL_VERSION_OVERRIDE");
        unsetenv("MESA_GL_VERSION_OVERRIDE");
        unsetenv("MESA_EXTENSION_OVERRIDE");
        unsetenv("ZINK_DESCRIPTORS");
        unsetenv("ZINK_DEBUG");
        unsetenv("MESA_NO_ERROR");
        unsetenv("LIBGL_NOERROR");
        unsetenv("mesa_glthread");
        unsetenv("allow_higher_compat_version");
        unsetenv("allow_glsl_extension_directive_midshader");
        unsetenv("glsl_zero_init");
        return;
    }

    // Use overwrite=0 so Layer 2 compat manifest overrides from setupEnvironment() are preserved
    setenv("MESA_LOADER_DRIVER_OVERRIDE", "zink", 0);
    setenv("MESA_GLSL_VERSION_OVERRIDE", "460", 0);
    setenv("MESA_GL_VERSION_OVERRIDE", "4.6", 0);
    setenv("allow_higher_compat_version", "true", 0);
    setenv("allow_glsl_extension_directive_midshader", "true", 0);
    if (!(caps & CAP_FBO_BLIT_MULTISAMPLE_FALLBACK)) {
        setenv("MESA_NO_ERROR", "1", 0);
        setenv("LIBGL_NOERROR", "1", 0);
    }
    setenv("glsl_zero_init", "false", 0);
    const char* glthread_opt = getenv("LIBRE_GLTHREAD");
    setenv("mesa_glthread", (glthread_opt && (strcmp(glthread_opt, "1") == 0 || strcasecmp(glthread_opt, "true") == 0)) ? "true" : "false", 0);
    setenv("ZINK_DESCRIPTORS", "auto", 0);

    setenv("MESA_EXTENSION_OVERRIDE",
           "+GL_EXT_texture_filter_anisotropic "
           "+GL_ARB_buffer_storage "
           "+GL_ARB_clip_control "
           "+GL_ARB_shader_draw_parameters "
           "+GL_ARB_direct_state_access "
           "+GL_ARB_vertex_attrib_binding "
           "+GL_ARB_multi_bind "
           "+GL_ARB_gpu_shader5 "
           "+GL_EXT_clip_cull_distance "
           "+GL_ARB_shader_storage_buffer_object "
           "+GL_ARB_compute_shader "
           "+GL_ARB_explicit_uniform_location "
           "+GL_ARB_multi_draw_indirect "
           "+GL_ARB_texture_query_levels "
           "+GL_ARB_conservative_depth "
           "+GL_ARB_shader_image_load_store "
           "+GL_ARB_shading_language_include "
           "+GL_ARB_polygon_offset_clamp "
           "+GL_ARB_texture_storage "
           "+GL_ARB_arrays_of_arrays "
           "+GL_ARB_clear_texture", 0);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeIsFlagshipAdreno(
        JNIEnv *env,
        jclass clazz) {
    return detect_is_flagship_adreno() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeSetupMobile(
        JNIEnv *env,
        jclass clazz,
        jboolean isAdreno,
        jboolean isMali,
        jboolean isXclipse) {
    LOGI("Activating LibreMobile Engine (Adreno=%d, Mali=%d, Xclipse=%d)",
         isAdreno, isMali, isXclipse);

    apply_common_mobile_optimizations();
    uint64_t active_caps = LibreMobile_InitCapabilitiesFromEnv();
    LOGI("LibreMobile Layer 1 active capability mask: 0x%llx", (unsigned long long)active_caps);

    const char* force_vsync = getenv("FORCE_VSYNC");
    bool vsync_forced = force_vsync && (strcmp(force_vsync, "1") == 0 || strcasecmp(force_vsync, "true") == 0);
    const char* present_mode = vsync_forced ? "fifo" : "mailbox";

    if (isAdreno) {
        bool isFlagship = detect_is_flagship_adreno();
        bool is7xx8xx = detect_is_adreno_7xx_8xx();

        LOGI("Configuring %s Snapdragon Turnip profile (7xx/8xx=%d, present=%s)",
             isFlagship ? "Flagship" : "Mid-Range", is7xx8xx, present_mode);
        setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
        unsetenv("FD_DEV_FEATURES");
        const char* existing_tu = getenv("TU_DEBUG");
        if (!existing_tu || existing_tu[0] == '\0') {
            unsetenv("TU_DEBUG");
        }
    } else if (isMali) {
        s_is_mali_gpu.store(true, std::memory_order_release);
        LOGI("Configuring MediaTek / ARM Mali-Immortalis profile (present=%s)", present_mode);
        unsetenv("FD_DEV_FEATURES");
        unsetenv("TU_DEBUG");
        setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
        setenv("ZINK_DEBUG", "compact", 0);
    } else if (isXclipse) {
        LOGI("Configuring Samsung Xclipse profile (present=%s)", present_mode);
        unsetenv("FD_DEV_FEATURES");
        unsetenv("TU_DEBUG");
        setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
        setenv("RADV_DEBUG", "nocompact", 0);
    } else {
        unsetenv("FD_DEV_FEATURES");
        unsetenv("TU_DEBUG");
        setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
    }

    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeSetupSnapdragon(
        JNIEnv *env,
        jclass clazz) {
    return Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeSetupMobile(
            env, clazz, JNI_TRUE, JNI_FALSE, JNI_FALSE);
}

extern "C" JNIEXPORT void JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeSetCapabilityMask(
        JNIEnv *env,
        jclass clazz,
        jlong mask) {
    (void)env;
    (void)clazz;
    LibreMobile_SetCapabilityMask((uint64_t)mask);
}

extern "C" JNIEXPORT jlong JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeGetActiveCapabilities(
        JNIEnv *env,
        jclass clazz) {
    (void)env;
    (void)clazz;
    return (jlong)LibreMobile_GetActiveCapabilities();
}

__attribute__((destructor))
static void libre_mobile_on_unload() {
    libre::stop_shader_cache_prewarm();
}
