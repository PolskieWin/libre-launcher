#include "libremobile.h"
#include "libregl_backend.h"
#include "fsr1_mobile.h"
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
#include <ctype.h>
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
#define GL_EXTENSIONS               0x1F03u
#define GL_NUM_EXTENSIONS           0x821Du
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
#define GL_DRAW_FRAMEBUFFER                 0x8CA9u
#define GL_DRAW_FRAMEBUFFER_BINDING         0x8CA6u
#define GL_DEPTH                            0x1801u
#define GL_STENCIL                          0x1802u

// Core GLES 3.0+ & Desktop GL capabilities
#define GL_BLEND                            0x0BE2u
#define GL_CULL_FACE                        0x0B44u
#define GL_DEPTH_TEST                       0x0B71u
#define GL_DITHER                           0x0BD0u
#define GL_POLYGON_OFFSET_FILL              0x8037u
#define GL_PRIMITIVE_RESTART_FIXED_INDEX    0x8D69u
#define GL_RASTERIZER_DISCARD               0x8C89u
#define GL_SAMPLE_ALPHA_TO_COVERAGE         0x809Eu
#define GL_SAMPLE_COVERAGE                  0x80A0u
#define GL_SAMPLE_MASK                      0x8E51u
#define GL_SCISSOR_TEST                     0x0C11u
#define GL_STENCIL_TEST                     0x0B90u

// Conditional / Desktop GL capabilities
#define GL_DEBUG_OUTPUT                     0x92E0u
#define GL_DEBUG_OUTPUT_SYNCHRONOUS         0x8242u
#define GL_SAMPLE_SHADING                   0x8C36u
#define GL_FRAMEBUFFER_SRGB                 0x8DB9u
#define GL_MULTISAMPLE                      0x809Du
#define GL_LINE_SMOOTH                      0x0B20u
#define GL_POINT_SMOOTH                     0x0B10u
#define GL_POLYGON_SMOOTH                   0x0B41u
#define GL_TEXTURE_CUBE_MAP_SEAMLESS        0x884Fu
#define GL_PROGRAM_POINT_SIZE               0x8642u
#define GL_DEPTH_CLAMP                      0x864Fu
#define GL_COLOR_LOGIC_OP                   0x0BF2u
#define GL_PRIMITIVE_RESTART                0x8F9Du
#define GL_POLYGON_OFFSET_POINT             0x2A01u
#define GL_POLYGON_OFFSET_LINE              0x2A02u
#define GL_SAMPLE_ALPHA_TO_ONE              0x809Fu
#define GL_CLIP_DISTANCE0                   0x3000u
#define GL_CLIP_DISTANCE1                   0x3001u
#define GL_CLIP_DISTANCE2                   0x3002u
#define GL_CLIP_DISTANCE3                   0x3003u
#define GL_CLIP_DISTANCE4                   0x3004u
#define GL_CLIP_DISTANCE5                   0x3005u
#define GL_CLIP_DISTANCE6                   0x3006u
#define GL_CLIP_DISTANCE7                   0x3007u

// Legacy fixed-function no-op capabilities
#define GL_TEXTURE_2D                       0x0DE1u
#define GL_ALPHA_TEST                       0x0BC0u
#define GL_FOG                              0x0B60u
#define GL_LIGHTING                         0x0B50u
#define GL_COLOR_MATERIAL                   0x0B57u
#define GL_NORMALIZE                        0x0BA1u
#define GL_RESCALE_NORMAL                   0x803Au

// Proxy texture targets & query enums
#define GL_PROXY_TEXTURE_1D                 0x8063u
#define GL_PROXY_TEXTURE_2D                 0x8064u
#define GL_PROXY_TEXTURE_3D                 0x8070u
#define GL_PROXY_TEXTURE_CUBE_MAP           0x851Bu
#define GL_PROXY_TEXTURE_2D_ARRAY           0x8C1Bu
#define GL_TEXTURE_WIDTH                    0x1000u
#define GL_TEXTURE_HEIGHT                   0x1001u
#define GL_TEXTURE_INTERNAL_FORMAT          0x1003u
#define GL_TEXTURE_DEPTH                    0x8071u
#define GL_MAX_TEXTURE_SIZE                 0x0D33u
#define GL_MAX_3D_TEXTURE_SIZE              0x8073u
#define GL_MAX_CUBE_MAP_TEXTURE_SIZE        0x851Cu
#define GL_MAX_ARRAY_TEXTURE_LAYERS         0x88FFu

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
typedef const GLubyte* (*PFNGLGETSTRINGIPROC)(GLenum, GLint);
typedef void (*PFNGLENABLEPROC)(GLenum);
typedef void (*PFNGLDISABLEPROC)(GLenum);
typedef void (*PFNGLTEXIMAGE1DPROC)(GLenum, GLint, GLint, GLsizei, GLint, GLenum, GLenum, const void*);
typedef void (*PFNGLTEXIMAGE2DPROC)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void*);
typedef void (*PFNGLTEXIMAGE3DPROC)(GLenum, GLint, GLint, GLsizei, GLsizei, GLsizei, GLint, GLenum, GLenum, const void*);
typedef void (*PFNGLGETTEXLEVELPARAMETERIVPROC)(GLenum, GLint, GLenum, GLint*);
typedef void (*PFNGLGETTEXLEVELPARAMETERFVPROC)(GLenum, GLint, GLenum, GLfloat*);
typedef void (*PFNGLBINDFRAMEBUFFERPROC)(GLenum, GLuint);
typedef void (*PFNGLDELETEFRAMEBUFFERSPROC)(GLsizei, const GLuint*);
typedef void (*PFNGLPOPATTRIBPROC)(void);
typedef void (*PFNGLDRAWELEMENTSPROC)(GLenum, GLsizei, GLenum, const void*);
typedef void (*PFNGLDRAWARRAYSPROC)(GLenum, GLint, GLsizei);
typedef void (*PFNGLDRAWELEMENTSBASEVERTEXPROC)(GLenum, GLsizei, GLenum, const void*, GLint);
typedef void (*PFNGLDRAWELEMENTSINDIRECTPROC)(GLenum, GLenum, const void*);
typedef void (*PFNGLDRAWARRAYSINDIRECTPROC)(GLenum, const void*);
typedef void (*PFNGLMULTIDRAWELEMENTSPROC)(GLenum, const GLsizei*, GLenum, const void* const*, GLsizei);
typedef void (*PFNGLMULTIDRAWARRAYSPROC)(GLenum, const GLint*, const GLsizei*, GLsizei);
typedef void (*PFNGLMULTIDRAWELEMENTSBASEVERTEXPROC)(GLenum, const GLsizei*, GLenum, const void* const*, GLsizei, const GLint*);
typedef void (*PFNGLMULTIDRAWELEMENTSINDIRECTPROC)(GLenum, GLenum, const void*, GLsizei, GLsizei);
typedef void (*PFNGLMULTIDRAWARRAYSINDIRECTPROC)(GLenum, const void*, GLsizei, GLsizei);
typedef EGLBoolean (*PFNEGLMAKECURRENTPROC)(EGLDisplay, EGLSurface, EGLSurface, EGLContext);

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

static void* resolve_real_gl_symbol(const char* name);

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
static PFNGLGETSTRINGIPROC s_real_glGetStringi = NULL;
static PFNGLENABLEPROC s_real_glEnable = NULL;
static PFNGLDISABLEPROC s_real_glDisable = NULL;
static PFNGLTEXIMAGE1DPROC s_real_glTexImage1D = NULL;
static PFNGLTEXIMAGE2DPROC s_real_glTexImage2D = NULL;
static PFNGLTEXIMAGE3DPROC s_real_glTexImage3D = NULL;
static PFNGLGETTEXLEVELPARAMETERIVPROC s_real_glGetTexLevelParameteriv = NULL;
static PFNGLGETTEXLEVELPARAMETERFVPROC s_real_glGetTexLevelParameterfv = NULL;
static PFNGLBINDFRAMEBUFFERPROC s_real_glBindFramebuffer = NULL;
static PFNGLDELETEFRAMEBUFFERSPROC s_real_glDeleteFramebuffers = NULL;
static PFNGLPOPATTRIBPROC s_real_glPopAttrib = NULL;
typedef void (*PFNGLVIEWPORTPROC)(GLint, GLint, GLsizei, GLsizei);
static PFNGLVIEWPORTPROC s_real_glViewport = NULL;
static PFNGLDRAWELEMENTSPROC s_real_glDrawElements = NULL;
static PFNGLDRAWARRAYSPROC s_real_glDrawArrays = NULL;
static PFNGLDRAWELEMENTSBASEVERTEXPROC s_real_glDrawElementsBaseVertex = NULL;
static PFNGLDRAWELEMENTSINDIRECTPROC s_real_glDrawElementsIndirect = NULL;
static PFNGLDRAWARRAYSINDIRECTPROC s_real_glDrawArraysIndirect = NULL;
static PFNGLMULTIDRAWELEMENTSPROC s_real_glMultiDrawElements = NULL;
static PFNGLMULTIDRAWARRAYSPROC s_real_glMultiDrawArrays = NULL;
static PFNGLMULTIDRAWELEMENTSBASEVERTEXPROC s_real_glMultiDrawElementsBaseVertex = NULL;
static PFNGLMULTIDRAWELEMENTSINDIRECTPROC s_real_glMultiDrawElementsIndirect = NULL;
static PFNGLMULTIDRAWARRAYSINDIRECTPROC s_real_glMultiDrawArraysIndirect = NULL;
static PFNEGLMAKECURRENTPROC s_real_eglMakeCurrent = NULL;
static std::atomic<bool> s_disable_multidraw{false};
static std::atomic<bool> s_user_config_logged{false};
static std::atomic<bool> s_is_mali_gpu{false};
static std::atomic<bool> s_is_adreno_gpu{false};
static std::atomic<bool> s_is_xclipse_gpu{false};
static std::atomic<bool> s_backend_is_desktop_gl{false};
static pthread_mutex_t s_gl_state_mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t s_egl_mutex = PTHREAD_MUTEX_INITIALIZER;

static pthread_once_t s_allow_finish_once = PTHREAD_ONCE_INIT;
static bool s_allow_finish_value = false;
static pthread_once_t s_uncapped_once = PTHREAD_ONCE_INIT;
static bool s_uncapped_value = true;

static void init_allow_finish_once() {
    const char* allow_finish = getenv("LIBRE_ALLOW_GLFINISH");
    s_allow_finish_value = allow_finish && (strcmp(allow_finish, "1") == 0 || strcasecmp(allow_finish, "true") == 0);
}

static void init_uncapped_once() {
    const char* force_vsync = getenv("FORCE_VSYNC");
    const char* uncapped = getenv("LIBRE_UNCAPPED_FPS");
    bool vsync_forced = force_vsync && (strcmp(force_vsync, "1") == 0 || strcasecmp(force_vsync, "true") == 0);
    s_uncapped_value = !vsync_forced && uncapped && (strcmp(uncapped, "1") == 0 || strcasecmp(uncapped, "true") == 0);
}

static uint32_t s_gl_state_epoch = 1;
static thread_local uint32_t t_cap_epoch = 0;
static thread_local uint32_t t_cap_known = 0;
static thread_local uint32_t t_cap_enabled = 0;
static thread_local GLuint t_bound_draw_fbo = 0;
static thread_local bool t_draw_fbo_tracked = false;

static int64_t s_adpf_ema_ns = 0;
static int s_adpf_up_streak = 0;
static int s_adpf_down_streak = 0;

static int cap_shadow_bit(GLenum cap) {
    // Non-indexed global enable/disable capabilities only.
    // GL_BLEND and GL_SCISSOR_TEST are intentionally excluded because
    // glEnablei/glDisablei can modify them per draw buffer / viewport.
    switch (cap) {
        case GL_CULL_FACE:                   return 0;
        case GL_DEPTH_TEST:                  return 1;
        case GL_DITHER:                      return 2;
        case GL_POLYGON_OFFSET_FILL:         return 3;
        case GL_PRIMITIVE_RESTART_FIXED_INDEX: return 4;
        case GL_RASTERIZER_DISCARD:          return 5;
        case GL_SAMPLE_ALPHA_TO_COVERAGE:    return 6;
        case GL_SAMPLE_COVERAGE:             return 7;
        case GL_SAMPLE_MASK:                 return 8;
        case GL_STENCIL_TEST:                return 9;
        case GL_PRIMITIVE_RESTART:
            return s_backend_is_desktop_gl.load(std::memory_order_acquire) ? 10 : 4;
        case GL_FRAMEBUFFER_SRGB:            return 11;
        case GL_DEPTH_CLAMP:                 return 12;
        case GL_COLOR_LOGIC_OP:              return 13;
        case GL_PROGRAM_POINT_SIZE:          return 14;
        case GL_TEXTURE_CUBE_MAP_SEAMLESS:   return 15;
        case GL_MULTISAMPLE:                 return 16;
        case GL_LINE_SMOOTH:                 return 17;
        default:                             return -1;
    }
}

