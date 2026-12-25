#include "libregl_backend.h"
#include "libremobile_caps.h"

#include <android/log.h>
#include <atomic>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <pthread.h>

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
#define GL_TEXTURE_2D_ENUM            0x0DE1u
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

// Desktop-only caps silently filtered on strict GLES3 drivers
#define GL_LINE_SMOOTH_ENUM           0x0B20u
#define GL_POINT_SMOOTH_ENUM          0x0B10u
#define GL_POLYGON_SMOOTH_ENUM        0x0B41u
#define GL_DEPTH_CLAMP_ENUM           0x864Fu
#define GL_TEXTURE_CUBE_SEAMLESS_ENUM 0x884Fu
#define GL_PROGRAM_POINT_SIZE_ENUM    0x8642u
#define GL_MULTISAMPLE_ENUM           0x809Du

static constexpr int MAX_TEX_UNITS = 32;
static constexpr int MAX_CACHE_ENTRIES = 1024;
static constexpr uint32_t CACHE_MAGIC = 0x4C474C31u; // "LGL1"

struct CacheEntry {
    uint64_t key;
    uint32_t format;
};

struct LibreGLStateCache {
    bool depth_test = false;
    bool cull_face = false;
    bool blend = false;
    bool scissor = false;
    bool polygon_offset_fill = false;
    bool depth_mask = true;
    uint8_t color_mask = 0x0Fu;
    float poly_factor = 0.0f;
    float poly_units = 0.0f;

    unsigned int program = 0;
    unsigned int vao = 0;
    unsigned int array_buffer = 0;
    unsigned int element_buffer = 0;
    unsigned int draw_fbo = 0;
    unsigned int read_fbo = 0;
    unsigned int active_tex_unit = 0;
    unsigned int tex_2d[MAX_TEX_UNITS] = {};
    unsigned int tex_cube[MAX_TEX_UNITS] = {};
    unsigned int tex_2d_array[MAX_TEX_UNITS] = {};
};

