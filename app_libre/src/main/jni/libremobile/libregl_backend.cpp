#include "libregl_backend.h"
#include "libremobile_caps.h"

#include <android/log.h>
#include <atomic>
#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define TAG "LibreGL"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

// Standard GL / GLES3 constants (avoids pulling desktop GL headers on NDK)
#define GL_VENDOR_ENUM                0x1F00u
#define GL_RENDERER_ENUM              0x1F01u
#define GL_VERSION_ENUM               0x1F02u
#define GL_EXTENSIONS_ENUM            0x1F03u
#define GL_SHADING_LANGUAGE_ENUM      0x8B8Cu

#define GL_ARRAY_BUFFER_ENUM          0x8892u
#define GL_ELEMENT_ARRAY_BUFFER_ENUM  0x8893u
#define GL_UNIFORM_BUFFER_ENUM        0x8A11u
#define GL_SHADER_STORAGE_BUFFER_ENUM 0x90D2u
#define GL_COPY_READ_BUFFER_ENUM      0x8F36u
#define GL_COPY_WRITE_BUFFER_ENUM     0x8F37u

#define GL_TEXTURE_2D_ENUM            0x0DE1u
#define GL_TEXTURE_3D_ENUM            0x806Fu
#define GL_TEXTURE_CUBE_MAP_ENUM      0x8513u
#define GL_TEXTURE_2D_ARRAY_ENUM      0x8C1Au
#define GL_TEXTURE0_ENUM              0x84C0u
#define GL_FRAMEBUFFER_ENUM           0x8D40u
#define GL_READ_FRAMEBUFFER_ENUM      0x8CA8u
#define GL_DRAW_FRAMEBUFFER_ENUM      0x8CA9u

#define GL_DEPTH_TEST_ENUM            0x0B71u
#define GL_CULL_FACE_ENUM             0x0B44u
#define GL_BLEND_ENUM                 0x0BE2u
#define GL_SCISSOR_TEST_ENUM          0x0C11u
#define GL_POLYGON_OFFSET_FILL_ENUM   0x8037u
#define GL_STENCIL_TEST_ENUM          0x0B90u
#define GL_DITHER_ENUM                0x0BD0u
#define GL_RASTERIZER_DISCARD_ENUM    0x8C89u
#define GL_PRIMITIVE_RESTART_FI_ENUM  0x8D69u
#define GL_SAMPLE_ALPHA_TO_COV_ENUM   0x809Eu
#define GL_SAMPLE_COVERAGE_ENUM       0x80A0u
#define GL_SAMPLE_MASK_ENUM           0x8E51u

// Desktop-only caps filtered only when running on strict GLES3 drivers
#define GL_LINE_SMOOTH_ENUM           0x0B20u
#define GL_POINT_SMOOTH_ENUM          0x0B10u
#define GL_POLYGON_SMOOTH_ENUM        0x0B41u
#define GL_DEPTH_CLAMP_ENUM           0x864Fu
#define GL_TEXTURE_CUBE_SEAMLESS_ENUM 0x884Fu
#define GL_PROGRAM_POINT_SIZE_ENUM    0x8642u
#define GL_MULTISAMPLE_ENUM           0x809Du

static constexpr int kMaxTexUnits = 32;
static constexpr size_t kCacheCapacity = 2048; // power of 2
static constexpr size_t kCacheMask = kCacheCapacity - 1;
static constexpr uint32_t kCacheMagic = 0x4C474C32u; // "LGL2"
static constexpr unsigned int kUnknownU32 = 0xFFFFFFFFu;

struct CacheEntry {
    uint64_t key; // 0 = empty slot; real key 0 is encoded as 1
    uint32_t format;
    uint32_t reserved;
};

struct LibreGLStateCache {
    uint32_t epoch = 0;

    uint32_t cap_known = 0;
    uint32_t cap_enabled = 0;

    bool depth_mask_known = false;
    bool depth_mask = true;
    uint8_t color_mask = 0xFFu; // 0xFF = unknown

    bool poly_offset_known = false;
    float poly_factor = 0.0f;
    float poly_units = 0.0f;

    unsigned int depth_func = kUnknownU32;
    unsigned int cull_face_mode = kUnknownU32;
    unsigned int front_face_mode = kUnknownU32;

    bool blend_func_known = false;
    unsigned int blend_src_rgb = kUnknownU32;
    unsigned int blend_dst_rgb = kUnknownU32;
    unsigned int blend_src_alpha = kUnknownU32;
    unsigned int blend_dst_alpha = kUnknownU32;

    bool blend_eq_known = false;
    unsigned int blend_eq_rgb = kUnknownU32;
    unsigned int blend_eq_alpha = kUnknownU32;

    bool viewport_known = false;
    int vp_x = 0;
    int vp_y = 0;
    int vp_w = 0;
    int vp_h = 0;

    bool scissor_known = false;
    int sc_x = 0;
    int sc_y = 0;
    int sc_w = 0;
    int sc_h = 0;

    unsigned int program = kUnknownU32;
    unsigned int vao = kUnknownU32;
    unsigned int array_buffer = kUnknownU32;
    unsigned int element_buffer = kUnknownU32;
    unsigned int uniform_buffer = kUnknownU32;
    unsigned int ssbo_buffer = kUnknownU32;
    unsigned int copy_read_buffer = kUnknownU32;
    unsigned int copy_write_buffer = kUnknownU32;
    unsigned int draw_fbo = kUnknownU32;
    unsigned int read_fbo = kUnknownU32;
    unsigned int active_tex_unit = kUnknownU32;
    unsigned int tex_2d[kMaxTexUnits];
    unsigned int tex_3d[kMaxTexUnits];
    unsigned int tex_cube[kMaxTexUnits];
    unsigned int tex_2d_array[kMaxTexUnits];
    unsigned int sampler[kMaxTexUnits];

    void reset(uint32_t new_epoch) {
        epoch = new_epoch;
        cap_known = 0;
        cap_enabled = 0;
        depth_mask_known = false;
        depth_mask = true;
        color_mask = 0xFFu;
        poly_offset_known = false;
        poly_factor = 0.0f;
        poly_units = 0.0f;
        depth_func = kUnknownU32;
        cull_face_mode = kUnknownU32;
        front_face_mode = kUnknownU32;
        blend_func_known = false;
        blend_src_rgb = kUnknownU32;
        blend_dst_rgb = kUnknownU32;
        blend_src_alpha = kUnknownU32;
        blend_dst_alpha = kUnknownU32;
        blend_eq_known = false;
        blend_eq_rgb = kUnknownU32;
        blend_eq_alpha = kUnknownU32;
        viewport_known = false;
        vp_x = vp_y = vp_w = vp_h = 0;
        scissor_known = false;
        sc_x = sc_y = sc_w = sc_h = 0;
        program = kUnknownU32;
        vao = kUnknownU32;
        array_buffer = kUnknownU32;
        element_buffer = kUnknownU32;
        uniform_buffer = kUnknownU32;
        ssbo_buffer = kUnknownU32;
        copy_read_buffer = kUnknownU32;
        copy_write_buffer = kUnknownU32;
        draw_fbo = kUnknownU32;
        read_fbo = kUnknownU32;
        active_tex_unit = kUnknownU32;
        memset(tex_2d, 0xFF, sizeof(tex_2d));
        memset(tex_3d, 0xFF, sizeof(tex_3d));
        memset(tex_cube, 0xFF, sizeof(tex_cube));
        memset(tex_2d_array, 0xFF, sizeof(tex_2d_array));
        memset(sampler, 0xFF, sizeof(sampler));
    }
};

