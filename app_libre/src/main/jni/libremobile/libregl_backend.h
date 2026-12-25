#ifndef LIBREGL_BACKEND_H
#define LIBREGL_BACKEND_H

#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * LibreGL backend inside LibreMobile (replaces Mesa Zink Kopper when selected).
 * Provides zero-allocation TBDR state caching, multidraw emulation, desktop-GL /
 * DSA compatibility helpers, multisample FBO resolve fallback, and FNV-1a shader
 * binary caching without creating a standalone renderer.
 */
void libre_gl_backend_init(
        bool is_adreno,
        bool is_mali,
        bool is_xclipse,
        uint64_t cap_mask,
        bool disable_multidraw,
        const char* gl_version_override,
        const char* cache_dir);

void libre_gl_backend_shutdown(void);
bool libre_gl_backend_is_active(void);

// State-cached wrappers (elides redundant GL calls on Mali/Adreno TBDR GPUs)
void libre_gl_backend_set_cap(unsigned int cap, bool enabled);
void libre_gl_backend_use_program(unsigned int program);
void libre_gl_backend_bind_vao(unsigned int vao);
void libre_gl_backend_bind_buffer(unsigned int target, unsigned int buffer);
void libre_gl_backend_bind_framebuffer(unsigned int target, unsigned int fbo);
void libre_gl_backend_active_texture(unsigned int unit);
void libre_gl_backend_bind_texture(unsigned int target, unsigned int tex);
void libre_gl_backend_depth_mask(bool flag);
void libre_gl_backend_color_mask(bool r, bool g, bool b, bool a);
void libre_gl_backend_polygon_offset(float factor, float units);
void libre_gl_backend_reset_state_cache(void);

// Draw dispatch & multidraw fallback
void libre_gl_backend_multi_draw_arrays(
        unsigned int mode,
        const int* first,
        const int* count,
        int drawcount);
void libre_gl_backend_multi_draw_elements(
        unsigned int mode,
        const int* count,
        unsigned int type,
        const void* const* indices,
        int drawcount);
void libre_gl_backend_multi_draw_elements_base_vertex(
        unsigned int mode,
        const int* count,
        unsigned int type,
        const void* const* indices,
        int drawcount,
        const int* basevertex);

// DSA bind-and-restore compatibility helpers
void libre_gl_backend_named_buffer_data(
        unsigned int buffer,
        ptrdiff_t size,
        const void* data,
        unsigned int usage);
void libre_gl_backend_named_buffer_sub_data(
        unsigned int buffer,
        ptrdiff_t offset,
        ptrdiff_t size,
        const void* data);
void libre_gl_backend_bind_texture_unit(unsigned int unit, unsigned int texture);

// Version/extension string synthesis & shader cache helpers
const unsigned char* libre_gl_backend_get_string(unsigned int name);
uint64_t libre_gl_backend_hash_shader(const char* src, size_t len);
bool libre_gl_backend_cache_lookup(uint64_t key, uint32_t* out_program_format);
void libre_gl_backend_cache_store(uint64_t key, uint32_t program_format);

// Returns static/thread-local JSON diagnostics snapshot
const char* libre_gl_backend_get_stats_json(void);

#ifdef __cplusplus
}
#endif

#endif /* LIBREGL_BACKEND_H */