static void sync_cap_shadow_epoch() {
    uint32_t epoch = __atomic_load_n(&s_gl_state_epoch, __ATOMIC_ACQUIRE);
    if (t_cap_epoch != epoch) {
        t_cap_epoch = epoch;
        t_cap_known = 0;
        t_cap_enabled = 0;
    }
}

static int64_t adpf_target_for_duration(int64_t dur_ns, bool uncapped) {
    if (dur_ns <= 4200000LL) return 4166666LL;
    if (dur_ns <= 6200000LL) return 6060606LL;
    if (dur_ns <= 7200000LL) return 6944444LL;
    if (dur_ns <= 9000000LL) return 8333333LL;
    if (uncapped || dur_ns <= 18000000LL) return 16666667LL;
    return 33333333LL;
}

struct GlBackendCaps {
    bool is_gles;
    bool is_desktop_gl;
    int major_version;
    int minor_version;
    bool has_khr_debug;
    bool has_srgb_write_ctrl;
    bool has_depth_clamp;
    bool has_clip_cull_dist;
    bool has_sample_shading;
    GLint max_texture_size;
    GLint max_3d_texture_size;
    GLint max_cube_map_size;
    GLint max_array_layers;
};

static GlBackendCaps s_backend_caps = {
    true, false, 3, 0, false, false, false, false, false,
    16384, 2048, 16384, 256
};
static bool s_backend_caps_probed = false;

struct ProxyTexState {
    GLint level;
    GLint width;
    GLint height;
    GLint depth;
    GLint internal_format;
};

static constexpr size_t kProxySlotCount = 5;
static ProxyTexState s_proxy_tex[kProxySlotCount] = {};

static constexpr size_t kMaxLoggedUnhandledCaps = 64;
static GLenum s_unhandled_caps[kMaxLoggedUnhandledCaps] = {};
static size_t s_unhandled_cap_count = 0;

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
    uint64_t caps = s_capability_mask.load(std::memory_order_acquire);
    const char* mask_env = getenv("LIBREMOBILE_CAP_MASK");
    if (mask_env && mask_env[0] != '\0') {
        char* endptr = NULL;
        unsigned long long parsed = strtoull(mask_env, &endptr, 0);
        if (endptr != mask_env) {
            caps |= (uint64_t)parsed;
        }
    }
    const char* prec_env = getenv("LIBREMOBILE_GLSL_PRECISION");
    if (prec_env && prec_env[0] != '\0') {
        if (strcmp(prec_env, "0") == 0 || strcasecmp(prec_env, "false") == 0) {
            caps &= ~CAP_AUTO_GLSL_PRECISION;
        } else if (strcmp(prec_env, "1") == 0 || strcasecmp(prec_env, "true") == 0) {
            caps |= CAP_AUTO_GLSL_PRECISION;
        }
    }
    s_capability_mask.store(caps, std::memory_order_release);
    return caps;
}

static bool env_is_truthy(const char* val) {
    return val && (strcmp(val, "1") == 0 || strcasecmp(val, "true") == 0);
}