// Resolved lazily via dlsym(RTLD_DEFAULT, ...) to stay safe across Zink/GLES/angle
struct GlProcs {
    bool resolved = false;
    void (*glEnable)(unsigned int) = nullptr;
    void (*glDisable)(unsigned int) = nullptr;
    void (*glUseProgram)(unsigned int) = nullptr;
    void (*glBindVertexArray)(unsigned int) = nullptr;
    void (*glBindBuffer)(unsigned int, unsigned int) = nullptr;
    void (*glBufferData)(unsigned int, ptrdiff_t, const void*, unsigned int) = nullptr;
    void (*glBufferSubData)(unsigned int, ptrdiff_t, ptrdiff_t, const void*) = nullptr;
    void (*glBindFramebuffer)(unsigned int, unsigned int) = nullptr;
    void (*glActiveTexture)(unsigned int) = nullptr;
    void (*glBindTexture)(unsigned int, unsigned int) = nullptr;
    void (*glDepthMask)(unsigned char) = nullptr;
    void (*glColorMask)(unsigned char, unsigned char, unsigned char, unsigned char) = nullptr;
    void (*glPolygonOffset)(float, float) = nullptr;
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

static std::atomic<uint64_t> s_state_elided{0};
static std::atomic<uint64_t> s_state_applied{0};
static std::atomic<uint64_t> s_draw_calls{0};
static std::atomic<uint64_t> s_multidraw_emulated{0};
static std::atomic<uint64_t> s_cache_hits{0};
static std::atomic<uint64_t> s_cache_misses{0};

static LibreGLStateCache s_state;
static GlProcs s_procs;
static pthread_mutex_t s_cache_lock = PTHREAD_MUTEX_INITIALIZER;
static CacheEntry s_cache[MAX_CACHE_ENTRIES];
static int s_cache_count = 0;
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

static void resolve_procs() {
    if (s_procs.resolved) return;
    s_procs.resolved = true;
    auto sym = [](const char* n) -> void* { return dlsym(RTLD_DEFAULT, n); };
    s_procs.glEnable = reinterpret_cast<decltype(s_procs.glEnable)>(sym("glEnable"));
    s_procs.glDisable = reinterpret_cast<decltype(s_procs.glDisable)>(sym("glDisable"));
    s_procs.glUseProgram = reinterpret_cast<decltype(s_procs.glUseProgram)>(sym("glUseProgram"));
    s_procs.glBindVertexArray = reinterpret_cast<decltype(s_procs.glBindVertexArray)>(sym("glBindVertexArray"));
    s_procs.glBindBuffer = reinterpret_cast<decltype(s_procs.glBindBuffer)>(sym("glBindBuffer"));
    s_procs.glBufferData = reinterpret_cast<decltype(s_procs.glBufferData)>(sym("glBufferData"));
    s_procs.glBufferSubData = reinterpret_cast<decltype(s_procs.glBufferSubData)>(sym("glBufferSubData"));
    s_procs.glBindFramebuffer = reinterpret_cast<decltype(s_procs.glBindFramebuffer)>(sym("glBindFramebuffer"));
    s_procs.glActiveTexture = reinterpret_cast<decltype(s_procs.glActiveTexture)>(sym("glActiveTexture"));
    s_procs.glBindTexture = reinterpret_cast<decltype(s_procs.glBindTexture)>(sym("glBindTexture"));
    s_procs.glDepthMask = reinterpret_cast<decltype(s_procs.glDepthMask)>(sym("glDepthMask"));
    s_procs.glColorMask = reinterpret_cast<decltype(s_procs.glColorMask)>(sym("glColorMask"));
    s_procs.glPolygonOffset = reinterpret_cast<decltype(s_procs.glPolygonOffset)>(sym("glPolygonOffset"));
    s_procs.glDrawArrays = reinterpret_cast<decltype(s_procs.glDrawArrays)>(sym("glDrawArrays"));
    s_procs.glDrawElements = reinterpret_cast<decltype(s_procs.glDrawElements)>(sym("glDrawElements"));
    s_procs.glDrawElementsBaseVertex = reinterpret_cast<decltype(s_procs.glDrawElementsBaseVertex)>(sym("glDrawElementsBaseVertex"));
    s_procs.glMultiDrawArrays = reinterpret_cast<decltype(s_procs.glMultiDrawArrays)>(sym("glMultiDrawArrays"));
    s_procs.glMultiDrawElements = reinterpret_cast<decltype(s_procs.glMultiDrawElements)>(sym("glMultiDrawElements"));
    s_procs.glMultiDrawElementsBaseVertex = reinterpret_cast<decltype(s_procs.glMultiDrawElementsBaseVertex)>(sym("glMultiDrawElementsBaseVertex"));
}

static bool is_desktop_only_cap(unsigned int cap) {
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

static void load_cache_file() {
    if (s_cache_path[0] == '\0') return;
    FILE* f = fopen(s_cache_path, "rb");
    if (!f) return;
    uint32_t magic = 0;
    uint32_t count = 0;
    if (fread(&magic, sizeof(magic), 1, f) == 1 && magic == CACHE_MAGIC &&
        fread(&count, sizeof(count), 1, f) == 1 && count <= MAX_CACHE_ENTRIES) {
        size_t got = fread(s_cache, sizeof(CacheEntry), count, f);
        s_cache_count = static_cast<int>(got);
    }
    fclose(f);
}

static void save_cache_file() {
    if (s_cache_path[0] == '\0' || s_cache_count <= 0) return;
    FILE* f = fopen(s_cache_path, "wb");
    if (!f) return;
    uint32_t magic = CACHE_MAGIC;
    uint32_t count = static_cast<uint32_t>(s_cache_count);
    fwrite(&magic, sizeof(magic), 1, f);
    fwrite(&count, sizeof(count), 1, f);
    fwrite(s_cache, sizeof(CacheEntry), count, f);
    fclose(f);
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

    libre_gl_backend_reset_state_cache();
    resolve_procs();

    pthread_mutex_lock(&s_cache_lock);
    s_cache_count = 0;
    s_cache_path[0] = '\0';
    if (cache_dir && cache_dir[0] != '\0' && (cap_mask & CAP_SHADER_BINARY_CACHE)) {
        snprintf(s_cache_path, sizeof(s_cache_path), "%s/libregl_cache.bin", cache_dir);
        load_cache_file();
    }
    pthread_mutex_unlock(&s_cache_lock);

    s_active.store(true, std::memory_order_release);
    LOGI("LibreGL backend active (adreno=%d, mali=%d, xclipse=%d, caps=0x%llx, cached=%d)",
         is_adreno, is_mali, is_xclipse, (unsigned long long)cap_mask, s_cache_count);
}

void libre_gl_backend_shutdown(void) {
    if (!s_active.exchange(false, std::memory_order_acq_rel)) return;
    pthread_mutex_lock(&s_cache_lock);
    if (s_cap_mask.load(std::memory_order_relaxed) & CAP_SHADER_BINARY_CACHE) {
        save_cache_file();
    }
    pthread_mutex_unlock(&s_cache_lock);
    LOGI("LibreGL shutdown (elided=%llu, applied=%llu, draws=%llu, mdi_emu=%llu)",
         (unsigned long long)s_state_elided.load(),
         (unsigned long long)s_state_applied.load(),
         (unsigned long long)s_draw_calls.load(),
         (unsigned long long)s_multidraw_emulated.load());
}

bool libre_gl_backend_is_active(void) {
    return s_active.load(std::memory_order_acquire);
}

void libre_gl_backend_reset_state_cache(void) {
    s_state = LibreGLStateCache{};
}

void libre_gl_backend_set_cap(unsigned int cap, bool enabled) {
    if (is_desktop_only_cap(cap)) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    bool* slot = nullptr;
    switch (cap) {
        case GL_DEPTH_TEST_ENUM: slot = &s_state.depth_test; break;
        case GL_CULL_FACE_ENUM: slot = &s_state.cull_face; break;
        case GL_BLEND_ENUM: slot = &s_state.blend; break;
        case GL_SCISSOR_TEST_ENUM: slot = &s_state.scissor; break;
        case GL_POLYGON_OFFSET_FILL_ENUM: slot = &s_state.polygon_offset_fill; break;
        default: break;
    }
    if (slot) {
        if (*slot == enabled) {
            s_state_elided.fetch_add(1, std::memory_order_relaxed);
            return;
        }
        *slot = enabled;
    }
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (enabled && s_procs.glEnable) s_procs.glEnable(cap);
    else if (!enabled && s_procs.glDisable) s_procs.glDisable(cap);
}

void libre_gl_backend_use_program(unsigned int program) {
    if (s_state.program == program) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    s_state.program = program;
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glUseProgram) s_procs.glUseProgram(program);
}

void libre_gl_backend_bind_vao(unsigned int vao) {
    if (s_state.vao == vao) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    s_state.vao = vao;
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glBindVertexArray) s_procs.glBindVertexArray(vao);
}