struct GlProcs {
    void (*glEnable)(unsigned int) = nullptr;
    void (*glDisable)(unsigned int) = nullptr;
    void (*glEnablei)(unsigned int, unsigned int) = nullptr;
    void (*glDisablei)(unsigned int, unsigned int) = nullptr;
    void (*glUseProgram)(unsigned int) = nullptr;
    void (*glBindVertexArray)(unsigned int) = nullptr;
    void (*glBindBuffer)(unsigned int, unsigned int) = nullptr;
    void (*glBufferData)(unsigned int, ptrdiff_t, const void*, unsigned int) = nullptr;
    void (*glBufferSubData)(unsigned int, ptrdiff_t, ptrdiff_t, const void*) = nullptr;
    void (*glNamedBufferData)(unsigned int, ptrdiff_t, const void*, unsigned int) = nullptr;
    void (*glNamedBufferSubData)(unsigned int, ptrdiff_t, ptrdiff_t, const void*) = nullptr;
    void (*glBindFramebuffer)(unsigned int, unsigned int) = nullptr;
    void (*glActiveTexture)(unsigned int) = nullptr;
    void (*glBindTexture)(unsigned int, unsigned int) = nullptr;
    void (*glBindTextureUnit)(unsigned int, unsigned int) = nullptr;
    void (*glBindSampler)(unsigned int, unsigned int) = nullptr;
    void (*glDepthMask)(unsigned char) = nullptr;
    void (*glColorMask)(unsigned char, unsigned char, unsigned char, unsigned char) = nullptr;
    void (*glDepthFunc)(unsigned int) = nullptr;
    void (*glCullFace)(unsigned int) = nullptr;
    void (*glFrontFace)(unsigned int) = nullptr;
    void (*glBlendFunc)(unsigned int, unsigned int) = nullptr;
    void (*glBlendFuncSeparate)(unsigned int, unsigned int, unsigned int, unsigned int) = nullptr;
    void (*glBlendEquation)(unsigned int) = nullptr;
    void (*glBlendEquationSeparate)(unsigned int, unsigned int) = nullptr;
    void (*glPolygonOffset)(float, float) = nullptr;
    void (*glViewport)(int, int, int, int) = nullptr;
    void (*glScissor)(int, int, int, int) = nullptr;
    void (*glDeleteProgram)(unsigned int) = nullptr;
    void (*glDeleteVertexArrays)(int, const unsigned int*) = nullptr;
    void (*glDeleteBuffers)(int, const unsigned int*) = nullptr;
    void (*glDeleteTextures)(int, const unsigned int*) = nullptr;
    void (*glDeleteFramebuffers)(int, const unsigned int*) = nullptr;
    void (*glDeleteSamplers)(int, const unsigned int*) = nullptr;
    void (*glDrawArrays)(unsigned int, int, int) = nullptr;
    void (*glDrawElements)(unsigned int, int, unsigned int, const void*) = nullptr;
    void (*glDrawElementsBaseVertex)(unsigned int, int, unsigned int, const void*, int) = nullptr;
    void (*glMultiDrawArrays)(unsigned int, const int*, const int*, int) = nullptr;
    void (*glMultiDrawElements)(unsigned int, const int*, unsigned int, const void* const*, int) = nullptr;
    void (*glMultiDrawElementsBaseVertex)(unsigned int, const int*, unsigned int, const void* const*, int, const int*) = nullptr;
};

static std::atomic<bool> s_active{false};
static std::atomic<uint64_t> s_cap_mask{0};
static std::atomic<bool> s_disable_multidraw{false};
static std::atomic<bool> s_is_adreno{false};
static std::atomic<bool> s_is_mali{false};
static std::atomic<bool> s_is_xclipse{false};
static std::atomic<bool> s_is_desktop_gl{false};

static std::atomic<LibreGLResolveProc> s_resolver{nullptr};
static std::atomic<uint32_t> s_egl_epoch{0};
static std::atomic<uint32_t> s_procs_epoch{0xFFFFFFFFu};
static pthread_mutex_t s_procs_lock = PTHREAD_MUTEX_INITIALIZER;
static GlProcs s_procs;

// Global epoch bumped on reset/invalidate/init so every thread lazily resets t_state
static std::atomic<uint32_t> s_state_epoch{1};
static thread_local LibreGLStateCache t_state;

// Thread-local counters flushed once per swap (zero atomic RMWs per GL call)
static thread_local uint64_t t_elided = 0;
static thread_local uint64_t t_applied = 0;
static thread_local uint64_t t_draws = 0;
static thread_local uint64_t t_mdi_emu = 0;

static std::atomic<uint64_t> s_state_elided{0};
static std::atomic<uint64_t> s_state_applied{0};
static std::atomic<uint64_t> s_draw_calls{0};
static std::atomic<uint64_t> s_multidraw_emulated{0};
static std::atomic<uint64_t> s_cache_hits{0};
static std::atomic<uint64_t> s_cache_misses{0};

// Live FBO-0 viewport & EGL surface dimensions (lock-free, read by touch mapping)
static std::atomic<int> s_default_vp_x{0};
static std::atomic<int> s_default_vp_y{0};
static std::atomic<int> s_default_vp_w{0};
static std::atomic<int> s_default_vp_h{0};
static std::atomic<int> s_egl_surf_w{0};
static std::atomic<int> s_egl_surf_h{0};

static pthread_mutex_t s_cache_lock = PTHREAD_MUTEX_INITIALIZER;
static CacheEntry s_cache[kCacheCapacity];
static uint32_t s_cache_count = 0;
static char s_cache_path[512] = {};
static char s_gl_version[64] = "4.6 (Core Profile) LibreGL 1.0 (LibreMobile)";
static char s_glsl_version[48] = "4.60 LibreGL";
static char s_stats_buf[512] = {};

static const char* kExtensionsBase =
    "GL_ARB_vertex_array_object GL_ARB_buffer_storage GL_ARB_clip_control "
    "GL_ARB_shader_draw_parameters GL_ARB_direct_state_access GL_ARB_vertex_attrib_binding "
    "GL_ARB_multi_bind GL_ARB_shader_storage_buffer_object GL_ARB_compute_shader "
    "GL_ARB_explicit_uniform_location GL_ARB_texture_query_levels GL_ARB_conservative_depth "
    "GL_ARB_shader_image_load_store GL_ARB_polygon_offset_clamp GL_ARB_texture_storage "
    "GL_ARB_arrays_of_arrays GL_ARB_clear_texture GL_EXT_texture_filter_anisotropic ";

static inline uint64_t encode_cache_key(uint64_t key) {
    return key == 0 ? 1ULL : key;
}

static inline LibreGLStateCache& current_state() {
    uint32_t epoch = s_state_epoch.load(std::memory_order_acquire);
    if (__builtin_expect(t_state.epoch != epoch, 0)) {
        t_state.reset(epoch);
    }
    return t_state;
}