static void init_user_settings_from_env(bool force_log) {
    bool disable_md = env_is_truthy(getenv("LIBREMOBILE_DISABLE_MULTIDRAW")) ||
                      env_is_truthy(getenv("LIBREGL_DISABLE_MULTIDRAW"));
    s_disable_multidraw.store(disable_md, std::memory_order_release);

    bool expected = false;
    if (force_log || s_user_config_logged.compare_exchange_strong(
            expected, true, std::memory_order_acq_rel, std::memory_order_relaxed)) {
        const char* gl_override = getenv("LIBREMOBILE_GL_VERSION_OVERRIDE");
        if (!gl_override || gl_override[0] == '\0') {
            gl_override = getenv("MESA_GL_VERSION_OVERRIDE");
        }
        if (!gl_override || gl_override[0] == '\0') {
            gl_override = "auto";
        }
        libre::Fsr1Config fsr = libre::fsr1_read_config_from_env();
        uint64_t caps = s_capability_mask.load(std::memory_order_acquire);
        bool glsl_prec = (caps & CAP_AUTO_GLSL_PRECISION) != 0;
        const char* sf_env = getenv("MESA_DISK_CACHE_SINGLE_FILE");
        const char* dis_env = getenv("MESA_DISK_CACHE_DISABLE");
        const char* sdis_env = getenv("MESA_SHADER_CACHE_DISABLE");
        bool cache_disabled = env_is_truthy(dis_env) || env_is_truthy(sdis_env);
        bool single_file = !cache_disabled && (!sf_env || sf_env[0] == '\0' || env_is_truthy(sf_env));
        LOGI("[LibreMobile] gl_override=%s, disable_multidraw=%d, fsr1=%d, sharpness=%.2f, scale=%d%%, glsl_precision=%d, single_file_cache=%d",
             gl_override, disable_md ? 1 : 0, fsr.enabled ? 1 : 0, fsr.sharpness,
             fsr.scale_percent, glsl_prec ? 1 : 0, single_file ? 1 : 0);
    }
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
    if (handle && handle != __atomic_load_n(&s_current_egl_handle, __ATOMIC_ACQUIRE)) {
        pthread_mutex_lock(&s_egl_mutex);
        if (handle != s_current_egl_handle) {
            __atomic_store_n(&s_current_egl_handle, handle, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glGetError, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glGetFloatv, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDispatchCompute, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glMemoryBarrier, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glBlitFramebuffer, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glLineWidth, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glPolygonOffset, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glShaderSource, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glGetShaderiv, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glGetIntegerv, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glInvalidateFramebuffer, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glFlush, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glFinish, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glGetStringi, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glEnable, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDisable, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glTexImage1D, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glTexImage2D, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glTexImage3D, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glGetTexLevelParameteriv, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glGetTexLevelParameterfv, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glBindFramebuffer, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDeleteFramebuffers, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glPopAttrib, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glViewport, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDrawElements, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDrawArrays, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDrawElementsBaseVertex, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDrawElementsIndirect, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glDrawArraysIndirect, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glMultiDrawElements, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glMultiDrawArrays, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glMultiDrawElementsBaseVertex, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glMultiDrawElementsIndirect, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_glMultiDrawArraysIndirect, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_real_eglMakeCurrent, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_backend_caps_probed, false, __ATOMIC_RELEASE);
            s_backend_is_desktop_gl.store(false, std::memory_order_release);
            uint32_t new_epoch = __atomic_add_fetch(&s_gl_state_epoch, 1u, __ATOMIC_RELEASE);
            PFNEGLGETPROCADDRESSPROC egpa = (PFNEGLGETPROCADDRESSPROC)dlsym(handle, "eglGetProcAddress");
            if (egpa && egpa != (PFNEGLGETPROCADDRESSPROC)&eglGetProcAddress && egpa != (PFNEGLGETPROCADDRESSPROC)&libre_eglGetProcAddress) {
                s_real_eglGetProcAddress = egpa;
            }
            PFNGLGETSTRINGPROC glgs = (PFNGLGETSTRINGPROC)dlsym(handle, "glGetString");
            if (glgs && glgs != (PFNGLGETSTRINGPROC)&glGetString && glgs != (PFNGLGETSTRINGPROC)&libre_glGetString) {
                s_real_glGetString = glgs;
            }
            libre_gl_backend_set_resolver(resolve_real_gl_symbol, new_epoch, false);
            libre_gl_backend_invalidate_all();
        }
        pthread_mutex_unlock(&s_egl_mutex);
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
    if (!ptr) {
        static const char* const kGlCandidates[] = {
            "libGL.so", "libGL.so.1", "libGLESv3.so", "libGLESv2.so"
        };
        for (size_t i = 0; i < sizeof(kGlCandidates) / sizeof(kGlCandidates[0]); ++i) {
            void* h = dlopen(kGlCandidates[i], RTLD_NOLOAD);
            if (!h) continue;
            ptr = dlsym(h, name);
            if (ptr) break;
        }
    }
    if (!ptr) {
        ptr = dlsym(RTLD_NEXT, name);
    }
    return ptr;
}

static bool is_libre_mobile_active() {
    if (s_libre_mobile_active) return true;
    const char* lm = getenv("LIBRE_MOBILE_ACTIVE");
    if (lm != NULL && (strcmp(lm, "1") == 0 || strcasecmp(lm, "true") == 0)) {
        s_libre_mobile_active = true;
        return true;
    }
    return false;
}

static bool has_extension_token(const char* ext_list, const char* ext) {
    if (!ext_list || !ext || !ext[0]) return false;
    size_t ext_len = strlen(ext);
    const char* p = ext_list;
    while ((p = strstr(p, ext)) != NULL) {
        bool left_ok = (p == ext_list || p[-1] == ' ' || p[-1] == '\t');
        char right = p[ext_len];
        bool right_ok = (right == '\0' || right == ' ' || right == '\t');
        if (left_ok && right_ok) return true;
        p += ext_len;
    }
    return false;
}

static void parse_gl_version(const char* ver, int* out_major, int* out_minor) {
    *out_major = 0;
    *out_minor = 0;
    if (!ver) return;
    const char* p = ver;
    while (*p != '\0' && (*p < '0' || *p > '9')) ++p;
    if (*p == '\0') return;
    int major = 0;
    int minor = 0;
    if (sscanf(p, "%d.%d", &major, &minor) >= 1) {
        *out_major = major;
        *out_minor = minor;
    }
}

static void query_real_ext_flags(bool is_gles,
                                 bool* has_khr_debug,
                                 bool* has_srgb_write_ctrl,
                                 bool* has_depth_clamp,
                                 bool* has_clip_cull_dist,
                                 bool* has_sample_shading) {
    *has_khr_debug = false;
    *has_srgb_write_ctrl = false;
    *has_depth_clamp = false;
    *has_clip_cull_dist = false;
    *has_sample_shading = false;

    if (!s_real_glGetIntegerv) {
        s_real_glGetIntegerv = (PFNGLGETINTEGERVPROC)resolve_real_gl_symbol("glGetIntegerv");
    }
    if (!s_real_glGetStringi) {
        s_real_glGetStringi = (PFNGLGETSTRINGIPROC)resolve_real_gl_symbol("glGetStringi");
    }

    GLint num_exts = 0;
    if (s_real_glGetIntegerv && s_real_glGetStringi) {
        s_real_glGetIntegerv(GL_NUM_EXTENSIONS, &num_exts);
        if (num_exts > 0) {
            for (GLint i = 0; i < num_exts; ++i) {
                const char* ext = (const char*)s_real_glGetStringi(GL_EXTENSIONS, i);
                if (!ext) continue;
                if (strcmp(ext, "GL_KHR_debug") == 0) *has_khr_debug = true;
                else if (strcmp(ext, "GL_EXT_sRGB_write_control") == 0 ||
                         strcmp(ext, "GL_ARB_framebuffer_sRGB") == 0 ||
                         strcmp(ext, "GL_EXT_framebuffer_sRGB") == 0) *has_srgb_write_ctrl = true;
                else if (strcmp(ext, "GL_EXT_depth_clamp") == 0 ||
                         strcmp(ext, "GL_ARB_depth_clamp") == 0) *has_depth_clamp = true;
                else if (strcmp(ext, "GL_EXT_clip_cull_distance") == 0 ||
                         strcmp(ext, "GL_ANGLE_clip_cull_distance") == 0) *has_clip_cull_dist = true;
                else if (strcmp(ext, "GL_OES_sample_shading") == 0 ||
                         strcmp(ext, "GL_ARB_sample_shading") == 0) *has_sample_shading = true;
            }
            return;
        }
    }

    if (is_gles && num_exts <= 0 && s_real_glGetString) {
        const char* ext_str = (const char*)s_real_glGetString(GL_EXTENSIONS);
        if (ext_str && ext_str[0] != '\0') {
            if (has_extension_token(ext_str, "GL_KHR_debug")) *has_khr_debug = true;
            if (has_extension_token(ext_str, "GL_EXT_sRGB_write_control") ||
                has_extension_token(ext_str, "GL_ARB_framebuffer_sRGB") ||
                has_extension_token(ext_str, "GL_EXT_framebuffer_sRGB")) *has_srgb_write_ctrl = true;
            if (has_extension_token(ext_str, "GL_EXT_depth_clamp") ||
                has_extension_token(ext_str, "GL_ARB_depth_clamp")) *has_depth_clamp = true;
            if (has_extension_token(ext_str, "GL_EXT_clip_cull_distance") ||
                has_extension_token(ext_str, "GL_ANGLE_clip_cull_distance")) *has_clip_cull_dist = true;
            if (has_extension_token(ext_str, "GL_OES_sample_shading") ||
                has_extension_token(ext_str, "GL_ARB_sample_shading")) *has_sample_shading = true;
        }
    }
}

static bool is_mobileglues_env_or_loaded() {
    const char* backend = getenv("LIBRE_SODIUM_BACKEND");
    if (backend && strcasecmp(backend, "mobileglues") == 0) return true;
    if (dlopen("libmobileglues.so", RTLD_NOLOAD) != NULL) return true;
    const char* libgl_gles = getenv("LIBGL_GLES");
    if (libgl_gles && strcasestr(libgl_gles, "mobileglues") != NULL) return true;
    const char* libgl_egl = getenv("LIBGL_EGL");
    if (libgl_egl && strcasestr(libgl_egl, "mobileglues") != NULL) return true;
    return false;
}

static void ensure_initialized();

static GlBackendCaps get_backend_caps() {
    if (__atomic_load_n(&s_backend_caps_probed, __ATOMIC_ACQUIRE)) {
        return s_backend_caps;
    }

    ensure_initialized();
    refresh_egl_handles();

    pthread_mutex_lock(&s_gl_state_mutex);
    if (__atomic_load_n(&s_backend_caps_probed, __ATOMIC_RELAXED)) {
        GlBackendCaps cached = s_backend_caps;
        pthread_mutex_unlock(&s_gl_state_mutex);
        return cached;
    }

    GlBackendCaps caps = {
        true, false, 3, 0, false, false, false, false, false,
        16384, 2048, 16384, 256
    };

    if (!s_real_glGetString) {
        void* fn = resolve_real_gl_symbol("glGetString");
        if (fn && fn != (void*)&glGetString && fn != (void*)&libre_glGetString) {
            s_real_glGetString = (PFNGLGETSTRINGPROC)fn;
        }
    }

    const char* ver = s_real_glGetString ? (const char*)s_real_glGetString(GL_VERSION) : NULL;
    if (!ver || ver[0] == '\0') {
        pthread_mutex_unlock(&s_gl_state_mutex);
        return caps;
    }

    const char* renderer = s_real_glGetString ? (const char*)s_real_glGetString(GL_RENDERER) : NULL;

    bool is_mg = is_mobileglues_env_or_loaded() ||
                 (ver && strcasestr(ver, "MobileGlues") != NULL) ||
                 (renderer && strcasestr(renderer, "MobileGlues") != NULL);
    bool is_gles = is_mg ||
                   (ver && strcasestr(ver, "OpenGL ES") != NULL) ||
                   (renderer && strcasestr(renderer, "ANGLE") != NULL);
    bool is_desktop_gl = !is_gles && (ver && ver[0] != '\0');

    int major = 0;
    int minor = 0;
    parse_gl_version(ver, &major, &minor);

    bool ext_khr_debug = false;
    bool ext_srgb_write_ctrl = false;
    bool ext_depth_clamp = false;
    bool ext_clip_cull_dist = false;
    bool ext_sample_shading = false;
    query_real_ext_flags(is_gles, &ext_khr_debug, &ext_srgb_write_ctrl,
                         &ext_depth_clamp, &ext_clip_cull_dist, &ext_sample_shading);

    caps.is_gles = is_gles;
    caps.is_desktop_gl = is_desktop_gl;
    caps.major_version = major;
    caps.minor_version = minor;
    caps.has_khr_debug = (is_desktop_gl && (major > 4 || (major == 4 && minor >= 3))) ||
                         (is_gles && !is_mg && (major > 3 || (major == 3 && minor >= 2))) ||
                         (!is_mg && ext_khr_debug);
    caps.has_sample_shading = (is_desktop_gl && major >= 4) ||
                              (is_gles && !is_mg && (major > 3 || (major == 3 && minor >= 2))) ||
                              (!is_mg && ext_sample_shading);
    caps.has_srgb_write_ctrl = is_desktop_gl || (!is_mg && ext_srgb_write_ctrl);
    caps.has_depth_clamp = is_desktop_gl || (!is_mg && ext_depth_clamp);
    caps.has_clip_cull_dist = is_desktop_gl || (!is_mg && ext_clip_cull_dist);

    if (!s_real_glGetIntegerv) {
        s_real_glGetIntegerv = (PFNGLGETINTEGERVPROC)resolve_real_gl_symbol("glGetIntegerv");
    }
    if (s_real_glGetIntegerv) {
        GLint val = 0;
        s_real_glGetIntegerv(GL_MAX_TEXTURE_SIZE, &val);
        caps.max_texture_size = (val > 0) ? val : 16384;

        val = 0;
        s_real_glGetIntegerv(GL_MAX_3D_TEXTURE_SIZE, &val);
        caps.max_3d_texture_size = (val > 0) ? val : 2048;

        val = 0;
        s_real_glGetIntegerv(GL_MAX_CUBE_MAP_TEXTURE_SIZE, &val);
        caps.max_cube_map_size = (val > 0) ? val : caps.max_texture_size;

        val = 0;
        s_real_glGetIntegerv(GL_MAX_ARRAY_TEXTURE_LAYERS, &val);
        caps.max_array_layers = (val > 0) ? val : 256;
    }

    s_backend_caps = caps;
    s_backend_is_desktop_gl.store(caps.is_desktop_gl, std::memory_order_release);
    __atomic_store_n(&s_backend_caps_probed, true, __ATOMIC_RELEASE);
    uint32_t cur_epoch = __atomic_load_n(&s_gl_state_epoch, __ATOMIC_ACQUIRE);
    libre_gl_backend_set_resolver(resolve_real_gl_symbol, cur_epoch, caps.is_desktop_gl);
    pthread_mutex_unlock(&s_gl_state_mutex);
    return caps;
}

static void log_unhandled_cap_once(GLenum cap, bool enable) {
    bool should_log = false;
    pthread_mutex_lock(&s_gl_state_mutex);
    bool seen = false;
    for (size_t i = 0; i < s_unhandled_cap_count; ++i) {
        if (s_unhandled_caps[i] == cap) {
            seen = true;
            break;
        }
    }
    if (!seen && s_unhandled_cap_count < kMaxLoggedUnhandledCaps) {
        s_unhandled_caps[s_unhandled_cap_count++] = cap;
        should_log = true;
    }
    pthread_mutex_unlock(&s_gl_state_mutex);

    if (should_log) {
        LOGW("gl%s: ignoring unhandled capability 0x%04x", enable ? "Enable" : "Disable", cap);
    }
}

static PFNGLENABLEPROC resolve_real_glEnable() {
    PFNGLENABLEPROC fn = __atomic_load_n(&s_real_glEnable, __ATOMIC_ACQUIRE);
    if (fn) return fn;
    ensure_initialized();
    refresh_egl_handles();
    PFNGLENABLEPROC resolved = (PFNGLENABLEPROC)resolve_real_gl_symbol("glEnable");
    if (resolved && resolved != &libre_glEnable) {
        __atomic_store_n(&s_real_glEnable, resolved, __ATOMIC_RELEASE);
        return resolved;
    }
    return NULL;
}

static PFNGLDISABLEPROC resolve_real_glDisable() {
    PFNGLDISABLEPROC fn = __atomic_load_n(&s_real_glDisable, __ATOMIC_ACQUIRE);
    if (fn) return fn;
    ensure_initialized();
    refresh_egl_handles();
    PFNGLDISABLEPROC resolved = (PFNGLDISABLEPROC)resolve_real_gl_symbol("glDisable");
    if (resolved && resolved != &libre_glDisable) {
        __atomic_store_n(&s_real_glDisable, resolved, __ATOMIC_RELEASE);
        return resolved;
    }
    return NULL;
}

static void handle_gl_cap_toggle(GLenum cap, bool enable) {
    PFNGLENABLEPROC real_fn = enable ? resolve_real_glEnable() : resolve_real_glDisable();
    if (!is_libre_mobile_active()) {
        if (real_fn) real_fn(cap);
        return;
    }

    const int bit = cap_shadow_bit(cap);
    uint32_t bit_mask = 0;
    if (bit >= 0) {
        sync_cap_shadow_epoch();
        bit_mask = (1u << (unsigned int)bit);
        if ((t_cap_known & bit_mask) != 0 &&
            (((t_cap_enabled & bit_mask) != 0) == enable)) {
            return;
        }
    }

    const GlBackendCaps caps = get_backend_caps();
    bool forwarded = false;

    switch (cap) {
        // Core GLES 3.0+ & Desktop GL capabilities
        case GL_BLEND:
        case GL_CULL_FACE:
        case GL_DEPTH_TEST:
        case GL_DITHER:
        case GL_POLYGON_OFFSET_FILL:
        case GL_PRIMITIVE_RESTART_FIXED_INDEX:
        case GL_RASTERIZER_DISCARD:
        case GL_SAMPLE_ALPHA_TO_COVERAGE:
        case GL_SAMPLE_COVERAGE:
        case GL_SAMPLE_MASK:
        case GL_SCISSOR_TEST:
        case GL_STENCIL_TEST:
            if (real_fn) {
                real_fn(cap);
                forwarded = true;
            }
            break;

        // Map desktop GL_PRIMITIVE_RESTART cleanly on GLES
        case GL_PRIMITIVE_RESTART:
            if (real_fn) {
                real_fn(caps.is_desktop_gl ? GL_PRIMITIVE_RESTART : GL_PRIMITIVE_RESTART_FIXED_INDEX);
                forwarded = true;
            }
            break;

        // Extension/version-gated capabilities
        case GL_DEBUG_OUTPUT:
        case GL_DEBUG_OUTPUT_SYNCHRONOUS:
            if (caps.has_khr_debug && real_fn) {
                real_fn(cap);
                forwarded = true;
            }
            break;

        case GL_SAMPLE_SHADING:
            if (caps.has_sample_shading && real_fn) {
                real_fn(cap);
                forwarded = true;
            }
            break;

        case GL_FRAMEBUFFER_SRGB:
            if (caps.has_srgb_write_ctrl && real_fn) {
                real_fn(cap);
                forwarded = true;
            }
            break;

        case GL_DEPTH_CLAMP:
            if (caps.has_depth_clamp && real_fn) {
                real_fn(cap);
                forwarded = true;
            }
            break;

        case GL_CLIP_DISTANCE0:
        case GL_CLIP_DISTANCE1:
        case GL_CLIP_DISTANCE2:
        case GL_CLIP_DISTANCE3:
        case GL_CLIP_DISTANCE4:
        case GL_CLIP_DISTANCE5:
        case GL_CLIP_DISTANCE6:
        case GL_CLIP_DISTANCE7:
            if (caps.has_clip_cull_dist && real_fn) {
                real_fn(cap);
                forwarded = true;
            }
            break;

        // Desktop-only capabilities (clean no-op on GLES)
        case GL_MULTISAMPLE:
        case GL_LINE_SMOOTH:
        case GL_TEXTURE_CUBE_MAP_SEAMLESS:
        case GL_PROGRAM_POINT_SIZE:
        case GL_COLOR_LOGIC_OP:
        case GL_POLYGON_OFFSET_POINT:
        case GL_POLYGON_OFFSET_LINE:
        case GL_SAMPLE_ALPHA_TO_ONE:
            if (caps.is_desktop_gl && real_fn) {
                real_fn(cap);
                forwarded = true;
            }
            break;

        // Legacy fixed-function no-op capabilities
        case GL_POINT_SMOOTH:
        case GL_POLYGON_SMOOTH:
        case GL_TEXTURE_2D:
        case GL_ALPHA_TEST:
        case GL_FOG:
        case GL_LIGHTING:
        case GL_COLOR_MATERIAL:
        case GL_NORMALIZE:
        case GL_RESCALE_NORMAL:
            break;

        default:
            log_unhandled_cap_once(cap, enable);
            return;
    }

    if (bit >= 0 && (forwarded || real_fn != NULL)) {
        t_cap_known |= bit_mask;
        if (enable) t_cap_enabled |= bit_mask;
        else t_cap_enabled &= ~bit_mask;
    }
}

static int proxy_slot_index(GLenum target) {
    switch (target) {
        case GL_PROXY_TEXTURE_1D: return 0;
        case GL_PROXY_TEXTURE_2D: return 1;
        case GL_PROXY_TEXTURE_3D: return 2;
        case GL_PROXY_TEXTURE_CUBE_MAP: return 3;
        case GL_PROXY_TEXTURE_2D_ARRAY: return 4;
        default: return -1;
    }
}

static void store_proxy_tex_state(GLenum target, GLint level, GLint internalformat,
                                  GLsizei width, GLsizei height, GLsizei depth, GLint border) {
    int slot = proxy_slot_index(target);
    if (slot < 0) return;

    GlBackendCaps caps = get_backend_caps();
    GLint max_tex = caps.max_texture_size > 0 ? caps.max_texture_size : 16384;
    GLint max_3d = caps.max_3d_texture_size > 0 ? caps.max_3d_texture_size : 2048;
    GLint max_cube = caps.max_cube_map_size > 0 ? caps.max_cube_map_size : max_tex;
    GLint max_layers = caps.max_array_layers > 0 ? caps.max_array_layers : 256;

    bool valid = (border == 0 && level >= 0 && level < 31 &&
                  width > 0 && height > 0 && depth > 0);
    if (valid) {
        switch (target) {
            case GL_PROXY_TEXTURE_1D:
                valid = (width <= (max_tex >> level));
                break;
            case GL_PROXY_TEXTURE_2D:
                valid = (width <= (max_tex >> level) && height <= (max_tex >> level));
                break;
            case GL_PROXY_TEXTURE_CUBE_MAP:
                valid = (width <= (max_cube >> level) && height <= (max_cube >> level) && width == height);
                break;
            case GL_PROXY_TEXTURE_3D:
                valid = (width <= (max_3d >> level) && height <= (max_3d >> level) && depth <= (max_3d >> level));
                break;
            case GL_PROXY_TEXTURE_2D_ARRAY:
                valid = (width <= (max_tex >> level) && height <= (max_tex >> level) && depth <= max_layers);
                break;
            default:
                valid = false;
                break;
        }
    }

    pthread_mutex_lock(&s_gl_state_mutex);
    if (valid) {
        s_proxy_tex[slot] = { level, width, height, depth, internalformat };
    } else {
        s_proxy_tex[slot] = { level, 0, 0, 0, 0 };
    }
    pthread_mutex_unlock(&s_gl_state_mutex);
}

static bool query_proxy_tex_param(GLenum target, GLint level, GLenum pname, GLint* out_val) {
    int slot = proxy_slot_index(target);
    if (slot < 0) return false;

    pthread_mutex_lock(&s_gl_state_mutex);
    ProxyTexState st = s_proxy_tex[slot];
    pthread_mutex_unlock(&s_gl_state_mutex);

    GLint val = 0;
    if (level >= 0 && level == st.level) {
        switch (pname) {
            case GL_TEXTURE_WIDTH: val = st.width; break;
            case GL_TEXTURE_HEIGHT: val = st.height; break;
            case GL_TEXTURE_DEPTH: val = st.depth; break;
            case GL_TEXTURE_INTERNAL_FORMAT: val = st.internal_format; break;
            default: val = 0; break;
        }
    }
    if (out_val) *out_val = val;
    return true;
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
    if (s_capability_mask.load(std::memory_order_acquire) & CAP_POLYGON_OFFSET_FIX) {
        if (units != 0.0f && fabsf(units) < 2.0f) {
            units = (units < 0.0f) ? -2.0f : 2.0f;
        }
    }
    if (libre_gl_backend_is_active()) {
        libre_gl_backend_polygon_offset(factor, units);
        return;
    }
    if (!s_real_glPolygonOffset) {
        s_real_glPolygonOffset = (PFNGLPOLYGONOFFSETPROC)resolve_real_gl_symbol("glPolygonOffset");
    }
    if (!s_real_glPolygonOffset) return;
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
    bool force_core_330 = (caps & CAP_FORCE_CORE_PROFILE_330) != 0;
    // Mesa desktop GL natively supports mid-shader #extension via allow_glsl_extension_directive_midshader
    if ((caps & CAP_AUTO_GLSL_PRECISION) == 0 || count <= 0 || !string ||
        (!force_core_330 && s_backend_is_desktop_gl.load(std::memory_order_acquire))) {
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
    pthread_once(&s_allow_finish_once, init_allow_finish_once);
    bool downgrade_tbdr = s_is_mali_gpu.load(std::memory_order_acquire) ||
                          (libre_gl_backend_is_active() && s_is_adreno_gpu.load(std::memory_order_acquire));
    if (downgrade_tbdr && !s_allow_finish_value) {
        PFNGLFLUSHPROC flush_fn = __atomic_load_n(&s_real_glFlush, __ATOMIC_ACQUIRE);
        if (!flush_fn) {
            void* fn = resolve_real_gl_symbol("glFlush");
            if (fn) {
                flush_fn = (PFNGLFLUSHPROC)fn;
                __atomic_store_n(&s_real_glFlush, flush_fn, __ATOMIC_RELEASE);
            }
        }
        if (flush_fn) flush_fn();
        return;
    }
    PFNGLFINISHPROC finish_fn = __atomic_load_n(&s_real_glFinish, __ATOMIC_ACQUIRE);
    if (!finish_fn) {
        void* fn = resolve_real_gl_symbol("glFinish");
        if (fn && fn != (void*)&libre_cap_glFinish) {
            finish_fn = (PFNGLFINISHPROC)fn;
            __atomic_store_n(&s_real_glFinish, finish_fn, __ATOMIC_RELEASE);
        }
    }
    if (finish_fn) finish_fn();
}

static void tbdr_invalidate_default_depth_stencil(void) {
    bool is_tbdr = (s_is_mali_gpu.load(std::memory_order_acquire) ||
                    s_is_adreno_gpu.load(std::memory_order_acquire)) &&
                   !s_is_xclipse_gpu.load(std::memory_order_acquire);
    if (!is_tbdr) return;
    PFNGLINVALIDATEFRAMEBUFFERPROC inv_fn = __atomic_load_n(&s_real_glInvalidateFramebuffer, __ATOMIC_ACQUIRE);
    if (!inv_fn) {
        inv_fn = (PFNGLINVALIDATEFRAMEBUFFERPROC)resolve_real_gl_symbol("glInvalidateFramebuffer");
        if (inv_fn) __atomic_store_n(&s_real_glInvalidateFramebuffer, inv_fn, __ATOMIC_RELEASE);
    }
    if (!inv_fn) return;
    GLint draw_fbo = -1;
    if (t_draw_fbo_tracked) {
        draw_fbo = (GLint)t_bound_draw_fbo;
    } else {
        PFNGLGETINTEGERVPROC gi_fn = __atomic_load_n(&s_real_glGetIntegerv, __ATOMIC_ACQUIRE);
        if (!gi_fn) {
            gi_fn = (PFNGLGETINTEGERVPROC)resolve_real_gl_symbol("glGetIntegerv");
            if (gi_fn) __atomic_store_n(&s_real_glGetIntegerv, gi_fn, __ATOMIC_RELEASE);
        }
        if (gi_fn) {
            gi_fn(GL_DRAW_FRAMEBUFFER_BINDING, &draw_fbo);
        }
    }
    if (draw_fbo == 0) {
        static const GLenum kDiscardAttachments[2] = { GL_DEPTH, GL_STENCIL };
        inv_fn(GL_FRAMEBUFFER, 2, kDiscardAttachments);
    }
}

extern "C" __attribute__((visibility("default")))
void libre_tbdr_invalidate_if_default_fbo(void) {
    ensure_initialized();
    tbdr_invalidate_default_depth_stencil();
}

static void init_libremobile_pointers_internal() {
    const char* lm = getenv("LIBRE_MOBILE_ACTIVE");
    s_libre_mobile_active = (lm != NULL && (strcmp(lm, "1") == 0 || strcasecmp(lm, "true") == 0));
    LibreMobile_InitCapabilitiesFromEnv();
    init_user_settings_from_env(false);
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

static bool str_starts_with_ci(const char* s, const char* prefix) {
    if (!s || !prefix) return false;
    while (*prefix != '\0') {
        if (*s == '\0') return false;
        if (tolower(static_cast<unsigned char>(*s)) !=
            tolower(static_cast<unsigned char>(*prefix))) {
            return false;
        }
        ++s;
        ++prefix;
    }
    return true;
}

static bool str_equals_ci_n(const char* s, size_t len, const char* lit) {
    size_t l = strlen(lit);
    if (len != l) return false;
    for (size_t i = 0; i < l; ++i) {
        if (tolower(static_cast<unsigned char>(s[i])) !=
            tolower(static_cast<unsigned char>(lit[i]))) {
            return false;
        }
    }
    return true;
}

static bool str_starts_with_ci_n(const char* s, size_t len, const char* lit) {
    size_t l = strlen(lit);
    if (len < l) return false;
    for (size_t i = 0; i < l; ++i) {
        if (tolower(static_cast<unsigned char>(s[i])) !=
            tolower(static_cast<unsigned char>(lit[i]))) {
            return false;
        }
    }
    return true;
}

static bool str_contains_ci_n(const char* s, size_t len, const char* needle) {
    size_t nlen = strlen(needle);
    if (nlen == 0) return true;
    if (len < nlen) return false;
    for (size_t i = 0; i + nlen <= len; ++i) {
        bool match = true;
        for (size_t j = 0; j < nlen; ++j) {
            if (tolower(static_cast<unsigned char>(s[i + j])) !=
                tolower(static_cast<unsigned char>(needle[j]))) {
                match = false;
                break;
            }
        }
        if (match) return true;
    }
    return false;
}

static void trim_inplace(char* s) {
    if (!s) return;
    size_t start = 0;
    while (s[start] == ' ' || s[start] == '\t' || s[start] == '\r' || s[start] == '\n') {
        ++start;
    }
    size_t len = strlen(s + start);
    while (len > 0) {
        char c = s[start + len - 1];
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
            --len;
        } else {
            break;
        }
    }
    if (start > 0 && len > 0) {
        memmove(s, s + start, len);
    }
    s[len] = '\0';
}

static void extract_vulkan_version_token(const char* raw_c, char* out, size_t out_cap) {
    if (!out || out_cap == 0) return;
    out[0] = '\0';
    if (!raw_c) return;

    size_t raw_len = strlen(raw_c);
    size_t best_ver_len = 0;
    const char* best_ver_start = NULL;

    for (size_t i = 0; i + 7 < raw_len; ++i) {
        if (!str_starts_with_ci_n(raw_c + i, raw_len - i, "Vulkan ")) continue;
        const char* p = raw_c + i + 7;
        while (*p == ' ' || *p == '\t') ++p;
        if (!isdigit(static_cast<unsigned char>(*p))) continue;
        const char* vstart = p;
        while (isdigit(static_cast<unsigned char>(*p))) ++p;
        while (*p == '.' && isdigit(static_cast<unsigned char>(p[1]))) {
            ++p;
            while (isdigit(static_cast<unsigned char>(*p))) ++p;
        }
        size_t vlen = static_cast<size_t>(p - vstart);
        if (vlen > best_ver_len) {
            best_ver_len = vlen;
            best_ver_start = vstart;
        }
    }

    if (best_ver_start && best_ver_len > 0) {
        size_t max_v = (out_cap > 8) ? (out_cap - 8) : 0;
        if (best_ver_len > max_v) best_ver_len = max_v;
        snprintf(out, out_cap, "Vulkan %.*s", static_cast<int>(best_ver_len), best_ver_start);
    }
}

static void format_short_gl_renderer(const char* raw_c, char* out, size_t out_cap) {
    if (!out || out_cap == 0) return;
    if (!raw_c || raw_c[0] == '\0') {
        snprintf(out, out_cap, "LibreMobile-%s", LIBREMOBILE_BRAND_VERSION);
        return;
    }

    char vk_ver[48];
    extract_vulkan_version_token(raw_c, vk_ver, sizeof(vk_ver));

    char work[512];
    snprintf(work, sizeof(work), "%s", raw_c);
    trim_inplace(work);

    if (strncmp(work, "LibreMobile-", 12) == 0) {
        const char* pipe = strstr(work, " | ");
        if (pipe) {
            size_t tail_len = strlen(pipe + 3);
            memmove(work, pipe + 3, tail_len + 1);
            trim_inplace(work);
        } else {
            snprintf(out, out_cap, "%s", work);
            return;
        }
    }

    if (str_starts_with_ci(work, "zink ")) {
        size_t wlen = strlen(work);
        const char* first_open = strchr(work, '(');
        if (first_open && wlen > 0 && work[wlen - 1] == ')') {
            const char* last_close = work + wlen - 1;
            if (last_close > first_open + 1) {
                size_t inner_len = static_cast<size_t>(last_close - (first_open + 1));
                memmove(work, first_open + 1, inner_len);
                work[inner_len] = '\0';
                trim_inplace(work);
            }
        }
    }

    static const char* const kDriverTags[] = {
        "_PROPRIETARY",
        "MESA_",
        "MALI_",
        "QUALCOMM_",
        "SAMSUNG_",
        "RADV_",
        "TURNIP",
        "LLVMPIPE",
        "ZINK"
    };

    while (true) {
        size_t wlen = strlen(work);
        if (wlen == 0 || work[wlen - 1] != ')') break;

        int depth = 0;
        size_t open_idx = wlen;
        for (size_t i = wlen; i > 0; --i) {
            char c = work[i - 1];
            if (c == ')') {
                ++depth;
            } else if (c == '(') {
                --depth;
                if (depth == 0) {
                    open_idx = i - 1;
                    break;
                }
            }
        }
        if (open_idx >= wlen) break;

        size_t prefix_len = open_idx;
        while (prefix_len > 0 && (work[prefix_len - 1] == ' ' || work[prefix_len - 1] == '\t')) {
            --prefix_len;
        }
        if (prefix_len == 0) break;

        const char* inner = work + open_idx + 1;
        size_t inner_len = (wlen - 1) - (open_idx + 1);
        while (inner_len > 0 && (inner[0] == ' ' || inner[0] == '\t')) {
            ++inner;
            --inner_len;
        }
        while (inner_len > 0 && (inner[inner_len - 1] == ' ' || inner[inner_len - 1] == '\t')) {
            --inner_len;
        }

        bool strip = str_contains_ci_n(inner, inner_len, "Vulkan ");
        if (!strip) {
            for (const char* tag : kDriverTags) {
                if (str_contains_ci_n(inner, inner_len, tag)) {
                    strip = true;
                    break;
                }
            }
        }
        if (!strip && inner_len >= prefix_len) {
            bool dup = true;
            for (size_t i = 0; i < prefix_len; ++i) {
                if (tolower(static_cast<unsigned char>(inner[i])) !=
                    tolower(static_cast<unsigned char>(work[i]))) {
                    dup = false;
                    break;
                }
            }
            if (dup) strip = true;
        }

        if (!strip) break;
        work[prefix_len] = '\0';
        trim_inplace(work);
    }

    if (work[0] == '\0') {
        snprintf(work, sizeof(work), "%s", raw_c);
        trim_inplace(work);
    }

    if (vk_ver[0] != '\0' && strcasestr(work, "Vulkan ") == NULL) {
        snprintf(out, out_cap, "%s (%s)", work, vk_ver);
    } else {
        snprintf(out, out_cap, "%s", work);
    }
}

static void format_short_gl_version(const char* raw_c, bool force_core_330, char* out, size_t out_cap) {
    if (!out || out_cap == 0) return;
    if (!raw_c || raw_c[0] == '\0') {
        snprintf(out, out_cap, "%s LibreMobile-%s",
                 force_core_330 ? "3.3.0" : "4.6.0", LIBREMOBILE_BRAND_VERSION);
        return;
    }

    char lead_ver[32];
    const char* rest = raw_c;
    if (raw_c[0] >= '0' && raw_c[0] <= '9') {
        size_t i = 0;
        while (raw_c[i] != '\0' && raw_c[i] != ' ' && raw_c[i] != '\t' && i < sizeof(lead_ver) - 1) {
            lead_ver[i] = raw_c[i];
            ++i;
        }
        lead_ver[i] = '\0';
        rest = raw_c + i;
        while (*rest == ' ' || *rest == '\t') ++rest;
    } else {
        snprintf(lead_ver, sizeof(lead_ver), "%s", force_core_330 ? "3.3.0" : "4.6.0");
    }

    char detail[256];
    size_t dw = 0;
    bool pending_space = false;
    const char* p = rest;
    while (*p != '\0') {
        if (*p == ' ' || *p == '\t') {
            if (dw > 0) pending_space = true;
            ++p;
            continue;
        }
        if (*p == '(') {
            int depth = 0;
            const char* q = p;
            while (*q != '\0') {
                if (*q == '(') ++depth;
                else if (*q == ')') {
                    --depth;
                    if (depth == 0) break;
                }
                ++q;
            }
            if (*q == ')') {
                const char* inner = p + 1;
                size_t inner_len = static_cast<size_t>(q - inner);
                while (inner_len > 0 && (inner[0] == ' ' || inner[0] == '\t')) {
                    ++inner;
                    --inner_len;
                }
                while (inner_len > 0 && (inner[inner_len - 1] == ' ' || inner[inner_len - 1] == '\t')) {
                    --inner_len;
                }
                bool drop = str_equals_ci_n(inner, inner_len, "Core Profile") ||
                            str_equals_ci_n(inner, inner_len, "Compatibility Profile") ||
                            str_starts_with_ci_n(inner, inner_len, "git-") ||
                            str_starts_with_ci_n(inner, inner_len, "git ");
                if (drop) {
                    p = q + 1;
                    continue;
                }
            }
        }
        if (pending_space && dw + 1 < sizeof(detail)) {
            detail[dw++] = ' ';
            pending_space = false;
        }
        if (dw + 1 < sizeof(detail)) {
            detail[dw++] = *p;
        }
        ++p;
    }
    while (dw > 0 && (detail[dw - 1] == ' ' || detail[dw - 1] == '\t')) {
        --dw;
    }
    detail[dw] = '\0';

    if (detail[0] != '\0') {
        snprintf(out, out_cap, "%s LibreMobile-%s (%s)", lead_ver, LIBREMOBILE_BRAND_VERSION, detail);
    } else {
        snprintf(out, out_cap, "%s LibreMobile-%s", lead_ver, LIBREMOBILE_BRAND_VERSION);
    }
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
        if (!gl_handle) gl_handle = dlopen("libGLESv3.so", RTLD_NOLOAD);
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
            if (strcasestr(raw_c, "Adreno") != NULL || strcasestr(raw_c, "Turnip") != NULL || strcasestr(raw_c, "Freedreno") != NULL) {
                s_is_adreno_gpu.store(true, std::memory_order_release);
            }
            if (strcasestr(raw_c, "Xclipse") != NULL || strcasestr(raw_c, "AMD") != NULL || strcasestr(raw_c, "Samsung") != NULL) {
                s_is_xclipse_gpu.store(true, std::memory_order_release);
            }
        }
        format_short_gl_renderer(raw_c, s_branded_renderer, sizeof(s_branded_renderer));
        pthread_mutex_unlock(&s_branding_mutex);
        return (const unsigned char*)s_branded_renderer;
    }

    if (s_libre_mobile_active && name == GL_VERSION && raw != NULL) {
        const char* raw_c = (const char*)raw;
        if (raw_c[0] != '\0' && strstr(raw_c, "LibreMobile-") == NULL && strstr(raw_c, "LibreGL") == NULL) {
            bool force_core_330 = (s_capability_mask.load(std::memory_order_acquire) & CAP_FORCE_CORE_PROFILE_330) != 0;
            pthread_mutex_lock(&s_branding_mutex);
            if (libre_gl_backend_is_active()) {
                char lead_ver[32];
                size_t i = 0;
                if (raw_c[0] >= '0' && raw_c[0] <= '9') {
                    while (raw_c[i] != '\0' && raw_c[i] != ' ' && raw_c[i] != '\t' && i < sizeof(lead_ver) - 1) {
                        lead_ver[i] = raw_c[i];
                        ++i;
                    }
                    lead_ver[i] = '\0';
                } else {
                    snprintf(lead_ver, sizeof(lead_ver), "%s", force_core_330 ? "3.3.0" : "4.6.0");
                }
                snprintf(s_branded_version, sizeof(s_branded_version),
                         "%s LibreGL (LibreMobile-%s)", lead_ver, LIBREMOBILE_BRAND_VERSION);
            } else {
                format_short_gl_version(raw_c, force_core_330, s_branded_version, sizeof(s_branded_version));
            }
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
void libre_glEnable(unsigned int cap) {
    handle_gl_cap_toggle(cap, true);
}

extern "C" __attribute__((visibility("default")))
void libre_glDisable(unsigned int cap) {
    handle_gl_cap_toggle(cap, false);
}

extern "C" __attribute__((visibility("default")))
void libre_glTexImage1D(unsigned int target, int level, int internalformat,
                        int width, int border, unsigned int format,
                        unsigned int type, const void* pixels) {
    if (is_libre_mobile_active() && proxy_slot_index(target) >= 0) {
        store_proxy_tex_state(target, level, internalformat, width, 1, 1, border);
        return;
    }
    PFNGLTEXIMAGE1DPROC fn = __atomic_load_n(&s_real_glTexImage1D, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLTEXIMAGE1DPROC resolved = (PFNGLTEXIMAGE1DPROC)resolve_real_gl_symbol("glTexImage1D");
        if (resolved && resolved != &libre_glTexImage1D) {
            __atomic_store_n(&s_real_glTexImage1D, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) fn(target, level, internalformat, width, border, format, type, pixels);
}

extern "C" __attribute__((visibility("default")))
void libre_glTexImage2D(unsigned int target, int level, int internalformat,
                        int width, int height, int border, unsigned int format,
                        unsigned int type, const void* pixels) {
    if (is_libre_mobile_active() && proxy_slot_index(target) >= 0) {
        store_proxy_tex_state(target, level, internalformat, width, height, 1, border);
        return;
    }
    PFNGLTEXIMAGE2DPROC fn = __atomic_load_n(&s_real_glTexImage2D, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLTEXIMAGE2DPROC resolved = (PFNGLTEXIMAGE2DPROC)resolve_real_gl_symbol("glTexImage2D");
        if (resolved && resolved != &libre_glTexImage2D) {
            __atomic_store_n(&s_real_glTexImage2D, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) fn(target, level, internalformat, width, height, border, format, type, pixels);
}

extern "C" __attribute__((visibility("default")))
void libre_glTexImage3D(unsigned int target, int level, int internalformat,
                        int width, int height, int depth, int border,
                        unsigned int format, unsigned int type, const void* pixels) {
    if (is_libre_mobile_active() && proxy_slot_index(target) >= 0) {
        store_proxy_tex_state(target, level, internalformat, width, height, depth, border);
        return;
    }
    PFNGLTEXIMAGE3DPROC fn = __atomic_load_n(&s_real_glTexImage3D, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLTEXIMAGE3DPROC resolved = (PFNGLTEXIMAGE3DPROC)resolve_real_gl_symbol("glTexImage3D");
        if (resolved && resolved != &libre_glTexImage3D) {
            __atomic_store_n(&s_real_glTexImage3D, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) fn(target, level, internalformat, width, height, depth, border, format, type, pixels);
}

extern "C" __attribute__((visibility("default")))
void libre_glGetTexLevelParameteriv(unsigned int target, int level,
                                    unsigned int pname, int* params) {
    GLint proxy_val = 0;
    if (is_libre_mobile_active() && query_proxy_tex_param(target, level, pname, &proxy_val)) {
        if (params) *params = proxy_val;
        return;
    }
    PFNGLGETTEXLEVELPARAMETERIVPROC fn = __atomic_load_n(&s_real_glGetTexLevelParameteriv, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLGETTEXLEVELPARAMETERIVPROC resolved =
            (PFNGLGETTEXLEVELPARAMETERIVPROC)resolve_real_gl_symbol("glGetTexLevelParameteriv");
        if (resolved && resolved != &libre_glGetTexLevelParameteriv) {
            __atomic_store_n(&s_real_glGetTexLevelParameteriv, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) fn(target, level, pname, params);
    else if (params) *params = 0;
}

extern "C" __attribute__((visibility("default")))
void libre_glGetTexLevelParameterfv(unsigned int target, int level,
                                    unsigned int pname, float* params) {
    GLint proxy_val = 0;
    if (is_libre_mobile_active() && query_proxy_tex_param(target, level, pname, &proxy_val)) {
        if (params) *params = (float)proxy_val;
        return;
    }
    PFNGLGETTEXLEVELPARAMETERFVPROC fn = __atomic_load_n(&s_real_glGetTexLevelParameterfv, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLGETTEXLEVELPARAMETERFVPROC resolved =
            (PFNGLGETTEXLEVELPARAMETERFVPROC)resolve_real_gl_symbol("glGetTexLevelParameterfv");
        if (resolved && resolved != &libre_glGetTexLevelParameterfv) {
            __atomic_store_n(&s_real_glGetTexLevelParameterfv, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) fn(target, level, pname, params);
    else if (params) *params = 0.0f;
}

extern "C" __attribute__((visibility("default")))
void libre_glBindFramebuffer(unsigned int target, unsigned int framebuffer) {
    if (target == GL_FRAMEBUFFER || target == GL_DRAW_FRAMEBUFFER) {
        t_bound_draw_fbo = framebuffer;
        t_draw_fbo_tracked = true;
    }
    if (libre_gl_backend_is_active()) {
        libre_gl_backend_bind_framebuffer(target, framebuffer);
        return;
    }
    PFNGLBINDFRAMEBUFFERPROC fn = __atomic_load_n(&s_real_glBindFramebuffer, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLBINDFRAMEBUFFERPROC resolved = (PFNGLBINDFRAMEBUFFERPROC)resolve_real_gl_symbol("glBindFramebuffer");
        if (resolved && resolved != &libre_glBindFramebuffer) {
            __atomic_store_n(&s_real_glBindFramebuffer, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) {
        fn(target, framebuffer);
    }
}

extern "C" __attribute__((visibility("default")))
void libre_glDeleteFramebuffers(int n, const unsigned int* framebuffers) {
    if (t_draw_fbo_tracked && t_bound_draw_fbo != 0 && framebuffers && n > 0) {
        for (int i = 0; i < n; ++i) {
            if (framebuffers[i] == t_bound_draw_fbo) {
                t_bound_draw_fbo = 0;
                break;
            }
        }
    }
    if (libre_gl_backend_is_active()) {
        libre_gl_backend_delete_framebuffers(n, framebuffers);
        return;
    }
    PFNGLDELETEFRAMEBUFFERSPROC fn = __atomic_load_n(&s_real_glDeleteFramebuffers, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLDELETEFRAMEBUFFERSPROC resolved = (PFNGLDELETEFRAMEBUFFERSPROC)resolve_real_gl_symbol("glDeleteFramebuffers");
        if (resolved && resolved != &libre_glDeleteFramebuffers) {
            __atomic_store_n(&s_real_glDeleteFramebuffers, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) {
        fn(n, framebuffers);
    }
}

extern "C" __attribute__((visibility("default")))
void libre_glPopAttrib(void) {
    t_cap_known = 0;
    t_cap_enabled = 0;
    if (libre_gl_backend_is_active()) {
        libre_gl_backend_invalidate_all();
    }
    PFNGLPOPATTRIBPROC fn = __atomic_load_n(&s_real_glPopAttrib, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLPOPATTRIBPROC resolved = (PFNGLPOPATTRIBPROC)resolve_real_gl_symbol("glPopAttrib");
        if (resolved && resolved != &libre_glPopAttrib) {
            __atomic_store_n(&s_real_glPopAttrib, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) fn();
}

extern "C" __attribute__((visibility("default")))
void libre_glUseProgram(unsigned int program) {
    libre_gl_backend_use_program(program);
}

extern "C" __attribute__((visibility("default")))
void libre_glBindVertexArray(unsigned int vao) {
    libre_gl_backend_bind_vao(vao);
}

extern "C" __attribute__((visibility("default")))
void libre_glBindBuffer(unsigned int target, unsigned int buffer) {
    libre_gl_backend_bind_buffer(target, buffer);
}

extern "C" __attribute__((visibility("default")))
void libre_glActiveTexture(unsigned int unit) {
    libre_gl_backend_active_texture(unit);
}

extern "C" __attribute__((visibility("default")))
void libre_glBindTexture(unsigned int target, unsigned int tex) {
    libre_gl_backend_bind_texture(target, tex);
}

extern "C" __attribute__((visibility("default")))
void libre_glBindSampler(unsigned int unit, unsigned int sampler) {
    libre_gl_backend_bind_sampler(unit, sampler);
}

extern "C" __attribute__((visibility("default")))
void libre_glDepthMask(unsigned char flag) {
    libre_gl_backend_depth_mask(flag != 0);
}

extern "C" __attribute__((visibility("default")))
void libre_glColorMask(unsigned char r, unsigned char g, unsigned char b, unsigned char a) {
    libre_gl_backend_color_mask(r != 0, g != 0, b != 0, a != 0);
}

extern "C" __attribute__((visibility("default")))
void libre_glDepthFunc(unsigned int func) {
    libre_gl_backend_depth_func(func);
}

extern "C" __attribute__((visibility("default")))
void libre_glCullFace(unsigned int mode) {
    libre_gl_backend_cull_face(mode);
}

extern "C" __attribute__((visibility("default")))
void libre_glFrontFace(unsigned int mode) {
    libre_gl_backend_front_face(mode);
}

extern "C" __attribute__((visibility("default")))
void libre_glBlendFunc(unsigned int sfactor, unsigned int dfactor) {
    libre_gl_backend_blend_func(sfactor, dfactor);
}

extern "C" __attribute__((visibility("default")))
void libre_glBlendFuncSeparate(unsigned int src_rgb, unsigned int dst_rgb,
                               unsigned int src_alpha, unsigned int dst_alpha) {
    libre_gl_backend_blend_func_separate(src_rgb, dst_rgb, src_alpha, dst_alpha);
}

extern "C" __attribute__((visibility("default")))
void libre_glBlendEquation(unsigned int mode) {
    libre_gl_backend_blend_equation(mode);
}

extern "C" __attribute__((visibility("default")))
void libre_glBlendEquationSeparate(unsigned int mode_rgb, unsigned int mode_alpha) {
    libre_gl_backend_blend_equation_separate(mode_rgb, mode_alpha);
}

extern "C" __attribute__((visibility("default")))
void libre_glViewport(int x, int y, int width, int height) {
    if (libre_gl_backend_is_active()) {
        libre_gl_backend_viewport(x, y, width, height);
        return;
    }
    // Always track FBO-0 viewport for touch mapping even outside LibreGL state caching
    if (width > 0 && height > 0 && (!t_draw_fbo_tracked || t_bound_draw_fbo == 0)) {
        libre_gl_backend_viewport(x, y, width, height);
        return;
    }
    PFNGLVIEWPORTPROC fn = __atomic_load_n(&s_real_glViewport, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLVIEWPORTPROC resolved = (PFNGLVIEWPORTPROC)resolve_real_gl_symbol("glViewport");
        if (resolved && resolved != &libre_glViewport) {
            __atomic_store_n(&s_real_glViewport, resolved, __ATOMIC_RELEASE);
            fn = resolved;
        }
    }
    if (fn) fn(x, y, width, height);
}

extern "C" __attribute__((visibility("default")))
void libre_glScissor(int x, int y, int width, int height) {
    libre_gl_backend_scissor(x, y, width, height);
}

extern "C" __attribute__((visibility("default")))
void libre_glEnablei(unsigned int cap, unsigned int index) {
    libre_gl_backend_set_cap_i(cap, index, true);
}

extern "C" __attribute__((visibility("default")))
void libre_glDisablei(unsigned int cap, unsigned int index) {
    libre_gl_backend_set_cap_i(cap, index, false);
}

extern "C" __attribute__((visibility("default")))
void libre_glDeleteProgram(unsigned int program) {
    libre_gl_backend_delete_program(program);
}

extern "C" __attribute__((visibility("default")))
void libre_glDeleteVertexArrays(int n, const unsigned int* arrays) {
    libre_gl_backend_delete_vaos(n, arrays);
}

extern "C" __attribute__((visibility("default")))
void libre_glDeleteBuffers(int n, const unsigned int* buffers) {
    libre_gl_backend_delete_buffers(n, buffers);
}

extern "C" __attribute__((visibility("default")))
void libre_glDeleteTextures(int n, const unsigned int* textures) {
    libre_gl_backend_delete_textures(n, textures);
}

extern "C" __attribute__((visibility("default")))
void libre_glDeleteSamplers(int n, const unsigned int* samplers) {
    libre_gl_backend_delete_samplers(n, samplers);
}

static inline bool is_multidraw_disabled() {
    return s_disable_multidraw.load(std::memory_order_relaxed);
}

extern "C" __attribute__((visibility("default")))
void libre_glMultiDrawElements(unsigned int mode, const int* count, unsigned int type,
                               const void* const* indices, int drawcount) {
    if (!count || !indices || drawcount <= 0) return;
    if (!is_multidraw_disabled()) {
        PFNGLMULTIDRAWELEMENTSPROC md_fn = __atomic_load_n(&s_real_glMultiDrawElements, __ATOMIC_ACQUIRE);
        if (!md_fn) {
            ensure_initialized();
            refresh_egl_handles();
            PFNGLMULTIDRAWELEMENTSPROC r = (PFNGLMULTIDRAWELEMENTSPROC)resolve_real_gl_symbol("glMultiDrawElements");
            if (r && r != &libre_glMultiDrawElements) {
                __atomic_store_n(&s_real_glMultiDrawElements, r, __ATOMIC_RELEASE);
                md_fn = r;
            }
        }
        if (md_fn) {
            md_fn(mode, count, type, indices, drawcount);
            return;
        }
    }
    PFNGLDRAWELEMENTSPROC fn = __atomic_load_n(&s_real_glDrawElements, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLDRAWELEMENTSPROC r = (PFNGLDRAWELEMENTSPROC)resolve_real_gl_symbol("glDrawElements");
        if (r) {
            __atomic_store_n(&s_real_glDrawElements, r, __ATOMIC_RELEASE);
            fn = r;
        }
    }
    if (!fn) return;
    for (int i = 0; i < drawcount; ++i) {
        if (count[i] > 0) fn(mode, count[i], type, indices[i]);
    }
}

extern "C" __attribute__((visibility("default")))
void libre_glMultiDrawArrays(unsigned int mode, const int* first, const int* count, int drawcount) {
    if (!first || !count || drawcount <= 0) return;
    if (!is_multidraw_disabled()) {
        PFNGLMULTIDRAWARRAYSPROC md_fn = __atomic_load_n(&s_real_glMultiDrawArrays, __ATOMIC_ACQUIRE);
        if (!md_fn) {
            ensure_initialized();
            refresh_egl_handles();
            PFNGLMULTIDRAWARRAYSPROC r = (PFNGLMULTIDRAWARRAYSPROC)resolve_real_gl_symbol("glMultiDrawArrays");
            if (r && r != &libre_glMultiDrawArrays) {
                __atomic_store_n(&s_real_glMultiDrawArrays, r, __ATOMIC_RELEASE);
                md_fn = r;
            }
        }
        if (md_fn) {
            md_fn(mode, first, count, drawcount);
            return;
        }
    }
    PFNGLDRAWARRAYSPROC fn = __atomic_load_n(&s_real_glDrawArrays, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLDRAWARRAYSPROC r = (PFNGLDRAWARRAYSPROC)resolve_real_gl_symbol("glDrawArrays");
        if (r) {
            __atomic_store_n(&s_real_glDrawArrays, r, __ATOMIC_RELEASE);
            fn = r;
        }
    }
    if (!fn) return;
    for (int i = 0; i < drawcount; ++i) {
        if (count[i] > 0) fn(mode, first[i], count[i]);
    }
}

extern "C" __attribute__((visibility("default")))
void libre_glMultiDrawElementsBaseVertex(unsigned int mode, const int* count, unsigned int type,
                                         const void* const* indices, int drawcount, const int* basevertex) {
    if (!count || !indices || drawcount <= 0) return;
    if (!is_multidraw_disabled()) {
        PFNGLMULTIDRAWELEMENTSBASEVERTEXPROC md_fn = __atomic_load_n(&s_real_glMultiDrawElementsBaseVertex, __ATOMIC_ACQUIRE);
        if (!md_fn) {
            ensure_initialized();
            refresh_egl_handles();
            PFNGLMULTIDRAWELEMENTSBASEVERTEXPROC r = (PFNGLMULTIDRAWELEMENTSBASEVERTEXPROC)resolve_real_gl_symbol("glMultiDrawElementsBaseVertex");
            if (r && r != &libre_glMultiDrawElementsBaseVertex) {
                __atomic_store_n(&s_real_glMultiDrawElementsBaseVertex, r, __ATOMIC_RELEASE);
                md_fn = r;
            }
        }
        if (md_fn) {
            md_fn(mode, count, type, indices, drawcount, basevertex);
            return;
        }
    }
    if (basevertex) {
        PFNGLDRAWELEMENTSBASEVERTEXPROC bv_fn = __atomic_load_n(&s_real_glDrawElementsBaseVertex, __ATOMIC_ACQUIRE);
        if (!bv_fn) {
            ensure_initialized();
            refresh_egl_handles();
            PFNGLDRAWELEMENTSBASEVERTEXPROC r = (PFNGLDRAWELEMENTSBASEVERTEXPROC)resolve_real_gl_symbol("glDrawElementsBaseVertex");
            if (r) {
                __atomic_store_n(&s_real_glDrawElementsBaseVertex, r, __ATOMIC_RELEASE);
                bv_fn = r;
            }
        }
        if (bv_fn) {
            for (int i = 0; i < drawcount; ++i) {
                if (count[i] > 0) bv_fn(mode, count[i], type, indices[i], basevertex[i]);
            }
            return;
        }
    }
    PFNGLDRAWELEMENTSPROC fn = __atomic_load_n(&s_real_glDrawElements, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLDRAWELEMENTSPROC r = (PFNGLDRAWELEMENTSPROC)resolve_real_gl_symbol("glDrawElements");
        if (r) {
            __atomic_store_n(&s_real_glDrawElements, r, __ATOMIC_RELEASE);
            fn = r;
        }
    }
    if (!fn) return;
    for (int i = 0; i < drawcount; ++i) {
        if (count[i] > 0) fn(mode, count[i], type, indices[i]);
    }
}

extern "C" __attribute__((visibility("default")))
void libre_glMultiDrawElementsIndirect(unsigned int mode, unsigned int type, const void* indirect,
                                       int drawcount, int stride) {
    if (drawcount <= 0 || stride < 0) return;
    int eff_stride = (stride == 0) ? 20 : stride;
    if (!is_multidraw_disabled()) {
        PFNGLMULTIDRAWELEMENTSINDIRECTPROC md_fn = __atomic_load_n(&s_real_glMultiDrawElementsIndirect, __ATOMIC_ACQUIRE);
        if (!md_fn) {
            ensure_initialized();
            refresh_egl_handles();
            PFNGLMULTIDRAWELEMENTSINDIRECTPROC r = (PFNGLMULTIDRAWELEMENTSINDIRECTPROC)resolve_real_gl_symbol("glMultiDrawElementsIndirect");
            if (r && r != &libre_glMultiDrawElementsIndirect) {
                __atomic_store_n(&s_real_glMultiDrawElementsIndirect, r, __ATOMIC_RELEASE);
                md_fn = r;
            }
        }
        if (md_fn) {
            md_fn(mode, type, indirect, drawcount, eff_stride);
            return;
        }
    }
    PFNGLDRAWELEMENTSINDIRECTPROC fn = __atomic_load_n(&s_real_glDrawElementsIndirect, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLDRAWELEMENTSINDIRECTPROC r = (PFNGLDRAWELEMENTSINDIRECTPROC)resolve_real_gl_symbol("glDrawElementsIndirect");
        if (r) {
            __atomic_store_n(&s_real_glDrawElementsIndirect, r, __ATOMIC_RELEASE);
            fn = r;
        }
    }
    if (!fn) return;
    uintptr_t base = reinterpret_cast<uintptr_t>(indirect);
    for (int i = 0; i < drawcount; ++i) {
        fn(mode, type, reinterpret_cast<const void*>(base + static_cast<size_t>(i) * static_cast<size_t>(eff_stride)));
    }
}

extern "C" __attribute__((visibility("default")))
void libre_glMultiDrawArraysIndirect(unsigned int mode, const void* indirect,
                                     int drawcount, int stride) {
    if (drawcount <= 0 || stride < 0) return;
    int eff_stride = (stride == 0) ? 16 : stride;
    if (!is_multidraw_disabled()) {
        PFNGLMULTIDRAWARRAYSINDIRECTPROC md_fn = __atomic_load_n(&s_real_glMultiDrawArraysIndirect, __ATOMIC_ACQUIRE);
        if (!md_fn) {
            ensure_initialized();
            refresh_egl_handles();
            PFNGLMULTIDRAWARRAYSINDIRECTPROC r = (PFNGLMULTIDRAWARRAYSINDIRECTPROC)resolve_real_gl_symbol("glMultiDrawArraysIndirect");
            if (r && r != &libre_glMultiDrawArraysIndirect) {
                __atomic_store_n(&s_real_glMultiDrawArraysIndirect, r, __ATOMIC_RELEASE);
                md_fn = r;
            }
        }
        if (md_fn) {
            md_fn(mode, indirect, drawcount, eff_stride);
            return;
        }
    }
    PFNGLDRAWARRAYSINDIRECTPROC fn = __atomic_load_n(&s_real_glDrawArraysIndirect, __ATOMIC_ACQUIRE);
    if (!fn) {
        ensure_initialized();
        refresh_egl_handles();
        PFNGLDRAWARRAYSINDIRECTPROC r = (PFNGLDRAWARRAYSINDIRECTPROC)resolve_real_gl_symbol("glDrawArraysIndirect");
        if (r) {
            __atomic_store_n(&s_real_glDrawArraysIndirect, r, __ATOMIC_RELEASE);
            fn = r;
        }
    }
    if (!fn) return;
    uintptr_t base = reinterpret_cast<uintptr_t>(indirect);
    for (int i = 0; i < drawcount; ++i) {
        fn(mode, reinterpret_cast<const void*>(base + static_cast<size_t>(i) * static_cast<size_t>(eff_stride)));
    }
}

static void* fsr1_resolve_gl_proc(const char* name) {
    return resolve_real_gl_symbol(name);
}

static void* resolve_egl_helper(const char* name) {
    void* cur = __atomic_load_n(&s_current_egl_handle, __ATOMIC_ACQUIRE);
    if (cur) {
        void* fn = dlsym(cur, name);
        if (fn) return fn;
    }
    return dlsym(RTLD_NEXT, name);
}

extern "C" __attribute__((visibility("default")))
void libre_fsr1_postprocess_before_swap(void* dpy, void* surf) {
    if (!is_libre_mobile_active()) return;
    ensure_initialized();
    refresh_egl_handles();

    using PFNEGLGETCURRENTDISPLAYPROC_T = EGLDisplay (*)(void);
    using PFNEGLGETCURRENTSURFACEPROC_T = EGLSurface (*)(EGLint);
    using PFNEGLGETCURRENTCONTEXTPROC_T = EGLContext (*)(void);
    using PFNEGLQUERYSURFACEPROC_T = EGLBoolean (*)(EGLDisplay, EGLSurface, EGLint, EGLint*);

    EGLDisplay edpy = (EGLDisplay)dpy;
    EGLSurface esurf = (EGLSurface)surf;
    void* ectx = NULL;
    EGLint surf_w = 0;
    EGLint surf_h = 0;

    static PFNEGLGETCURRENTDISPLAYPROC_T s_pfn_get_dpy = NULL;
    static PFNEGLGETCURRENTSURFACEPROC_T s_pfn_get_surf = NULL;
    static PFNEGLGETCURRENTCONTEXTPROC_T s_pfn_get_ctx = NULL;
    static PFNEGLQUERYSURFACEPROC_T s_pfn_query_surf = NULL;
    static uint32_t s_egl_helper_epoch = 0;

    uint32_t epoch = __atomic_load_n(&s_gl_state_epoch, __ATOMIC_ACQUIRE);
    if (s_egl_helper_epoch != epoch) {
        s_pfn_get_dpy = (PFNEGLGETCURRENTDISPLAYPROC_T)resolve_egl_helper("eglGetCurrentDisplay");
        s_pfn_get_surf = (PFNEGLGETCURRENTSURFACEPROC_T)resolve_egl_helper("eglGetCurrentSurface");
        s_pfn_get_ctx = (PFNEGLGETCURRENTCONTEXTPROC_T)resolve_egl_helper("eglGetCurrentContext");
        s_pfn_query_surf = (PFNEGLQUERYSURFACEPROC_T)resolve_egl_helper("eglQuerySurface");
        s_egl_helper_epoch = epoch;
    }

    if (edpy == EGL_NO_DISPLAY && s_pfn_get_dpy) edpy = s_pfn_get_dpy();
    if (esurf == EGL_NO_SURFACE && s_pfn_get_surf) esurf = s_pfn_get_surf(EGL_DRAW);
    if (s_pfn_get_ctx) ectx = (void*)s_pfn_get_ctx();
    if (edpy != EGL_NO_DISPLAY && esurf != EGL_NO_SURFACE && s_pfn_query_surf) {
        s_pfn_query_surf(edpy, esurf, EGL_WIDTH, &surf_w);
        s_pfn_query_surf(edpy, esurf, EGL_HEIGHT, &surf_h);
    }

    libre_gl_backend_on_frame_swap(surf_w, surf_h);

    GlBackendCaps caps = get_backend_caps();
    libre::fsr1_run_before_swap(surf_w, surf_h, epoch, ectx, caps.is_desktop_gl, fsr1_resolve_gl_proc);
}

extern "C" __attribute__((visibility("default")))
unsigned int libre_eglMakeCurrent(void* dpy, void* draw, void* read, void* ctx) {
    ensure_initialized();
    refresh_egl_handles();
    PFNEGLMAKECURRENTPROC fn = __atomic_load_n(&s_real_eglMakeCurrent, __ATOMIC_ACQUIRE);
    if (!fn) {
        void* cur = __atomic_load_n(&s_current_egl_handle, __ATOMIC_ACQUIRE);
        if (cur) {
            fn = (PFNEGLMAKECURRENTPROC)dlsym(cur, "eglMakeCurrent");
        }
        if (!fn) {
            fn = (PFNEGLMAKECURRENTPROC)dlsym(RTLD_NEXT, "eglMakeCurrent");
        }
        if (fn && fn != (PFNEGLMAKECURRENTPROC)&libre_eglMakeCurrent) {
            __atomic_store_n(&s_real_eglMakeCurrent, fn, __ATOMIC_RELEASE);
        } else {
            fn = NULL;
        }
    }
    EGLBoolean ok = fn ? fn((EGLDisplay)dpy, (EGLSurface)draw, (EGLSurface)read, (EGLContext)ctx) : EGL_FALSE;
    if (ok) {
        uint32_t new_epoch = __atomic_add_fetch(&s_gl_state_epoch, 1u, __ATOMIC_RELEASE);
        t_cap_known = 0;
        t_cap_enabled = 0;
        t_draw_fbo_tracked = false;
        t_bound_draw_fbo = 0;
        libre_gl_backend_set_resolver(
                resolve_real_gl_symbol,
                new_epoch,
                s_backend_is_desktop_gl.load(std::memory_order_acquire));
        libre_gl_backend_invalidate_all();
    }
    return (unsigned int)ok;
}

extern "C" __attribute__((visibility("default")))
void libre_adpf_report_swap() {
    ensure_initialized();
    pthread_once(&s_uncapped_once, init_uncapped_once);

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
                s_adpf_ema_ns = 0;
                s_adpf_up_streak = 0;
                s_adpf_down_streak = 0;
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
            if (s_adpf_ema_ns == 0) {
                s_adpf_ema_ns = dur;
            } else {
                s_adpf_ema_ns = (s_adpf_ema_ns * 7 + dur) / 8;
            }
            int64_t candidate_target = adpf_target_for_duration(s_adpf_ema_ns, s_uncapped_value);
            if (candidate_target < s_adpf_target_duration_ns) {
                s_adpf_down_streak++;
                s_adpf_up_streak = 0;
                if (s_adpf_down_streak >= 10 && s_pfn_updateTargetWorkDuration) {
                    s_adpf_target_duration_ns = candidate_target;
                    s_adpf_down_streak = 0;
                    s_pfn_updateTargetWorkDuration(s_adpf_session, candidate_target);
                }
            } else if (candidate_target > s_adpf_target_duration_ns) {
                s_adpf_up_streak++;
                s_adpf_down_streak = 0;
                if (s_adpf_up_streak >= 30 && s_pfn_updateTargetWorkDuration) {
                    s_adpf_target_duration_ns = candidate_target;
                    s_adpf_up_streak = 0;
                    s_pfn_updateTargetWorkDuration(s_adpf_session, candidate_target);
                }
            } else {
                s_adpf_up_streak = 0;
                s_adpf_down_streak = 0;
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
    if (strcmp(procname, "eglGetProcAddress") == 0 ||
        strcmp(procname, "glXGetProcAddress") == 0 ||
        strcmp(procname, "glXGetProcAddressARB") == 0) {
        return (void*)&libre_eglGetProcAddress;
    }
    if (is_libre_mobile_active()) {
        if (strcmp(procname, "glEnable") == 0) {
            return (void*)&libre_glEnable;
        }
        if (strcmp(procname, "glDisable") == 0) {
            return (void*)&libre_glDisable;
        }
        if (strcmp(procname, "glTexImage1D") == 0) {
            return (void*)&libre_glTexImage1D;
        }
        if (strcmp(procname, "glTexImage2D") == 0) {
            return (void*)&libre_glTexImage2D;
        }
        if (strcmp(procname, "glTexImage3D") == 0) {
            return (void*)&libre_glTexImage3D;
        }
        if (strcmp(procname, "glGetTexLevelParameteriv") == 0) {
            return (void*)&libre_glGetTexLevelParameteriv;
        }
        if (strcmp(procname, "glGetTexLevelParameterfv") == 0) {
            return (void*)&libre_glGetTexLevelParameterfv;
        }
        if (strcmp(procname, "glBindFramebuffer") == 0) {
            return (void*)&libre_glBindFramebuffer;
        }
        if (strcmp(procname, "glDeleteFramebuffers") == 0 ||
            strcmp(procname, "glDeleteFramebuffersEXT") == 0) {
            return (void*)&libre_glDeleteFramebuffers;
        }
        if (strcmp(procname, "glPopAttrib") == 0) {
            return (void*)&libre_glPopAttrib;
        }
        if (strcmp(procname, "glViewport") == 0) {
            return (void*)&libre_glViewport;
        }
        if (strcmp(procname, "eglMakeCurrent") == 0) {
            return (void*)&libre_eglMakeCurrent;
        }
        if (libre_gl_backend_is_active()) {
            if (strcmp(procname, "glUseProgram") == 0) return (void*)&libre_glUseProgram;
            if (strcmp(procname, "glBindVertexArray") == 0) return (void*)&libre_glBindVertexArray;
            if (strcmp(procname, "glBindBuffer") == 0) return (void*)&libre_glBindBuffer;
            if (strcmp(procname, "glActiveTexture") == 0) return (void*)&libre_glActiveTexture;
            if (strcmp(procname, "glBindTexture") == 0) return (void*)&libre_glBindTexture;
            if (strcmp(procname, "glBindSampler") == 0) return (void*)&libre_glBindSampler;
            if (strcmp(procname, "glDepthMask") == 0) return (void*)&libre_glDepthMask;
            if (strcmp(procname, "glColorMask") == 0) return (void*)&libre_glColorMask;
            if (strcmp(procname, "glDepthFunc") == 0) return (void*)&libre_glDepthFunc;
            if (strcmp(procname, "glCullFace") == 0) return (void*)&libre_glCullFace;
            if (strcmp(procname, "glFrontFace") == 0) return (void*)&libre_glFrontFace;
            if (strcmp(procname, "glBlendFunc") == 0) return (void*)&libre_glBlendFunc;
            if (strcmp(procname, "glBlendFuncSeparate") == 0) return (void*)&libre_glBlendFuncSeparate;
            if (strcmp(procname, "glBlendEquation") == 0) return (void*)&libre_glBlendEquation;
            if (strcmp(procname, "glBlendEquationSeparate") == 0) return (void*)&libre_glBlendEquationSeparate;
            if (strcmp(procname, "glScissor") == 0) return (void*)&libre_glScissor;
            if (strcmp(procname, "glEnablei") == 0) return (void*)&libre_glEnablei;
            if (strcmp(procname, "glDisablei") == 0) return (void*)&libre_glDisablei;
            if (strcmp(procname, "glDeleteProgram") == 0) return (void*)&libre_glDeleteProgram;
            if (strcmp(procname, "glDeleteVertexArrays") == 0) return (void*)&libre_glDeleteVertexArrays;
            if (strcmp(procname, "glDeleteBuffers") == 0) return (void*)&libre_glDeleteBuffers;
            if (strcmp(procname, "glDeleteTextures") == 0) return (void*)&libre_glDeleteTextures;
            if (strcmp(procname, "glDeleteSamplers") == 0) return (void*)&libre_glDeleteSamplers;
            if (strcmp(procname, "glPolygonOffset") == 0) return (void*)&libre_cap_glPolygonOffset;
            if (strcmp(procname, "glFinish") == 0) return (void*)&libre_cap_glFinish;
        }
        if (is_multidraw_disabled()) {
            if (strcmp(procname, "glMultiDrawElements") == 0) {
                return (void*)&libre_glMultiDrawElements;
            }
            if (strcmp(procname, "glMultiDrawArrays") == 0) {
                return (void*)&libre_glMultiDrawArrays;
            }
            if (strcmp(procname, "glMultiDrawElementsBaseVertex") == 0) {
                return (void*)&libre_glMultiDrawElementsBaseVertex;
            }
            if (strcmp(procname, "glMultiDrawElementsIndirect") == 0) {
                return (void*)&libre_glMultiDrawElementsIndirect;
            }
            if (strcmp(procname, "glMultiDrawArraysIndirect") == 0) {
                return (void*)&libre_glMultiDrawArraysIndirect;
            }
        }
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

static bool is_direct_vulkan_env() {
    const char* gfx_api = getenv("LIBRE_GRAPHICS_API");
    return (gfx_api && strcasecmp(gfx_api, "vulkan") == 0)
        || env_is_truthy(getenv("LIBRE_VULKANMOD_ACTIVE"))
        || env_is_truthy(getenv("LIBRE_VULKANMOD_ICD_BYPASS"));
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
    init_user_settings_from_env(false);

    const char* force_vsync = getenv("FORCE_VSYNC");
    bool vsync_forced = force_vsync && (strcmp(force_vsync, "1") == 0 || strcasecmp(force_vsync, "true") == 0);
    bool native_vulkan = is_direct_vulkan_env();
    setenv("vblank_mode", vsync_forced ? "1" : "0", 0);
    setenv("LIBRE_UNCAPPED_FPS", vsync_forced ? "0" : "1", 0);

    if (native_vulkan) {
        setenv("LIBRE_VULKANMOD_ICD_BYPASS", "1", 1);
        static const char* const kStripKeys[] = {
            "MESA_LOADER_DRIVER_OVERRIDE",
            "MESA_GLSL_VERSION_OVERRIDE",
            "MESA_GL_VERSION_OVERRIDE",
            "MESA_EXTENSION_OVERRIDE",
            "MESA_DISK_CACHE_SINGLE_FILE",
            "MESA_DISK_CACHE_DISABLE",
            "MESA_SHADER_CACHE_DISABLE",
            "MESA_SHADER_CACHE_DIR",
            "MESA_SHADER_CACHE_MAX_SIZE",
            "MESA_GLSL_CACHE_DIR",
            "MESA_GLSL_CACHE_MAX_SIZE",
            "MESA_VK_WSI_PRESENT_MODE",
            "MESA_NO_ERROR",
            "ZINK_DESCRIPTORS",
            "ZINK_DEBUG",
            "LIBGL_NOERROR",
            "mesa_glthread",
            "allow_higher_compat_version",
            "allow_glsl_extension_directive_midshader",
            "glsl_zero_init"
        };
        for (const char* key : kStripKeys) {
            unsetenv(key);
        }
        return;
    }

    bool is_xclipse_env = s_is_xclipse_gpu.load(std::memory_order_acquire);
    const char* default_cache_size = is_xclipse_env ? "1024M" : "512M";

    bool cache_disabled = env_is_truthy(getenv("MESA_DISK_CACHE_DISABLE")) ||
                          env_is_truthy(getenv("MESA_SHADER_CACHE_DISABLE"));
    if (!cache_disabled) {
        setenv("MESA_DISK_CACHE_SINGLE_FILE", "1", 0);
        setenv("MESA_SHADER_CACHE_MAX_SIZE", default_cache_size, 0);
        setenv("MESA_GLSL_CACHE_MAX_SIZE", default_cache_size, 0);
        setenv("MESA_SHADER_CACHE_DISABLE", "false", 0);
        libre::start_shader_cache_prewarm();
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

    if (is_multidraw_disabled()) {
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
               "-GL_ARB_multi_draw_indirect "
               "+GL_ARB_texture_query_levels "
               "+GL_ARB_conservative_depth "
               "+GL_ARB_shader_image_load_store "
               "+GL_ARB_shading_language_include "
               "+GL_ARB_polygon_offset_clamp "
               "+GL_ARB_texture_storage "
               "+GL_ARB_arrays_of_arrays "
               "+GL_ARB_clear_texture", 0);
    } else {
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
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeIsFlagshipAdreno(
        JNIEnv *env,
        jclass clazz) {
    return detect_is_flagship_adreno() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeSetupMobile(
        JNIEnv *env,
        jclass clazz,
        jboolean isAdreno,
        jboolean isMali,
        jboolean isXclipse) {
    LOGI("Activating LibreMobile Engine (Adreno=%d, Mali=%d, Xclipse=%d)",
         isAdreno, isMali, isXclipse);

    if (isXclipse) {
        s_is_xclipse_gpu.store(true, std::memory_order_release);
    }
    apply_common_mobile_optimizations();
    uint64_t active_caps = LibreMobile_InitCapabilitiesFromEnv();
    init_user_settings_from_env(false);
    LOGI("LibreMobile Layer 1 active capability mask: 0x%llx", (unsigned long long)active_caps);

    const char* force_vsync = getenv("FORCE_VSYNC");
    bool vsync_forced = force_vsync && (strcmp(force_vsync, "1") == 0 || strcasecmp(force_vsync, "true") == 0);
    const char* present_mode = vsync_forced ? "fifo" : "mailbox";
    const char* backend_env = getenv("LIBREMOBILE_BACKEND");
    const char* force_backend_env = getenv("LIBREMOBILE_FORCE_BACKEND");
    bool backend_forced = force_backend_env && strcmp(force_backend_env, "1") == 0;
    bool use_mobileglues = backend_env && strcasecmp(backend_env, "mobileglues") == 0;
    bool use_libregl_req = backend_env && strcasecmp(backend_env, "libregl") == 0;
    bool use_zink_req = backend_env && strcasecmp(backend_env, "zink") == 0;
    bool force_override_vk = backend_forced && (use_mobileglues || use_libregl_req || use_zink_req);
    bool direct_vk = !force_override_vk && is_direct_vulkan_env();

    if (use_mobileglues) {
        if (backend_forced) {
            LOGI("Forcing LibreMobile backend: mobileglues");
        } else {
            LOGI("Using LibreMobile backend: mobileglues");
        }
        unsetenv("FD_DEV_FEATURES");
        unsetenv("TU_DEBUG");
        unsetenv("ZINK_DEBUG");
        unsetenv("RADV_DEBUG");
        unsetenv("MESA_VK_WSI_PRESENT_MODE");
        libre_gl_backend_shutdown();
        return JNI_TRUE;
    }

    if (isAdreno) {
        s_is_adreno_gpu.store(true, std::memory_order_release);
        bool isFlagship = detect_is_flagship_adreno();
        bool is7xx8xx = detect_is_adreno_7xx_8xx();

        LOGI("Configuring %s Snapdragon Turnip profile (7xx/8xx=%d, present=%s)",
             isFlagship ? "Flagship" : "Mid-Range", is7xx8xx, present_mode);
        if (!direct_vk) {
            setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
        } else {
            unsetenv("MESA_VK_WSI_PRESENT_MODE");
        }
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
        if (!direct_vk) {
            setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
            setenv("ZINK_DEBUG", "compact", 0);
        } else {
            unsetenv("MESA_VK_WSI_PRESENT_MODE");
            unsetenv("ZINK_DEBUG");
        }
    } else if (isXclipse) {
        s_is_xclipse_gpu.store(true, std::memory_order_release);
        LOGI("Configuring Samsung Xclipse profile (present=%s)", present_mode);
        unsetenv("FD_DEV_FEATURES");
        unsetenv("TU_DEBUG");
        unsetenv("ZINK_DEBUG");
        unsetenv("RADV_DEBUG");
        if (!direct_vk) {
            setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
        } else {
            unsetenv("MESA_VK_WSI_PRESENT_MODE");
        }
    } else {
        unsetenv("FD_DEV_FEATURES");
        unsetenv("TU_DEBUG");
        if (!direct_vk) {
            setenv("MESA_VK_WSI_PRESENT_MODE", present_mode, 0);
        } else {
            unsetenv("MESA_VK_WSI_PRESENT_MODE");
        }
    }

    bool use_libregl = !direct_vk && use_libregl_req;
    if (use_libregl) {
        if (backend_forced) {
            LOGI("Forcing LibreMobile backend: libregl");
        }
        const char* disable_mdi_env = getenv("LIBREGL_DISABLE_MULTIDRAW");
        bool disable_mdi = (disable_mdi_env && strcmp(disable_mdi_env, "1") == 0) ||
                           env_is_truthy(getenv("LIBREMOBILE_DISABLE_MULTIDRAW"));
        if (disable_mdi) {
            s_disable_multidraw.store(true, std::memory_order_release);
        }
        const char* ver_override = getenv("LIBREGL_GL_VERSION");
        const char* cache_dir = getenv("LIBREGL_SHADER_CACHE_DIR");
        uint32_t cur_epoch = __atomic_load_n(&s_gl_state_epoch, __ATOMIC_ACQUIRE);
        libre_gl_backend_set_resolver(
                resolve_real_gl_symbol,
                cur_epoch,
                s_backend_is_desktop_gl.load(std::memory_order_acquire));
        libre_gl_backend_init(
                isAdreno, isMali, isXclipse, active_caps, disable_mdi, ver_override, cache_dir);
    } else {
        libre_gl_backend_shutdown();
    }

    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_GameView_nativeGetLiveViewportMetrics(
        JNIEnv *env,
        jclass clazz,
        jintArray out6) {
    (void)clazz;
    if (!out6 || env->GetArrayLength(out6) < 6) return JNI_FALSE;
    jint metrics[6] = {0, 0, 0, 0, 0, 0};
    bool ok = libre_gl_backend_get_live_viewport_metrics(metrics);
    if (!ok) return JNI_FALSE;
    env->SetIntArrayRegion(out6, 0, 6, metrics);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeGetLibreGLStatsJson(
        JNIEnv *env,
        jclass clazz) {
    (void)clazz;
    return env->NewStringUTF(libre_gl_backend_get_stats_json());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeSetupSnapdragon(
        JNIEnv *env,
        jclass clazz) {
    return Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeSetupMobile(
            env, clazz, JNI_TRUE, JNI_FALSE, JNI_FALSE);
}

extern "C" JNIEXPORT void JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeSetCapabilityMask(
        JNIEnv *env,
        jclass clazz,
        jlong mask) {
    (void)env;
    (void)clazz;
    LibreMobile_SetCapabilityMask((uint64_t)mask);
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeGetActiveCapabilities(
        JNIEnv *env,
        jclass clazz) {
    (void)env;
    (void)clazz;
    return (jlong)LibreMobile_GetActiveCapabilities();
}

__attribute__((destructor))
static void libre_mobile_on_unload() {
    libre_gl_backend_shutdown();
    libre::fsr1_reset_state();
    libre::stop_shader_cache_prewarm();
}