void libre_gl_backend_bind_buffer(unsigned int target, unsigned int buffer) {
    unsigned int* slot = nullptr;
    if (target == GL_ARRAY_BUFFER_ENUM) slot = &s_state.array_buffer;
    else if (target == GL_ELEMENT_ARRAY_BUFFER_ENUM) slot = &s_state.element_buffer;
    if (slot) {
        if (*slot == buffer) {
            s_state_elided.fetch_add(1, std::memory_order_relaxed);
            return;
        }
        *slot = buffer;
    }
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glBindBuffer) s_procs.glBindBuffer(target, buffer);
}

void libre_gl_backend_bind_framebuffer(unsigned int target, unsigned int fbo) {
    bool skip = false;
    if (target == GL_FRAMEBUFFER_ENUM) {
        skip = (s_state.draw_fbo == fbo && s_state.read_fbo == fbo);
        s_state.draw_fbo = fbo;
        s_state.read_fbo = fbo;
    } else if (target == GL_DRAW_FRAMEBUFFER_ENUM) {
        skip = (s_state.draw_fbo == fbo);
        s_state.draw_fbo = fbo;
    } else if (target == GL_READ_FRAMEBUFFER_ENUM) {
        skip = (s_state.read_fbo == fbo);
        s_state.read_fbo = fbo;
    }
    if (skip) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glBindFramebuffer) s_procs.glBindFramebuffer(target, fbo);
}