static inline void flush_thread_stats() {
    if (t_elided) {
        s_state_elided.fetch_add(t_elided, std::memory_order_relaxed);
        t_elided = 0;
    }
    if (t_applied) {
        s_state_applied.fetch_add(t_applied, std::memory_order_relaxed);
        t_applied = 0;
    }
    if (t_draws) {
        s_draw_calls.fetch_add(t_draws, std::memory_order_relaxed);
        t_draws = 0;
    }
    if (t_mdi_emu) {
        s_multidraw_emulated.fetch_add(t_mdi_emu, std::memory_order_relaxed);
        t_mdi_emu = 0;
    }
}

static void resolve_procs_slow(uint32_t target_epoch) {
    pthread_mutex_lock(&s_procs_lock);
    if (s_procs_epoch.load(std::memory_order_relaxed) == target_epoch) {
        pthread_mutex_unlock(&s_procs_lock);
        return;
    }
    LibreGLResolveProc resolver = s_resolver.load(std::memory_order_acquire);
    GlProcs next{};
    if (resolver) {
        auto sym = [resolver](const char* n) -> void* { return resolver(n); };
        next.glEnable = reinterpret_cast<decltype(next.glEnable)>(sym("glEnable"));
        next.glDisable = reinterpret_cast<decltype(next.glDisable)>(sym("glDisable"));
        next.glEnablei = reinterpret_cast<decltype(next.glEnablei)>(sym("glEnablei"));
        next.glDisablei = reinterpret_cast<decltype(next.glDisablei)>(sym("glDisablei"));
        next.glUseProgram = reinterpret_cast<decltype(next.glUseProgram)>(sym("glUseProgram"));
        next.glBindVertexArray = reinterpret_cast<decltype(next.glBindVertexArray)>(sym("glBindVertexArray"));
        next.glBindBuffer = reinterpret_cast<decltype(next.glBindBuffer)>(sym("glBindBuffer"));
        next.glBufferData = reinterpret_cast<decltype(next.glBufferData)>(sym("glBufferData"));
        next.glBufferSubData = reinterpret_cast<decltype(next.glBufferSubData)>(sym("glBufferSubData"));
        next.glNamedBufferData = reinterpret_cast<decltype(next.glNamedBufferData)>(sym("glNamedBufferData"));
        next.glNamedBufferSubData = reinterpret_cast<decltype(next.glNamedBufferSubData)>(sym("glNamedBufferSubData"));
        next.glBindFramebuffer = reinterpret_cast<decltype(next.glBindFramebuffer)>(sym("glBindFramebuffer"));
        next.glActiveTexture = reinterpret_cast<decltype(next.glActiveTexture)>(sym("glActiveTexture"));
        next.glBindTexture = reinterpret_cast<decltype(next.glBindTexture)>(sym("glBindTexture"));
        next.glBindTextureUnit = reinterpret_cast<decltype(next.glBindTextureUnit)>(sym("glBindTextureUnit"));
        next.glBindSampler = reinterpret_cast<decltype(next.glBindSampler)>(sym("glBindSampler"));
        next.glDepthMask = reinterpret_cast<decltype(next.glDepthMask)>(sym("glDepthMask"));
        next.glColorMask = reinterpret_cast<decltype(next.glColorMask)>(sym("glColorMask"));
        next.glDepthFunc = reinterpret_cast<decltype(next.glDepthFunc)>(sym("glDepthFunc"));
        next.glCullFace = reinterpret_cast<decltype(next.glCullFace)>(sym("glCullFace"));
        next.glFrontFace = reinterpret_cast<decltype(next.glFrontFace)>(sym("glFrontFace"));
        next.glBlendFunc = reinterpret_cast<decltype(next.glBlendFunc)>(sym("glBlendFunc"));
        next.glBlendFuncSeparate = reinterpret_cast<decltype(next.glBlendFuncSeparate)>(sym("glBlendFuncSeparate"));
        next.glBlendEquation = reinterpret_cast<decltype(next.glBlendEquation)>(sym("glBlendEquation"));
        next.glBlendEquationSeparate = reinterpret_cast<decltype(next.glBlendEquationSeparate)>(sym("glBlendEquationSeparate"));
        next.glPolygonOffset = reinterpret_cast<decltype(next.glPolygonOffset)>(sym("glPolygonOffset"));
        next.glViewport = reinterpret_cast<decltype(next.glViewport)>(sym("glViewport"));
        next.glScissor = reinterpret_cast<decltype(next.glScissor)>(sym("glScissor"));
        next.glDeleteProgram = reinterpret_cast<decltype(next.glDeleteProgram)>(sym("glDeleteProgram"));
        next.glDeleteVertexArrays = reinterpret_cast<decltype(next.glDeleteVertexArrays)>(sym("glDeleteVertexArrays"));
        next.glDeleteBuffers = reinterpret_cast<decltype(next.glDeleteBuffers)>(sym("glDeleteBuffers"));
        next.glDeleteTextures = reinterpret_cast<decltype(next.glDeleteTextures)>(sym("glDeleteTextures"));
        next.glDeleteFramebuffers = reinterpret_cast<decltype(next.glDeleteFramebuffers)>(sym("glDeleteFramebuffers"));
        next.glDeleteSamplers = reinterpret_cast<decltype(next.glDeleteSamplers)>(sym("glDeleteSamplers"));
        next.glDrawArrays = reinterpret_cast<decltype(next.glDrawArrays)>(sym("glDrawArrays"));
        next.glDrawElements = reinterpret_cast<decltype(next.glDrawElements)>(sym("glDrawElements"));
        next.glDrawElementsBaseVertex = reinterpret_cast<decltype(next.glDrawElementsBaseVertex)>(sym("glDrawElementsBaseVertex"));
        next.glMultiDrawArrays = reinterpret_cast<decltype(next.glMultiDrawArrays)>(sym("glMultiDrawArrays"));
        next.glMultiDrawElements = reinterpret_cast<decltype(next.glMultiDrawElements)>(sym("glMultiDrawElements"));
        next.glMultiDrawElementsBaseVertex = reinterpret_cast<decltype(next.glMultiDrawElementsBaseVertex)>(sym("glMultiDrawElementsBaseVertex"));
    }
    s_procs = next;
    s_procs_epoch.store(target_epoch, std::memory_order_release);
    pthread_mutex_unlock(&s_procs_lock);
}

static inline void ensure_procs() {
    uint32_t target = s_egl_epoch.load(std::memory_order_acquire);
    if (__builtin_expect(s_procs_epoch.load(std::memory_order_acquire) != target, 0)) {
        resolve_procs_slow(target);
    }
}

static inline int cap_bit(unsigned int cap) {
    switch (cap) {
        case GL_DEPTH_TEST_ENUM:           return 0;
        case GL_CULL_FACE_ENUM:            return 1;
        case GL_BLEND_ENUM:                return 2;
        case GL_SCISSOR_TEST_ENUM:         return 3;
        case GL_POLYGON_OFFSET_FILL_ENUM:  return 4;
        case GL_STENCIL_TEST_ENUM:         return 5;
        case GL_DITHER_ENUM:               return 6;
        case GL_RASTERIZER_DISCARD_ENUM:   return 7;
        case GL_PRIMITIVE_RESTART_FI_ENUM: return 8;
        case GL_SAMPLE_ALPHA_TO_COV_ENUM:  return 9;
        case GL_SAMPLE_COVERAGE_ENUM:      return 10;
        case GL_SAMPLE_MASK_ENUM:          return 11;
        default:                           return -1;
    }
}

