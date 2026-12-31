#ifndef LIBREGL_BACKEND_H
#define LIBREGL_BACKEND_H

#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef void* (*LibreGLResolveProc)(const char* name);

/**
 * LibreGL backend inside LibreMobile (replaces Mesa Zink Kopper when selected).
 * Provides thread-local epoch-versioned TBDR state caching, native GPU multidraw
 * & DSA fast paths, live FBO-0 viewport / EGL surface tracking, and an O(1)
 * open-addressed FNV-1a shader format cache without creating a standalone renderer.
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

// Driver symbol resolver injection (avoids RTLD_DEFAULT against RTLD_LOCAL namespaces)
void libre_gl_backend_set_resolver(
        LibreGLResolveProc resolver,
        uint32_t egl_epoch,
        bool is_desktop_gl);

// State-cached wrappers (elides redundant GL calls on Mali/Adreno TBDR GPUs)
void libre_gl_backend_set_cap(unsigned int cap, bool enabled);
void libre_gl_backend_set_cap_i(unsigned int cap, unsigned int index, bool enabled);
void libre_gl_backend_use_program(unsigned int program);
void libre_gl_backend_bind_vao(unsigned int vao);
void libre_gl_backend_bind_buffer(unsigned int target, unsigned int buffer);
void libre_gl_backend_bind_framebuffer(unsigned int target, unsigned int fbo);
void libre_gl_backend_active_texture(unsigned int unit);
void libre_gl_backend_bind_texture(unsigned int target, unsigned int tex);
void libre_gl_backend_bind_sampler(unsigned int unit, unsigned int sampler);
void libre_gl_backend_depth_mask(bool flag);
void libre_gl_backend_color_mask(bool r, bool g, bool b, bool a);
void libre_gl_backend_depth_func(unsigned int func);
void libre_gl_backend_cull_face(unsigned int mode);
void libre_gl_backend_front_face(unsigned int mode);
void libre_gl_backend_blend_func(unsigned int sfactor, unsigned int dfactor);
void libre_gl_backend_blend_func_separate(
        unsigned int src_rgb,
        unsigned int dst_rgb,
        unsigned int src_alpha,
        unsigned int dst_alpha);
void libre_gl_backend_blend_equation(unsigned int mode);
void libre_gl_backend_blend_equation_separate(unsigned int mode_rgb, unsigned int mode_alpha);
void libre_gl_backend_polygon_offset(float factor, float units);
void libre_gl_backend_viewport(int x, int y, int width, int height);
void libre_gl_backend_scissor(int x, int y, int width, int height);

// Object-deletion & context invalidators (prevent recycled GL ID corruption)
void libre_gl_backend_delete_program(unsigned int program);
void libre_gl_backend_delete_vaos(int n, const unsigned int* arrays);
void libre_gl_backend_delete_buffers(int n, const unsigned int* buffers);
void libre_gl_backend_delete_textures(int n, const unsigned int* textures);
void libre_gl_backend_delete_framebuffers(int n, const unsigned int* framebuffers);
void libre_gl_backend_delete_samplers(int n, const unsigned int* samplers);
void libre_gl_backend_reset_state_cache(void);
void libre_gl_backend_invalidate_all(void);

// Per-frame swap hook & lock-free live viewport/surface queries (touch alignment + FSR1)
void libre_gl_backend_on_frame_swap(int egl_surf_w, int egl_surf_h);
bool libre_gl_backend_get_live_viewport_metrics(int out6[6]);
bool libre_gl_backend_try_get_draw_fbo(unsigned int* out_fbo);
bool libre_gl_backend_try_get_viewport(int out4[4]);

// Draw dispatch & multidraw fallback (native GPU path preferred when available)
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

// DSA GPU-native helpers with COPY_WRITE_BUFFER fallback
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

// Version/extension string synthesis & O(1) shader cache helpers
const unsigned char* libre_gl_backend_get_string(unsigned int name);
uint64_t libre_gl_backend_hash_shader(const char* src, size_t len);
bool libre_gl_backend_cache_lookup(uint64_t key, uint32_t* out_program_format);
void libre_gl_backend_cache_store(uint64_t key, uint32_t program_format);

// Returns static JSON diagnostics snapshot
const char* libre_gl_backend_get_stats_json(void);

#ifdef __cplusplus
}
#endif

#endif /* LIBREGL_BACKEND_H */