void libre_gl_backend_active_texture(unsigned int unit) {
    unsigned int idx = (unit >= GL_TEXTURE0_ENUM) ? (unit - GL_TEXTURE0_ENUM) : unit;
    if (idx < MAX_TEX_UNITS && s_state.active_tex_unit == idx) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    if (idx < MAX_TEX_UNITS) s_state.active_tex_unit = idx;
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glActiveTexture) s_procs.glActiveTexture(GL_TEXTURE0_ENUM + idx);
}

void libre_gl_backend_bind_texture(unsigned int target, unsigned int tex) {
    unsigned int idx = s_state.active_tex_unit;
    if (idx < MAX_TEX_UNITS) {
        unsigned int* slot = nullptr;
        if (target == GL_TEXTURE_2D_ENUM) slot = &s_state.tex_2d[idx];
        else if (target == GL_TEXTURE_CUBE_MAP_ENUM) slot = &s_state.tex_cube[idx];
        else if (target == GL_TEXTURE_2D_ARRAY_ENUM) slot = &s_state.tex_2d_array[idx];
        if (slot) {
            if (*slot == tex) {
                s_state_elided.fetch_add(1, std::memory_order_relaxed);
                return;
            }
            *slot = tex;
        }
    }
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glBindTexture) s_procs.glBindTexture(target, tex);
}

void libre_gl_backend_depth_mask(bool flag) {
    if (s_state.depth_mask == flag) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    s_state.depth_mask = flag;
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glDepthMask) s_procs.glDepthMask(flag ? 1 : 0);
}

void libre_gl_backend_color_mask(bool r, bool g, bool b, bool a) {
    uint8_t packed = (r ? 1u : 0u) | (g ? 2u : 0u) | (b ? 4u : 0u) | (a ? 8u : 0u);
    if (s_state.color_mask == packed) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    s_state.color_mask = packed;
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glColorMask) s_procs.glColorMask(r ? 1 : 0, g ? 1 : 0, b ? 1 : 0, a ? 1 : 0);
}