static inline bool is_desktop_only_cap(unsigned int cap) {
    switch (cap) {
        case GL_LINE_SMOOTH_ENUM:
        case GL_POINT_SMOOTH_ENUM:
        case GL_POLYGON_SMOOTH_ENUM:
        case GL_DEPTH_CLAMP_ENUM:
        case GL_TEXTURE_CUBE_SEAMLESS_ENUM:
        case GL_PROGRAM_POINT_SIZE_ENUM:
        case GL_MULTISAMPLE_ENUM:
            return true;
        default:
            return false;
    }
}

static inline unsigned int* buffer_slot_for_target(LibreGLStateCache& st, unsigned int target) {
    switch (target) {
        case GL_ARRAY_BUFFER_ENUM:          return &st.array_buffer;
        case GL_ELEMENT_ARRAY_BUFFER_ENUM:  return &st.element_buffer;
        case GL_UNIFORM_BUFFER_ENUM:        return &st.uniform_buffer;
        case GL_SHADER_STORAGE_BUFFER_ENUM: return &st.ssbo_buffer;
        case GL_COPY_READ_BUFFER_ENUM:      return &st.copy_read_buffer;
        case GL_COPY_WRITE_BUFFER_ENUM:     return &st.copy_write_buffer;
        default:                            return nullptr;
    }
}

static inline unsigned int* tex_slot_for_target(LibreGLStateCache& st, unsigned int unit, unsigned int target) {
    if (unit >= static_cast<unsigned int>(kMaxTexUnits)) return nullptr;
    switch (target) {
        case GL_TEXTURE_2D_ENUM:       return &st.tex_2d[unit];
        case GL_TEXTURE_3D_ENUM:       return &st.tex_3d[unit];
        case GL_TEXTURE_CUBE_MAP_ENUM: return &st.tex_cube[unit];
        case GL_TEXTURE_2D_ARRAY_ENUM: return &st.tex_2d_array[unit];
        default:                       return nullptr;
    }
}

static void cache_insert_locked(uint64_t encoded_key, uint32_t format) {
    size_t idx = static_cast<size_t>(encoded_key) & kCacheMask;
    for (size_t step = 0; step < kCacheCapacity; ++step) {
        CacheEntry& e = s_cache[(idx + step) & kCacheMask];
        if (e.key == encoded_key) {
            e.format = format;
            return;
        }
        if (e.key == 0) {
            e.key = encoded_key;
            e.format = format;
            e.reserved = 0;
            ++s_cache_count;
            return;
        }
    }
    // Table full: replace hashed slot directly
    CacheEntry& e = s_cache[idx];
    e.key = encoded_key;
    e.format = format;
    e.reserved = 0;
}

static void load_cache_file() {
    if (s_cache_path[0] == '\0') return;
    FILE* f = fopen(s_cache_path, "rb");
    if (!f) return;
    uint32_t magic = 0;
    uint32_t count = 0;
    if (fread(&magic, sizeof(magic), 1, f) == 1 && magic == kCacheMagic &&
        fread(&count, sizeof(count), 1, f) == 1 && count <= kCacheCapacity) {
        for (uint32_t i = 0; i < count; ++i) {
            CacheEntry entry{};
            if (fread(&entry, sizeof(entry), 1, f) != 1) break;
            if (entry.key != 0) {
                cache_insert_locked(entry.key, entry.format);
            }
        }
    }
    fclose(f);
}

static void save_cache_file() {
    if (s_cache_path[0] == '\0' || s_cache_count == 0) return;
    FILE* f = fopen(s_cache_path, "wb");
    if (!f) return;
    uint32_t magic = kCacheMagic;
    uint32_t count = 0;
    for (size_t i = 0; i < kCacheCapacity; ++i) {
        if (s_cache[i].key != 0) ++count;
    }
    fwrite(&magic, sizeof(magic), 1, f);
    fwrite(&count, sizeof(count), 1, f);
    for (size_t i = 0; i < kCacheCapacity; ++i) {
        if (s_cache[i].key != 0) {
            fwrite(&s_cache[i], sizeof(CacheEntry), 1, f);
        }
    }
    fclose(f);
}

static inline bool float_eq_exact(float a, float b) {
    return (a == b) || (isnan(a) && isnan(b));
}