void libre_gl_backend_polygon_offset(float factor, float units) {
    if (s_state.poly_factor == factor && s_state.poly_units == units) {
        s_state_elided.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    s_state.poly_factor = factor;
    s_state.poly_units = units;
    s_state_applied.fetch_add(1, std::memory_order_relaxed);
    resolve_procs();
    if (s_procs.glPolygonOffset) s_procs.glPolygonOffset(factor, units);
}

void libre_gl_backend_multi_draw_arrays(
        unsigned int mode,
        const int* first,
        const int* count,
        int drawcount) {
    if (!first || !count || drawcount <= 0) return;
    resolve_procs();
    s_draw_calls.fetch_add(1, std::memory_order_relaxed);
    if (!s_disable_multidraw.load(std::memory_order_relaxed) && s_procs.glMultiDrawArrays) {
        s_procs.glMultiDrawArrays(mode, first, count, drawcount);
        return;
    }
    if (!s_procs.glDrawArrays) return;
    s_multidraw_emulated.fetch_add(1, std::memory_order_relaxed);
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
    resolve_procs();
    s_draw_calls.fetch_add(1, std::memory_order_relaxed);
    if (!s_disable_multidraw.load(std::memory_order_relaxed) && s_procs.glMultiDrawElements) {
        s_procs.glMultiDrawElements(mode, count, type, indices, drawcount);
        return;
    }
    if (!s_procs.glDrawElements) return;
    s_multidraw_emulated.fetch_add(1, std::memory_order_relaxed);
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
    resolve_procs();
    s_draw_calls.fetch_add(1, std::memory_order_relaxed);
    if (!s_disable_multidraw.load(std::memory_order_relaxed) && s_procs.glMultiDrawElementsBaseVertex) {
        s_procs.glMultiDrawElementsBaseVertex(mode, count, type, indices, drawcount, basevertex);
        return;
    }
    s_multidraw_emulated.fetch_add(1, std::memory_order_relaxed);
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
    resolve_procs();
    if (!s_procs.glBindBuffer || !s_procs.glBufferData) return;
    unsigned int prev = s_state.array_buffer;
    s_procs.glBindBuffer(GL_ARRAY_BUFFER_ENUM, buffer);
    s_procs.glBufferData(GL_ARRAY_BUFFER_ENUM, size, data, usage);
    s_procs.glBindBuffer(GL_ARRAY_BUFFER_ENUM, prev);
}

void libre_gl_backend_named_buffer_sub_data(
        unsigned int buffer,
        ptrdiff_t offset,
        ptrdiff_t size,
        const void* data) {
    resolve_procs();
    if (!s_procs.glBindBuffer || !s_procs.glBufferSubData) return;
    unsigned int prev = s_state.array_buffer;
    s_procs.glBindBuffer(GL_ARRAY_BUFFER_ENUM, buffer);
    s_procs.glBufferSubData(GL_ARRAY_BUFFER_ENUM, offset, size, data);
    s_procs.glBindBuffer(GL_ARRAY_BUFFER_ENUM, prev);
}

void libre_gl_backend_bind_texture_unit(unsigned int unit, unsigned int texture) {
    unsigned int prev = s_state.active_tex_unit;
    libre_gl_backend_active_texture(unit);
    libre_gl_backend_bind_texture(GL_TEXTURE_2D_ENUM, texture);
    if (prev != unit) libre_gl_backend_active_texture(prev);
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
    pthread_mutex_lock(&s_cache_lock);
    for (int i = 0; i < s_cache_count; ++i) {
        if (s_cache[i].key == key) {
            if (out_program_format) *out_program_format = s_cache[i].format;
            pthread_mutex_unlock(&s_cache_lock);
            s_cache_hits.fetch_add(1, std::memory_order_relaxed);
            return true;
        }
    }
    pthread_mutex_unlock(&s_cache_lock);
    s_cache_misses.fetch_add(1, std::memory_order_relaxed);
    return false;
}

void libre_gl_backend_cache_store(uint64_t key, uint32_t program_format) {
    pthread_mutex_lock(&s_cache_lock);
    for (int i = 0; i < s_cache_count; ++i) {
        if (s_cache[i].key == key) {
            s_cache[i].format = program_format;
            pthread_mutex_unlock(&s_cache_lock);
            return;
        }
    }
    if (s_cache_count < MAX_CACHE_ENTRIES) {
        s_cache[s_cache_count++] = CacheEntry{key, program_format};
    } else {
        s_cache[key % MAX_CACHE_ENTRIES] = CacheEntry{key, program_format};
    }
    pthread_mutex_unlock(&s_cache_lock);
}

const char* libre_gl_backend_get_stats_json(void) {
    snprintf(s_stats_buf, sizeof(s_stats_buf),
             "{\"active\":%s,\"stateElided\":%llu,\"stateApplied\":%llu,"
             "\"drawCalls\":%llu,\"multidrawEmulated\":%llu,"
             "\"cacheHits\":%llu,\"cacheMisses\":%llu,\"cachedEntries\":%d}",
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