extern "C" {

void libre_gl_backend_init(
        bool is_adreno,
        bool is_mali,
        bool is_xclipse,
        uint64_t cap_mask,
        bool disable_multidraw,
        const char* gl_version_override,
        const char* cache_dir) {
    s_is_adreno.store(is_adreno, std::memory_order_release);
    s_is_mali.store(is_mali, std::memory_order_release);
    s_is_xclipse.store(is_xclipse, std::memory_order_release);
    s_cap_mask.store(cap_mask, std::memory_order_release);
    s_disable_multidraw.store(disable_multidraw, std::memory_order_release);

    if (gl_version_override && gl_version_override[0] != '\0' && strcmp(gl_version_override, "auto") != 0) {
        snprintf(s_gl_version, sizeof(s_gl_version),
                 "%s (Core Profile) LibreGL 1.0 (LibreMobile)", gl_version_override);
        if (strncmp(gl_version_override, "3.2", 3) == 0) snprintf(s_glsl_version, sizeof(s_glsl_version), "3.20 LibreGL");
        else if (strncmp(gl_version_override, "3.3", 3) == 0) snprintf(s_glsl_version, sizeof(s_glsl_version), "3.30 LibreGL");
        else if (strncmp(gl_version_override, "4.1", 3) == 0) snprintf(s_glsl_version, sizeof(s_glsl_version), "4.10 LibreGL");
        else if (strncmp(gl_version_override, "4.3", 3) == 0) snprintf(s_glsl_version, sizeof(s_glsl_version), "4.30 LibreGL");
        else if (strncmp(gl_version_override, "4.5", 3) == 0) snprintf(s_glsl_version, sizeof(s_glsl_version), "4.50 LibreGL");
        else snprintf(s_glsl_version, sizeof(s_glsl_version), "4.60 LibreGL");
    } else {
        snprintf(s_gl_version, sizeof(s_gl_version),
                 "4.6 (Core Profile) LibreGL 1.0 (LibreMobile)");
        snprintf(s_glsl_version, sizeof(s_glsl_version), "4.60 LibreGL");
    }

    s_default_vp_x.store(0, std::memory_order_relaxed);
    s_default_vp_y.store(0, std::memory_order_relaxed);
    s_default_vp_w.store(0, std::memory_order_relaxed);
    s_default_vp_h.store(0, std::memory_order_relaxed);
    s_egl_surf_w.store(0, std::memory_order_relaxed);
    s_egl_surf_h.store(0, std::memory_order_relaxed);

    libre_gl_backend_invalidate_all();

    pthread_mutex_lock(&s_cache_lock);
    memset(s_cache, 0, sizeof(s_cache));
    s_cache_count = 0;
    s_cache_path[0] = '\0';
    if (cache_dir && cache_dir[0] != '\0' && (cap_mask & CAP_SHADER_BINARY_CACHE)) {
        snprintf(s_cache_path, sizeof(s_cache_path), "%s/libregl_cache.bin", cache_dir);
        load_cache_file();
    }
    pthread_mutex_unlock(&s_cache_lock);

    s_active.store(true, std::memory_order_release);
    LOGI("LibreGL backend active (adreno=%d, mali=%d, xclipse=%d, caps=0x%llx, cached=%u)",
         is_adreno, is_mali, is_xclipse, (unsigned long long)cap_mask, s_cache_count);
}

void libre_gl_backend_shutdown(void) {
    flush_thread_stats();
    if (!s_active.exchange(false, std::memory_order_acq_rel)) return;
    pthread_mutex_lock(&s_cache_lock);
    if (s_cap_mask.load(std::memory_order_relaxed) & CAP_SHADER_BINARY_CACHE) {
        save_cache_file();
    }
    pthread_mutex_unlock(&s_cache_lock);
    LOGI("LibreGL shutdown (elided=%llu, applied=%llu, draws=%llu, mdi_emu=%llu)",
         (unsigned long long)s_state_elided.load(std::memory_order_relaxed),
         (unsigned long long)s_state_applied.load(std::memory_order_relaxed),
         (unsigned long long)s_draw_calls.load(std::memory_order_relaxed),
         (unsigned long long)s_multidraw_emulated.load(std::memory_order_relaxed));
}

bool libre_gl_backend_is_active(void) {
    return s_active.load(std::memory_order_acquire);
}

void libre_gl_backend_set_resolver(
        LibreGLResolveProc resolver,
        uint32_t egl_epoch,
        bool is_desktop_gl) {
    s_is_desktop_gl.store(is_desktop_gl, std::memory_order_release);
    LibreGLResolveProc prev = s_resolver.exchange(resolver, std::memory_order_acq_rel);
    uint32_t prev_epoch = s_egl_epoch.exchange(egl_epoch, std::memory_order_acq_rel);
    if (prev != resolver || prev_epoch != egl_epoch) {
        // Force re-resolution on next call without touching driver mid-hook
        s_procs_epoch.store(0xFFFFFFFFu, std::memory_order_release);
    }
}

void libre_gl_backend_reset_state_cache(void) {
    libre_gl_backend_invalidate_all();
}

void libre_gl_backend_invalidate_all(void) {
    uint32_t next_epoch = s_state_epoch.fetch_add(1u, std::memory_order_acq_rel) + 1u;
    t_state.reset(next_epoch);
}

void libre_gl_backend_set_cap(unsigned int cap, bool enabled) {
    if (is_desktop_only_cap(cap) && !s_is_desktop_gl.load(std::memory_order_acquire)) {
        ++t_elided;
        return;
    }
    LibreGLStateCache& st = current_state();
    int bit = cap_bit(cap);
    if (bit >= 0) {
        uint32_t mask = 1u << static_cast<unsigned int>(bit);
        if ((st.cap_known & mask) != 0 && (((st.cap_enabled & mask) != 0) == enabled)) {
            ++t_elided;
            return;
        }
        st.cap_known |= mask;
        if (enabled) st.cap_enabled |= mask;
        else st.cap_enabled &= ~mask;
    }
    ++t_applied;
    ensure_procs();
    if (enabled && s_procs.glEnable) s_procs.glEnable(cap);
    else if (!enabled && s_procs.glDisable) s_procs.glDisable(cap);
}

void libre_gl_backend_set_cap_i(unsigned int cap, unsigned int index, bool enabled) {
    LibreGLStateCache& st = current_state();
    int bit = cap_bit(cap);
    if (bit >= 0) {
        st.cap_known &= ~(1u << static_cast<unsigned int>(bit));
    }
    ++t_applied;
    ensure_procs();
    if (enabled && s_procs.glEnablei) s_procs.glEnablei(cap, index);
    else if (!enabled && s_procs.glDisablei) s_procs.glDisablei(cap, index);
}

void libre_gl_backend_use_program(unsigned int program) {
    LibreGLStateCache& st = current_state();
    if (st.program == program) {
        ++t_elided;
        return;
    }
    st.program = program;
    ++t_applied;
    ensure_procs();
    if (s_procs.glUseProgram) s_procs.glUseProgram(program);
}

void libre_gl_backend_bind_vao(unsigned int vao) {
    LibreGLStateCache& st = current_state();
    if (st.vao == vao) {
        ++t_elided;
        return;
    }
    st.vao = vao;
    // GL_ELEMENT_ARRAY_BUFFER binding is stored inside the VAO object
    st.element_buffer = kUnknownU32;
    ++t_applied;
    ensure_procs();
    if (s_procs.glBindVertexArray) s_procs.glBindVertexArray(vao);
}

void libre_gl_backend_bind_buffer(unsigned int target, unsigned int buffer) {
    LibreGLStateCache& st = current_state();
    unsigned int* slot = buffer_slot_for_target(st, target);
    if (slot) {
        if (*slot == buffer) {
            ++t_elided;
            return;
        }
        *slot = buffer;
    }
    ++t_applied;
    ensure_procs();
    if (s_procs.glBindBuffer) s_procs.glBindBuffer(target, buffer);
}

void libre_gl_backend_bind_framebuffer(unsigned int target, unsigned int fbo) {
    LibreGLStateCache& st = current_state();
    bool skip = false;
    if (target == GL_FRAMEBUFFER_ENUM) {
        skip = (st.draw_fbo == fbo && st.read_fbo == fbo);
        st.draw_fbo = fbo;
        st.read_fbo = fbo;
    } else if (target == GL_DRAW_FRAMEBUFFER_ENUM) {
        skip = (st.draw_fbo == fbo);
        st.draw_fbo = fbo;
    } else if (target == GL_READ_FRAMEBUFFER_ENUM) {
        skip = (st.read_fbo == fbo);
        st.read_fbo = fbo;
    }
    if (skip) {
        ++t_elided;
        return;
    }
    ++t_applied;
    ensure_procs();
    if (s_procs.glBindFramebuffer) s_procs.glBindFramebuffer(target, fbo);
}

void libre_gl_backend_active_texture(unsigned int unit) {
    LibreGLStateCache& st = current_state();
    unsigned int idx = (unit >= GL_TEXTURE0_ENUM) ? (unit - GL_TEXTURE0_ENUM) : unit;
    if (idx < static_cast<unsigned int>(kMaxTexUnits) && st.active_tex_unit == idx) {
        ++t_elided;
        return;
    }
    st.active_tex_unit = (idx < static_cast<unsigned int>(kMaxTexUnits)) ? idx : kUnknownU32;
    ++t_applied;
    ensure_procs();
    if (s_procs.glActiveTexture) s_procs.glActiveTexture(GL_TEXTURE0_ENUM + idx);
}

void libre_gl_backend_bind_texture(unsigned int target, unsigned int tex) {
    LibreGLStateCache& st = current_state();
    unsigned int idx = st.active_tex_unit;
    if (idx < static_cast<unsigned int>(kMaxTexUnits)) {
        unsigned int* slot = tex_slot_for_target(st, idx, target);
        if (slot) {
            if (*slot == tex) {
                ++t_elided;
                return;
            }
            *slot = tex;
        }
    }
    ++t_applied;
    ensure_procs();
    if (s_procs.glBindTexture) s_procs.glBindTexture(target, tex);
}

void libre_gl_backend_bind_sampler(unsigned int unit, unsigned int sampler) {
    LibreGLStateCache& st = current_state();
    if (unit < static_cast<unsigned int>(kMaxTexUnits)) {
        if (st.sampler[unit] == sampler) {
            ++t_elided;
            return;
        }
        st.sampler[unit] = sampler;
    }
    ++t_applied;
    ensure_procs();
    if (s_procs.glBindSampler) s_procs.glBindSampler(unit, sampler);
}

void libre_gl_backend_depth_mask(bool flag) {
    LibreGLStateCache& st = current_state();
    if (st.depth_mask_known && st.depth_mask == flag) {
        ++t_elided;
        return;
    }
    st.depth_mask_known = true;
    st.depth_mask = flag;
    ++t_applied;
    ensure_procs();
    if (s_procs.glDepthMask) s_procs.glDepthMask(flag ? 1 : 0);
}

void libre_gl_backend_color_mask(bool r, bool g, bool b, bool a) {
    LibreGLStateCache& st = current_state();
    uint8_t packed = static_cast<uint8_t>((r ? 1u : 0u) | (g ? 2u : 0u) | (b ? 4u : 0u) | (a ? 8u : 0u));
    if (st.color_mask == packed) {
        ++t_elided;
        return;
    }
    st.color_mask = packed;
    ++t_applied;
    ensure_procs();
    if (s_procs.glColorMask) s_procs.glColorMask(r ? 1 : 0, g ? 1 : 0, b ? 1 : 0, a ? 1 : 0);
}

void libre_gl_backend_depth_func(unsigned int func) {
    LibreGLStateCache& st = current_state();
    if (st.depth_func == func) {
        ++t_elided;
        return;
    }
    st.depth_func = func;
    ++t_applied;
    ensure_procs();
    if (s_procs.glDepthFunc) s_procs.glDepthFunc(func);
}

void libre_gl_backend_cull_face(unsigned int mode) {
    LibreGLStateCache& st = current_state();
    if (st.cull_face_mode == mode) {
        ++t_elided;
        return;
    }
    st.cull_face_mode = mode;
    ++t_applied;
    ensure_procs();
    if (s_procs.glCullFace) s_procs.glCullFace(mode);
}

void libre_gl_backend_front_face(unsigned int mode) {
    LibreGLStateCache& st = current_state();
    if (st.front_face_mode == mode) {
        ++t_elided;
        return;
    }
    st.front_face_mode = mode;
    ++t_applied;
    ensure_procs();
    if (s_procs.glFrontFace) s_procs.glFrontFace(mode);
}

void libre_gl_backend_blend_func(unsigned int sfactor, unsigned int dfactor) {
    LibreGLStateCache& st = current_state();
    if (st.blend_func_known &&
        st.blend_src_rgb == sfactor && st.blend_dst_rgb == dfactor &&
        st.blend_src_alpha == sfactor && st.blend_dst_alpha == dfactor) {
        ++t_elided;
        return;
    }
    st.blend_func_known = true;
    st.blend_src_rgb = sfactor;
    st.blend_dst_rgb = dfactor;
    st.blend_src_alpha = sfactor;
    st.blend_dst_alpha = dfactor;
    ++t_applied;
    ensure_procs();
    if (s_procs.glBlendFunc) s_procs.glBlendFunc(sfactor, dfactor);
}

void libre_gl_backend_blend_func_separate(
        unsigned int src_rgb,
        unsigned int dst_rgb,
        unsigned int src_alpha,
        unsigned int dst_alpha) {
    LibreGLStateCache& st = current_state();
    if (st.blend_func_known &&
        st.blend_src_rgb == src_rgb && st.blend_dst_rgb == dst_rgb &&
        st.blend_src_alpha == src_alpha && st.blend_dst_alpha == dst_alpha) {
        ++t_elided;
        return;
    }
    st.blend_func_known = true;
    st.blend_src_rgb = src_rgb;
    st.blend_dst_rgb = dst_rgb;
    st.blend_src_alpha = src_alpha;
    st.blend_dst_alpha = dst_alpha;
    ++t_applied;
    ensure_procs();
    if (s_procs.glBlendFuncSeparate) {
        s_procs.glBlendFuncSeparate(src_rgb, dst_rgb, src_alpha, dst_alpha);
    }
}

void libre_gl_backend_blend_equation(unsigned int mode) {
    LibreGLStateCache& st = current_state();
    if (st.blend_eq_known && st.blend_eq_rgb == mode && st.blend_eq_alpha == mode) {
        ++t_elided;
        return;
    }
    st.blend_eq_known = true;
    st.blend_eq_rgb = mode;
    st.blend_eq_alpha = mode;
    ++t_applied;
    ensure_procs();
    if (s_procs.glBlendEquation) s_procs.glBlendEquation(mode);
}

void libre_gl_backend_blend_equation_separate(unsigned int mode_rgb, unsigned int mode_alpha) {
    LibreGLStateCache& st = current_state();
    if (st.blend_eq_known && st.blend_eq_rgb == mode_rgb && st.blend_eq_alpha == mode_alpha) {
        ++t_elided;
        return;
    }
    st.blend_eq_known = true;
    st.blend_eq_rgb = mode_rgb;
    st.blend_eq_alpha = mode_alpha;
    ++t_applied;
    ensure_procs();
    if (s_procs.glBlendEquationSeparate) s_procs.glBlendEquationSeparate(mode_rgb, mode_alpha);
}

void libre_gl_backend_polygon_offset(float factor, float units) {
    LibreGLStateCache& st = current_state();
    if (st.poly_offset_known &&
        float_eq_exact(st.poly_factor, factor) &&
        float_eq_exact(st.poly_units, units)) {
        ++t_elided;
        return;
    }
    st.poly_offset_known = true;
    st.poly_factor = factor;
    st.poly_units = units;
    ++t_applied;
    ensure_procs();
    if (s_procs.glPolygonOffset) s_procs.glPolygonOffset(factor, units);
}

void libre_gl_backend_viewport(int x, int y, int width, int height) {
    LibreGLStateCache& st = current_state();
    if (st.viewport_known &&
        st.vp_x == x && st.vp_y == y && st.vp_w == width && st.vp_h == height) {
        ++t_elided;
        return;
    }
    st.viewport_known = true;
    st.vp_x = x;
    st.vp_y = y;
    st.vp_w = width;
    st.vp_h = height;

    if (width > 0 && height > 0 && (st.draw_fbo == 0 || st.draw_fbo == kUnknownU32)) {
        s_default_vp_x.store(x, std::memory_order_relaxed);
        s_default_vp_y.store(y, std::memory_order_relaxed);
        s_default_vp_w.store(width, std::memory_order_release);
        s_default_vp_h.store(height, std::memory_order_release);
    }

    ++t_applied;
    ensure_procs();
    if (s_procs.glViewport) s_procs.glViewport(x, y, width, height);
}

void libre_gl_backend_scissor(int x, int y, int width, int height) {
    LibreGLStateCache& st = current_state();
    if (st.scissor_known &&
        st.sc_x == x && st.sc_y == y && st.sc_w == width && st.sc_h == height) {
        ++t_elided;
        return;
    }
    st.scissor_known = true;
    st.sc_x = x;
    st.sc_y = y;
    st.sc_w = width;
    st.sc_h = height;
    ++t_applied;
    ensure_procs();
    if (s_procs.glScissor) s_procs.glScissor(x, y, width, height);
}

void libre_gl_backend_delete_program(unsigned int program) {
    if (program != 0) {
        LibreGLStateCache& st = current_state();
        if (st.program == program) st.program = kUnknownU32;
    }
    ensure_procs();
    if (s_procs.glDeleteProgram) s_procs.glDeleteProgram(program);
}

void libre_gl_backend_delete_vaos(int n, const unsigned int* arrays) {
    if (arrays && n > 0) {
        LibreGLStateCache& st = current_state();
        for (int i = 0; i < n; ++i) {
            if (arrays[i] != 0 && arrays[i] == st.vao) {
                st.vao = 0;
                st.element_buffer = kUnknownU32;
            }
        }
    }
    ensure_procs();
    if (s_procs.glDeleteVertexArrays) s_procs.glDeleteVertexArrays(n, arrays);
}

void libre_gl_backend_delete_buffers(int n, const unsigned int* buffers) {
    if (buffers && n > 0) {
        LibreGLStateCache& st = current_state();
        for (int i = 0; i < n; ++i) {
            unsigned int b = buffers[i];
            if (b == 0) continue;
            if (st.array_buffer == b) st.array_buffer = 0;
            if (st.element_buffer == b) st.element_buffer = 0;
            if (st.uniform_buffer == b) st.uniform_buffer = 0;
            if (st.ssbo_buffer == b) st.ssbo_buffer = 0;
            if (st.copy_read_buffer == b) st.copy_read_buffer = 0;
            if (st.copy_write_buffer == b) st.copy_write_buffer = 0;
        }
    }
    ensure_procs();
    if (s_procs.glDeleteBuffers) s_procs.glDeleteBuffers(n, buffers);
}

void libre_gl_backend_delete_textures(int n, const unsigned int* textures) {
    if (textures && n > 0) {
        LibreGLStateCache& st = current_state();
        for (int i = 0; i < n; ++i) {
            unsigned int tex = textures[i];
            if (tex == 0) continue;
            for (int u = 0; u < kMaxTexUnits; ++u) {
                if (st.tex_2d[u] == tex) st.tex_2d[u] = 0;
                if (st.tex_3d[u] == tex) st.tex_3d[u] = 0;
                if (st.tex_cube[u] == tex) st.tex_cube[u] = 0;
                if (st.tex_2d_array[u] == tex) st.tex_2d_array[u] = 0;
            }
        }
    }
    ensure_procs();
    if (s_procs.glDeleteTextures) s_procs.glDeleteTextures(n, textures);
}

void libre_gl_backend_delete_framebuffers(int n, const unsigned int* framebuffers) {
    if (framebuffers && n > 0) {
        LibreGLStateCache& st = current_state();
        for (int i = 0; i < n; ++i) {
            unsigned int fbo = framebuffers[i];
            if (fbo == 0) continue;
            if (st.draw_fbo == fbo) st.draw_fbo = 0;
            if (st.read_fbo == fbo) st.read_fbo = 0;
        }
    }
    ensure_procs();
    if (s_procs.glDeleteFramebuffers) s_procs.glDeleteFramebuffers(n, framebuffers);
}

void libre_gl_backend_delete_samplers(int n, const unsigned int* samplers) {
    if (samplers && n > 0) {
        LibreGLStateCache& st = current_state();
        for (int i = 0; i < n; ++i) {
            unsigned int s = samplers[i];
            if (s == 0) continue;
            for (int u = 0; u < kMaxTexUnits; ++u) {
                if (st.sampler[u] == s) st.sampler[u] = 0;
            }
        }
    }
    ensure_procs();
    if (s_procs.glDeleteSamplers) s_procs.glDeleteSamplers(n, samplers);
}

void libre_gl_backend_on_frame_swap(int egl_surf_w, int egl_surf_h) {
    flush_thread_stats();
    if (egl_surf_w > 0 && egl_surf_h > 0) {
        s_egl_surf_w.store(egl_surf_w, std::memory_order_release);
        s_egl_surf_h.store(egl_surf_h, std::memory_order_release);
    }
}

bool libre_gl_backend_get_live_viewport_metrics(int out6[6]) {
    if (!out6) return false;
    int vx = s_default_vp_x.load(std::memory_order_relaxed);
    int vy = s_default_vp_y.load(std::memory_order_relaxed);
    int vw = s_default_vp_w.load(std::memory_order_acquire);
    int vh = s_default_vp_h.load(std::memory_order_acquire);
    int sw = s_egl_surf_w.load(std::memory_order_acquire);
    int sh = s_egl_surf_h.load(std::memory_order_acquire);
    out6[0] = vx;
    out6[1] = vy;
    out6[2] = vw;
    out6[3] = vh;
    out6[4] = sw;
    out6[5] = sh;
    return (vw > 0 && vh > 0) || (sw > 0 && sh > 0);
}

bool libre_gl_backend_try_get_draw_fbo(unsigned int* out_fbo) {
    if (!out_fbo) return false;
    LibreGLStateCache& st = current_state();
    if (st.draw_fbo == kUnknownU32) return false;
    *out_fbo = st.draw_fbo;
    return true;
}

bool libre_gl_backend_try_get_viewport(int out4[4]) {
    if (!out4) return false;
    LibreGLStateCache& st = current_state();
    if (!st.viewport_known) return false;
    out4[0] = st.vp_x;
    out4[1] = st.vp_y;
    out4[2] = st.vp_w;
    out4[3] = st.vp_h;
    return true;
}

void libre_gl_backend_multi_draw_arrays(
        unsigned int mode,
        const int* first,
        const int* count,
        int drawcount) {
    if (!first || !count || drawcount <= 0) return;
    ensure_procs();
    ++t_draws;
    if (!s_disable_multidraw.load(std::memory_order_relaxed) && s_procs.glMultiDrawArrays) {
        s_procs.glMultiDrawArrays(mode, first, count, drawcount);
        return;
    }
    if (!s_procs.glDrawArrays) return;
    ++t_mdi_emu;
    for (int i = 0; i < drawcount; ++i) {
        if (count[i] > 0) s_procs.glDrawArrays(mode, first[i], count[i]);
    }
}

void libre_gl_backend_multi_draw_elements(
        unsigned int mode,
        const int* count,
        unsigned int type,
        const void* const* indices,
        int drawcount) {
    if (!count || !indices || drawcount <= 0) return;
    ensure_procs();
    ++t_draws;
    if (!s_disable_multidraw.load(std::memory_order_relaxed) && s_procs.glMultiDrawElements) {
        s_procs.glMultiDrawElements(mode, count, type, indices, drawcount);
        return;
    }
    if (!s_procs.glDrawElements) return;
    ++t_mdi_emu;
    for (int i = 0; i < drawcount; ++i) {
        if (count[i] > 0) s_procs.glDrawElements(mode, count[i], type, indices[i]);
    }
}

void libre_gl_backend_multi_draw_elements_base_vertex(
        unsigned int mode,
        const int* count,
        unsigned int type,
        const void* const* indices,
        int drawcount,
        const int* basevertex) {
    if (!count || !indices || !basevertex || drawcount <= 0) return;
    ensure_procs();
    ++t_draws;
    if (!s_disable_multidraw.load(std::memory_order_relaxed) && s_procs.glMultiDrawElementsBaseVertex) {
        s_procs.glMultiDrawElementsBaseVertex(mode, count, type, indices, drawcount, basevertex);
        return;
    }
    ++t_mdi_emu;
    for (int i = 0; i < drawcount; ++i) {
        if (count[i] <= 0) continue;
        if (s_procs.glDrawElementsBaseVertex) {
            s_procs.glDrawElementsBaseVertex(mode, count[i], type, indices[i], basevertex[i]);
        } else if (s_procs.glDrawElements) {
            s_procs.glDrawElements(mode, count[i], type, indices[i]);
        }
    }
}

void libre_gl_backend_named_buffer_data(
        unsigned int buffer,
        ptrdiff_t size,
        const void* data,
        unsigned int usage) {
    ensure_procs();
    if (s_procs.glNamedBufferData) {
        s_procs.glNamedBufferData(buffer, size, data, usage);
        return;
    }
    if (!s_procs.glBindBuffer || !s_procs.glBufferData) return;
    LibreGLStateCache& st = current_state();
    // Use COPY_WRITE_BUFFER so GL_ARRAY_BUFFER and VAO element buffer state stay untouched
    unsigned int prev = st.copy_write_buffer;
    s_procs.glBindBuffer(GL_COPY_WRITE_BUFFER_ENUM, buffer);
    s_procs.glBufferData(GL_COPY_WRITE_BUFFER_ENUM, size, data, usage);
    if (prev != kUnknownU32) {
        s_procs.glBindBuffer(GL_COPY_WRITE_BUFFER_ENUM, prev);
    } else {
        st.copy_write_buffer = buffer;
    }
}

void libre_gl_backend_named_buffer_sub_data(
        unsigned int buffer,
        ptrdiff_t offset,
        ptrdiff_t size,
        const void* data) {
    ensure_procs();
    if (s_procs.glNamedBufferSubData) {
        s_procs.glNamedBufferSubData(buffer, offset, size, data);
        return;
    }
    if (!s_procs.glBindBuffer || !s_procs.glBufferSubData) return;
    LibreGLStateCache& st = current_state();
    unsigned int prev = st.copy_write_buffer;
    s_procs.glBindBuffer(GL_COPY_WRITE_BUFFER_ENUM, buffer);
    s_procs.glBufferSubData(GL_COPY_WRITE_BUFFER_ENUM, offset, size, data);
    if (prev != kUnknownU32) {
        s_procs.glBindBuffer(GL_COPY_WRITE_BUFFER_ENUM, prev);
    } else {
        st.copy_write_buffer = buffer;
    }
}

void libre_gl_backend_bind_texture_unit(unsigned int unit, unsigned int texture) {
    ensure_procs();
    LibreGLStateCache& st = current_state();
    if (s_procs.glBindTextureUnit) {
        s_procs.glBindTextureUnit(unit, texture);
        if (unit < static_cast<unsigned int>(kMaxTexUnits)) {
            st.tex_2d[unit] = kUnknownU32;
            st.tex_3d[unit] = kUnknownU32;
            st.tex_cube[unit] = kUnknownU32;
            st.tex_2d_array[unit] = kUnknownU32;
        }
        return;
    }
    unsigned int prev = st.active_tex_unit;
    libre_gl_backend_active_texture(unit);
    libre_gl_backend_bind_texture(GL_TEXTURE_2D_ENUM, texture);
    if (prev != kUnknownU32 && prev != unit) {
        libre_gl_backend_active_texture(prev);
    }
}

const unsigned char* libre_gl_backend_get_string(unsigned int name) {
    switch (name) {
        case GL_VERSION_ENUM:
            return reinterpret_cast<const unsigned char*>(s_gl_version);
        case GL_SHADING_LANGUAGE_ENUM:
            return reinterpret_cast<const unsigned char*>(s_glsl_version);
        case GL_RENDERER_ENUM:
            return reinterpret_cast<const unsigned char*>("LibreGL (LibreMobile Fast Path)");
        case GL_VENDOR_ENUM:
            return reinterpret_cast<const unsigned char*>("LibreLauncher");
        case GL_EXTENSIONS_ENUM:
            return reinterpret_cast<const unsigned char*>(kExtensionsBase);
        default:
            return nullptr;
    }
}

uint64_t libre_gl_backend_hash_shader(const char* src, size_t len) {
    // 64-bit FNV-1a
    uint64_t h = 14695981039346656037ULL;
    if (!src) return h;
    for (size_t i = 0; i < len; ++i) {
        h ^= static_cast<unsigned char>(src[i]);
        h *= 1099511628211ULL;
    }
    return h;
}

bool libre_gl_backend_cache_lookup(uint64_t key, uint32_t* out_program_format) {
    uint64_t ek = encode_cache_key(key);
    size_t idx = static_cast<size_t>(ek) & kCacheMask;
    pthread_mutex_lock(&s_cache_lock);
    for (size_t step = 0; step < kCacheCapacity; ++step) {
        const CacheEntry& e = s_cache[(idx + step) & kCacheMask];
        if (e.key == ek) {
            if (out_program_format) *out_program_format = e.format;
            pthread_mutex_unlock(&s_cache_lock);
            s_cache_hits.fetch_add(1, std::memory_order_relaxed);
            return true;
        }
        if (e.key == 0) {
            break;
        }
    }
    pthread_mutex_unlock(&s_cache_lock);
    s_cache_misses.fetch_add(1, std::memory_order_relaxed);
    return false;
}

void libre_gl_backend_cache_store(uint64_t key, uint32_t program_format) {
    uint64_t ek = encode_cache_key(key);
    pthread_mutex_lock(&s_cache_lock);
    cache_insert_locked(ek, program_format);
    pthread_mutex_unlock(&s_cache_lock);
}

const char* libre_gl_backend_get_stats_json(void) {
    flush_thread_stats();
    snprintf(s_stats_buf, sizeof(s_stats_buf),
             "{\"active\":%s,\"stateElided\":%llu,\"stateApplied\":%llu,"
             "\"drawCalls\":%llu,\"multidrawEmulated\":%llu,"
             "\"cacheHits\":%llu,\"cacheMisses\":%llu,\"cachedEntries\":%u}",
             s_active.load(std::memory_order_acquire) ? "true" : "false",
             (unsigned long long)s_state_elided.load(std::memory_order_relaxed),
             (unsigned long long)s_state_applied.load(std::memory_order_relaxed),
             (unsigned long long)s_draw_calls.load(std::memory_order_relaxed),
             (unsigned long long)s_multidraw_emulated.load(std::memory_order_relaxed),
             (unsigned long long)s_cache_hits.load(std::memory_order_relaxed),
             (unsigned long long)s_cache_misses.load(std::memory_order_relaxed),
             s_cache_count);
    return s_stats_buf;
}

} // extern "C"
