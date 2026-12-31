use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::fs::File;
use std::io::{BufRead, BufReader};
use std::path::Path;

const MESA_ZINK_KEYS: &[&str] = &[
    "MESA_LOADER_DRIVER_OVERRIDE",
    "MESA_GLSL_VERSION_OVERRIDE",
    "MESA_GL_VERSION_OVERRIDE",
    "MESA_EXTENSION_OVERRIDE",
    "MESA_NO_ERROR",
    "MESA_DISK_CACHE_SINGLE_FILE",
    "MESA_DISK_CACHE_DISABLE",
    "MESA_SHADER_CACHE_DISABLE",
    "MESA_SHADER_CACHE_DIR",
    "MESA_SHADER_CACHE_MAX_SIZE",
    "MESA_GLSL_CACHE_DIR",
    "MESA_GLSL_CACHE_MAX_SIZE",
    "MESA_VK_WSI_PRESENT_MODE",
    "ZINK_DESCRIPTORS",
    "ZINK_DEBUG",
    "LIBGL_NOERROR",
    "mesa_glthread",
    "allow_higher_compat_version",
    "allow_glsl_extension_directive_midshader",
    "glsl_zero_init",
];

const BASE_EXTENSIONS: &str = "+GL_EXT_texture_filter_anisotropic +GL_ARB_buffer_storage +GL_ARB_clip_control +GL_ARB_shader_draw_parameters +GL_ARB_direct_state_access +GL_ARB_vertex_attrib_binding +GL_ARB_multi_bind +GL_ARB_gpu_shader5 +GL_EXT_clip_cull_distance +GL_ARB_shader_storage_buffer_object +GL_ARB_compute_shader +GL_ARB_explicit_uniform_location ";
const TAIL_EXTENSIONS: &str = " +GL_ARB_texture_query_levels +GL_ARB_conservative_depth +GL_ARB_shader_image_load_store +GL_ARB_shading_language_include +GL_ARB_polygon_offset_clamp +GL_ARB_texture_storage +GL_ARB_arrays_of_arrays +GL_ARB_clear_texture";

pub fn is_preferred_vulkan_backend(game_dir: &str) -> bool {
    if game_dir.is_empty() {
        return false;
    }
    let options_path = Path::new(game_dir).join("options.txt");
    let file = match File::open(options_path) {
        Ok(f) => f,
        Err(_) => return false,
    };
    let reader = BufReader::new(file);
    for line in reader.lines() {
        let Ok(line) = line else {
            return false;
        };
        if let Some(rest) = line.strip_prefix("preferredGraphicsBackend:") {
            let mut val = rest.trim();
            if val.len() >= 2 && val.starts_with('"') && val.ends_with('"') {
                val = val[1..val.len() - 1].trim();
            }
            return val.eq_ignore_ascii_case("vulkan");
        }
    }
    false
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RenderEnvRequest {
    pub is_adreno: bool,
    pub is_mali: bool,
    pub is_xclipse: bool,
    pub force_vsync: bool,
    pub glsl_precision: bool,
    pub single_file_cache: bool,
    pub disable_multidraw: bool,
    pub gl_version_override: String,
    pub scale_percent: i32,
    pub fsr1_enabled: bool,
    pub fsr1_sharpness_pct: i32,
    pub capability_mask: i64,
    pub mask_auto_glsl_precision: i64,
    pub mask_fbo_blit_fallback: i64,
    pub native_vulkan_mode: bool,
    pub has_vulkan_mod: bool,
    pub freedreno_sysmem: bool,
    pub tu_debug_nobin: bool,
    #[serde(default)]
    pub backend: String,
    #[serde(default)]
    pub force_backend: bool,
    #[serde(default)]
    pub mg_dir_path: Option<String>,
    #[serde(default)]
    pub shader_cache_dir: Option<String>,
    #[serde(default)]
    pub compat_env: BTreeMap<String, String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RenderEnvPlan {
    pub set: BTreeMap<String, String>,
    pub remove: Vec<String>,
    pub effective_cap_mask: i64,
    pub direct_vulkan: bool,
}

fn glsl_version_for_override(gl_version: &str) -> Option<&'static str> {
    match gl_version {
        "4.6" => Some("460"),
        "4.5" => Some("450"),
        "4.3" => Some("430"),
        "4.1" => Some("410"),
        "3.3" => Some("330"),
        "3.2" => Some("320"),
        _ => None,
    }
}

fn put_env(set: &mut BTreeMap<String, String>, remove: &mut BTreeSet<String>, key: &str, val: String) {
    remove.remove(key);
    set.insert(key.to_string(), val);
}

fn del_env(set: &mut BTreeMap<String, String>, remove: &mut BTreeSet<String>, key: &str) {
    set.remove(key);
    remove.insert(key.to_string());
}

fn strip_mesa_and_zink_env(set: &mut BTreeMap<String, String>, remove: &mut BTreeSet<String>) {
    for &key in MESA_ZINK_KEYS {
        del_env(set, remove, key);
    }
}

fn apply_cache_env(set: &mut BTreeMap<String, String>, remove: &mut BTreeSet<String>, enabled: bool) {
    if enabled {
        put_env(set, remove, "MESA_DISK_CACHE_SINGLE_FILE", "1".to_string());
        put_env(set, remove, "MESA_SHADER_CACHE_DISABLE", "false".to_string());
        del_env(set, remove, "MESA_DISK_CACHE_DISABLE");
    } else {
        put_env(set, remove, "MESA_DISK_CACHE_SINGLE_FILE", "0".to_string());
        put_env(set, remove, "MESA_DISK_CACHE_DISABLE", "1".to_string());
        put_env(set, remove, "MESA_SHADER_CACHE_DISABLE", "true".to_string());
    }
}

pub fn plan_libre_mobile_env(req: &RenderEnvRequest) -> RenderEnvPlan {
    let mut set = BTreeMap::new();
    let mut remove = BTreeSet::new();

    let backend = req.backend.trim().to_ascii_lowercase();
    let explicit_backend = matches!(backend.as_str(), "zink" | "mobileglues" | "libregl");
    let force_active = req.force_backend && explicit_backend;

    let detected_direct_vulkan = req.has_vulkan_mod
        || req.native_vulkan_mode
        || req
            .compat_env
            .get("LIBRE_GRAPHICS_API")
            .map(|v| v.eq_ignore_ascii_case("vulkan"))
            .unwrap_or(false)
        || req
            .compat_env
            .get("LIBRE_VULKANMOD_ACTIVE")
            .map(|v| v == "1")
            .unwrap_or(false);
    let direct_vulkan = !force_active && detected_direct_vulkan;

    let trimmed_ver = req.gl_version_override.trim();
    let gl_version_override = if trimmed_ver.is_empty() {
        "auto"
    } else {
        trimmed_ver
    };

    let fsr1_sharpness = (req.fsr1_sharpness_pct as f32 / 100.0).clamp(0.0, 1.0);
    let fsr1_active = req.fsr1_enabled && req.scale_percent < 95 && !direct_vulkan;

    let effective_cap_mask = if req.glsl_precision {
        req.capability_mask | req.mask_auto_glsl_precision
    } else {
        req.capability_mask & !req.mask_auto_glsl_precision
    };
    let cap_mask_hex = format!("0x{:x}", effective_cap_mask as u64);

    put_env(&mut set, &mut remove, "LIBRE_MOBILE_ACTIVE", "1".to_string());
    put_env(&mut set, &mut remove, "LIBREMOBILE_CAP_MASK", cap_mask_hex.clone());
    put_env(
        &mut set,
        &mut remove,
        "LIBREMOBILE_GLSL_PRECISION",
        if req.glsl_precision { "1" } else { "0" }.to_string(),
    );
    put_env(
        &mut set,
        &mut remove,
        "LIBREMOBILE_DISABLE_MULTIDRAW",
        if req.disable_multidraw { "1" } else { "0" }.to_string(),
    );
    put_env(
        &mut set,
        &mut remove,
        "LIBREMOBILE_SCALE_PERCENT",
        req.scale_percent.to_string(),
    );
    put_env(
        &mut set,
        &mut remove,
        "LIBREMOBILE_FSR1",
        if fsr1_active { "1" } else { "0" }.to_string(),
    );
    put_env(
        &mut set,
        &mut remove,
        "LIBREMOBILE_FSR1_SHARPNESS",
        format!("{:.2}", fsr1_sharpness),
    );
    put_env(
        &mut set,
        &mut remove,
        "LIBREMOBILE_GL_VERSION_OVERRIDE",
        if direct_vulkan { "auto" } else { gl_version_override }.to_string(),
    );

    if !direct_vulkan {
        apply_cache_env(&mut set, &mut remove, req.single_file_cache);
    }
    put_env(
        &mut set,
        &mut remove,
        "vblank_mode",
        if req.force_vsync { "1" } else { "0" }.to_string(),
    );
    put_env(
        &mut set,
        &mut remove,
        "LIBRE_UNCAPPED_FPS",
        if req.force_vsync { "0" } else { "1" }.to_string(),
    );
    put_env(
        &mut set,
        &mut remove,
        "FORCE_VSYNC",
        if req.force_vsync { "1" } else { "0" }.to_string(),
    );

    let use_libregl = !direct_vulkan && backend == "libregl";
    let use_mobileglues = !direct_vulkan && backend == "mobileglues";
    // LibreGL executes on Mesa/Zink EGL (libEGL_mesa.so), so keep Mesa GPU-offload,
    // shader disk cache, WSI present mode, and extension overrides active.
    let skip_mesa_zink = direct_vulkan || use_mobileglues;
    if force_active {
        put_env(&mut set, &mut remove, "LIBREMOBILE_FORCE_BACKEND", "1".to_string());
    } else {
        del_env(&mut set, &mut remove, "LIBREMOBILE_FORCE_BACKEND");
    }
    let gpu_family = if req.is_adreno {
        "adreno"
    } else if req.is_mali {
        "mali"
    } else if req.is_xclipse {
        "xclipse"
    } else {
        "generic"
    };

    if direct_vulkan {
        put_env(&mut set, &mut remove, "LIBRE_GRAPHICS_API", "vulkan".to_string());
        put_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ICD_BYPASS", "1".to_string());
        if req.has_vulkan_mod {
            put_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ACTIVE", "1".to_string());
        }
        del_env(&mut set, &mut remove, "LIBREGL_ACTIVE");
        strip_mesa_and_zink_env(&mut set, &mut remove);
    } else if use_mobileglues {
        del_env(&mut set, &mut remove, "LIBRE_GRAPHICS_API");
        del_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ACTIVE");
        del_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ICD_BYPASS");
        del_env(&mut set, &mut remove, "LIBREGL_ACTIVE");
        strip_mesa_and_zink_env(&mut set, &mut remove);
        put_env(&mut set, &mut remove, "LIBREMOBILE_BACKEND", "mobileglues".to_string());
        if let Some(mg_dir) = req.mg_dir_path.as_deref() {
            if !mg_dir.is_empty() {
                put_env(&mut set, &mut remove, "MG_DIR_PATH", mg_dir.to_string());
            }
        }
        if req.is_mali || (req.capability_mask & req.mask_fbo_blit_fallback) == 0 {
            put_env(&mut set, &mut remove, "LIBGL_NOERROR", "1".to_string());
        }
    } else if use_libregl {
        del_env(&mut set, &mut remove, "LIBRE_GRAPHICS_API");
        del_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ACTIVE");
        del_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ICD_BYPASS");
        put_env(&mut set, &mut remove, "LIBREMOBILE_BACKEND", "libregl".to_string());
        put_env(&mut set, &mut remove, "LIBREGL_ACTIVE", "1".to_string());
        put_env(&mut set, &mut remove, "LIBREGL_STATE_CACHE", "1".to_string());
        put_env(&mut set, &mut remove, "LIBREGL_SHADER_OPT", "1".to_string());
        put_env(&mut set, &mut remove, "LIBREGL_GPU_OFFLOAD", "1".to_string());
        put_env(&mut set, &mut remove, "LIBREGL_CAP_MASK", cap_mask_hex.clone());
        put_env(
            &mut set,
            &mut remove,
            "LIBREGL_GLSL_PRECISION",
            if req.glsl_precision { "1" } else { "0" }.to_string(),
        );
        put_env(
            &mut set,
            &mut remove,
            "LIBREGL_DISABLE_MULTIDRAW",
            if req.disable_multidraw { "1" } else { "0" }.to_string(),
        );
        put_env(&mut set, &mut remove, "LIBREGL_SCALE_PERCENT", req.scale_percent.to_string());
        put_env(
            &mut set,
            &mut remove,
            "LIBREGL_FSR1",
            if fsr1_active { "1" } else { "0" }.to_string(),
        );
        put_env(&mut set, &mut remove, "LIBREGL_FSR1_SHARPNESS", format!("{:.2}", fsr1_sharpness));
        put_env(&mut set, &mut remove, "LIBREGL_GL_VERSION", gl_version_override.to_string());
        put_env(&mut set, &mut remove, "LIBREGL_GPU_FAMILY", gpu_family.to_string());
        if let Some(dir) = req.shader_cache_dir.as_deref() {
            if !dir.is_empty() {
                put_env(&mut set, &mut remove, "LIBREGL_SHADER_CACHE_DIR", dir.to_string());
            }
        }
        put_env(&mut set, &mut remove, "MESA_LOADER_DRIVER_OVERRIDE", "zink".to_string());
        let mesa_gl_ver = if glsl_version_for_override(gl_version_override).is_some() {
            gl_version_override
        } else {
            "4.6"
        };
        let mesa_glsl_ver = glsl_version_for_override(mesa_gl_ver).unwrap_or("460");
        put_env(&mut set, &mut remove, "MESA_GL_VERSION_OVERRIDE", mesa_gl_ver.to_string());
        put_env(&mut set, &mut remove, "MESA_GLSL_VERSION_OVERRIDE", mesa_glsl_ver.to_string());
        put_env(&mut set, &mut remove, "mesa_glthread", "false".to_string());
        if (req.capability_mask & req.mask_fbo_blit_fallback) == 0 {
            put_env(&mut set, &mut remove, "MESA_NO_ERROR", "1".to_string());
            put_env(&mut set, &mut remove, "LIBGL_NOERROR", "1".to_string());
        } else {
            del_env(&mut set, &mut remove, "MESA_NO_ERROR");
            del_env(&mut set, &mut remove, "LIBGL_NOERROR");
        }
        put_env(&mut set, &mut remove, "ZINK_DESCRIPTORS", "auto".to_string());
        put_env(&mut set, &mut remove, "allow_higher_compat_version", "true".to_string());
        put_env(
            &mut set,
            &mut remove,
            "allow_glsl_extension_directive_midshader",
            "true".to_string(),
        );
        put_env(&mut set, &mut remove, "glsl_zero_init", "false".to_string());
        let mdi_override = if req.disable_multidraw {
            "-GL_ARB_multi_draw_indirect"
        } else {
            "+GL_ARB_multi_draw_indirect"
        };
        let ext = format!("{}{}{}", BASE_EXTENSIONS, mdi_override, TAIL_EXTENSIONS);
        put_env(&mut set, &mut remove, "MESA_EXTENSION_OVERRIDE", ext);
    } else {
        del_env(&mut set, &mut remove, "LIBRE_GRAPHICS_API");
        del_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ACTIVE");
        del_env(&mut set, &mut remove, "LIBRE_VULKANMOD_ICD_BYPASS");
        del_env(&mut set, &mut remove, "LIBREGL_ACTIVE");
        put_env(&mut set, &mut remove, "LIBREMOBILE_BACKEND", "zink".to_string());
        put_env(&mut set, &mut remove, "MESA_LOADER_DRIVER_OVERRIDE", "zink".to_string());
        put_env(&mut set, &mut remove, "MESA_GLSL_VERSION_OVERRIDE", "460".to_string());
        put_env(&mut set, &mut remove, "MESA_GL_VERSION_OVERRIDE", "4.6".to_string());
        put_env(&mut set, &mut remove, "mesa_glthread", "false".to_string());
        if (req.capability_mask & req.mask_fbo_blit_fallback) == 0 {
            put_env(&mut set, &mut remove, "MESA_NO_ERROR", "1".to_string());
            put_env(&mut set, &mut remove, "LIBGL_NOERROR", "1".to_string());
        } else {
            del_env(&mut set, &mut remove, "MESA_NO_ERROR");
            del_env(&mut set, &mut remove, "LIBGL_NOERROR");
        }
        put_env(&mut set, &mut remove, "ZINK_DESCRIPTORS", "auto".to_string());
        put_env(&mut set, &mut remove, "allow_higher_compat_version", "true".to_string());
        put_env(
            &mut set,
            &mut remove,
            "allow_glsl_extension_directive_midshader",
            "true".to_string(),
        );
        put_env(&mut set, &mut remove, "glsl_zero_init", "false".to_string());
        let mdi_override = if req.disable_multidraw {
            "-GL_ARB_multi_draw_indirect"
        } else {
            "+GL_ARB_multi_draw_indirect"
        };
        let ext = format!("{}{}{}", BASE_EXTENSIONS, mdi_override, TAIL_EXTENSIONS);
        put_env(&mut set, &mut remove, "MESA_EXTENSION_OVERRIDE", ext);
    }

    let present_mode = if req.force_vsync { "fifo" } else { "mailbox" };
    if req.is_adreno {
        let mut tu = Vec::new();
        if req.freedreno_sysmem {
            tu.push("sysmem");
        }
        if req.tu_debug_nobin {
            tu.push("nobin");
        }
        if !tu.is_empty() {
            put_env(&mut set, &mut remove, "TU_DEBUG", tu.join(","));
        } else {
            del_env(&mut set, &mut remove, "TU_DEBUG");
        }
        if !skip_mesa_zink {
            put_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE", present_mode.to_string());
        } else {
            del_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE");
        }
        del_env(&mut set, &mut remove, "FD_DEV_FEATURES");
    } else if req.is_mali {
        del_env(&mut set, &mut remove, "FD_DEV_FEATURES");
        del_env(&mut set, &mut remove, "TU_DEBUG");
        if !skip_mesa_zink {
            put_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE", present_mode.to_string());
            put_env(&mut set, &mut remove, "ZINK_DEBUG", "compact".to_string());
        } else {
            del_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE");
            del_env(&mut set, &mut remove, "ZINK_DEBUG");
        }
    } else if req.is_xclipse {
        del_env(&mut set, &mut remove, "FD_DEV_FEATURES");
        del_env(&mut set, &mut remove, "TU_DEBUG");
        del_env(&mut set, &mut remove, "ZINK_DEBUG");
        del_env(&mut set, &mut remove, "RADV_DEBUG");
        if !skip_mesa_zink {
            put_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE", present_mode.to_string());
        } else {
            del_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE");
        }
    } else {
        del_env(&mut set, &mut remove, "FD_DEV_FEATURES");
        del_env(&mut set, &mut remove, "TU_DEBUG");
        if !skip_mesa_zink {
            put_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE", present_mode.to_string());
        } else {
            del_env(&mut set, &mut remove, "MESA_VK_WSI_PRESENT_MODE");
        }
    }

    if !skip_mesa_zink {
        if let Some(dir) = req.shader_cache_dir.as_deref() {
            if !dir.is_empty() {
                let cache_size = if req.is_xclipse { "1024M" } else { "512M" };
                put_env(&mut set, &mut remove, "MESA_GLSL_CACHE_DIR", dir.to_string());
                put_env(&mut set, &mut remove, "MESA_SHADER_CACHE_DIR", dir.to_string());
                put_env(&mut set, &mut remove, "MESA_SHADER_CACHE_MAX_SIZE", cache_size.to_string());
                put_env(&mut set, &mut remove, "MESA_GLSL_CACHE_MAX_SIZE", cache_size.to_string());
            }
        }
    }

    for (k, v) in &req.compat_env {
        put_env(&mut set, &mut remove, k, v.clone());
    }

    if skip_mesa_zink {
        strip_mesa_and_zink_env(&mut set, &mut remove);
        if use_mobileglues && (req.is_mali || (req.capability_mask & req.mask_fbo_blit_fallback) == 0) {
            put_env(&mut set, &mut remove, "LIBGL_NOERROR", "1".to_string());
        }
    }

    if !skip_mesa_zink {
        if let Some(glsl_ver) = glsl_version_for_override(gl_version_override) {
            put_env(&mut set, &mut remove, "MESA_GL_VERSION_OVERRIDE", gl_version_override.to_string());
            put_env(&mut set, &mut remove, "MESA_GLSL_VERSION_OVERRIDE", glsl_ver.to_string());
            put_env(
                &mut set,
                &mut remove,
                "LIBREMOBILE_GL_VERSION_OVERRIDE",
                gl_version_override.to_string(),
            );
        }
        if req.disable_multidraw {
            let next_ext = match set.get("MESA_EXTENSION_OVERRIDE") {
                None => "-GL_ARB_multi_draw_indirect".to_string(),
                Some(existing) if existing.is_empty() => "-GL_ARB_multi_draw_indirect".to_string(),
                Some(existing) if existing.contains("+GL_ARB_multi_draw_indirect") => {
                    existing.replace("+GL_ARB_multi_draw_indirect", "-GL_ARB_multi_draw_indirect")
                }
                Some(existing) if !existing.contains("-GL_ARB_multi_draw_indirect") => {
                    format!("{} -GL_ARB_multi_draw_indirect", existing)
                }
                Some(existing) => existing.clone(),
            };
            put_env(&mut set, &mut remove, "MESA_EXTENSION_OVERRIDE", next_ext);
        }
    }

    if !skip_mesa_zink && !req.single_file_cache {
        apply_cache_env(&mut set, &mut remove, false);
    }

    put_env(&mut set, &mut remove, "LIBREMOBILE_CAP_MASK", cap_mask_hex);
    put_env(
        &mut set,
        &mut remove,
        "LIBREMOBILE_GLSL_PRECISION",
        if req.glsl_precision { "1" } else { "0" }.to_string(),
    );

    RenderEnvPlan {
        set,
        remove: remove.into_iter().collect(),
        effective_cap_mask,
        direct_vulkan,
    }
}

#[derive(Deserialize)]
pub struct DriverCandidate {
    pub index: i32,
    pub name: String,
    pub desc: String,
    pub version: String,
    #[serde(rename = "minApi")]
    pub min_api: i32,
    #[serde(rename = "isBuiltin")]
    pub is_builtin: bool,
}

fn compare_driver_versions(a: &str, b: &str) -> std::cmp::Ordering {
    let segs_a: Vec<i32> = a
        .split(|c: char| !c.is_ascii_digit())
        .filter(|s| !s.is_empty())
        .map(|s| s.parse::<i32>().unwrap_or(0))
        .collect();
    let segs_b: Vec<i32> = b
        .split(|c: char| !c.is_ascii_digit())
        .filter(|s| !s.is_empty())
        .map(|s| s.parse::<i32>().unwrap_or(0))
        .collect();

    let max_len = segs_a.len().max(segs_b.len());
    for i in 0..max_len {
        let na = segs_a.get(i).copied().unwrap_or(0);
        let nb = segs_b.get(i).copied().unwrap_or(0);
        if na != nb {
            return na.cmp(&nb);
        }
    }
    a.to_ascii_lowercase().cmp(&b.to_ascii_lowercase())
}

pub fn select_best_turnip_driver(candidates: &[DriverCandidate], sdk_int: i32) -> i32 {
    let mut best_index: i32 = -1;
    let mut best_version = "";

    for c in candidates {
        if c.is_builtin {
            continue;
        }
        if c.min_api > 0 && sdk_int < c.min_api {
            continue;
        }
        let d_name = c.name.to_ascii_lowercase();
        let d_desc = c.desc.to_ascii_lowercase();
        if d_name.contains("turnip") || d_desc.contains("turnip") || d_name.contains("flagship") {
            if best_index == -1 || compare_driver_versions(&c.version, best_version).is_gt() {
                best_index = c.index;
                best_version = &c.version;
            }
        }
    }

    best_index
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    fn base_req() -> RenderEnvRequest {
        RenderEnvRequest {
            is_adreno: true,
            is_mali: false,
            is_xclipse: false,
            force_vsync: false,
            glsl_precision: true,
            single_file_cache: true,
            disable_multidraw: false,
            gl_version_override: "auto".to_string(),
            scale_percent: 80,
            fsr1_enabled: true,
            fsr1_sharpness_pct: 75,
            capability_mask: 0,
            mask_auto_glsl_precision: 0x40,
            mask_fbo_blit_fallback: 0x02,
            native_vulkan_mode: false,
            has_vulkan_mod: false,
            freedreno_sysmem: true,
            tu_debug_nobin: false,
            backend: "auto".to_string(),
            force_backend: false,
            mg_dir_path: Some("/data/MobileGlues".to_string()),
            shader_cache_dir: Some("/cache/libre_shaders".to_string()),
            compat_env: BTreeMap::new(),
        }
    }

    #[test]
    fn preferred_vulkan_reads_options_txt() {
        let dir = std::env::temp_dir().join(format!("libre_vk_opt_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("options.txt"), "fov:0.5\npreferredGraphicsBackend:\"Vulkan\"\n").unwrap();
        assert!(is_preferred_vulkan_backend(dir.to_str().unwrap()));

        fs::write(dir.join("options.txt"), "preferredGraphicsBackend:opengl\n").unwrap();
        assert!(!is_preferred_vulkan_backend(dir.to_str().unwrap()));
        assert!(!is_preferred_vulkan_backend(""));
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn plans_zink_adreno_and_respects_user_overrides() {
        let mut req = base_req();
        req.disable_multidraw = true;
        req.single_file_cache = false;
        req.gl_version_override = "4.3".to_string();
        req.compat_env.insert("MESA_GL_VERSION_OVERRIDE".to_string(), "4.6".to_string());
        req.compat_env.insert("MESA_EXTENSION_OVERRIDE".to_string(), "+GL_ARB_multi_draw_indirect".to_string());
        req.compat_env.insert("MESA_DISK_CACHE_SINGLE_FILE".to_string(), "1".to_string());

        let plan = plan_libre_mobile_env(&req);
        assert!(!plan.direct_vulkan);
        assert_eq!(plan.effective_cap_mask, 0x40);
        assert_eq!(plan.set.get("LIBREMOBILE_CAP_MASK").map(String::as_str), Some("0x40"));
        assert_eq!(plan.set.get("TU_DEBUG").map(String::as_str), Some("sysmem"));
        assert_eq!(plan.set.get("LIBREMOBILE_FSR1").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREMOBILE_FSR1_SHARPNESS").map(String::as_str), Some("0.75"));
        assert_eq!(plan.set.get("MESA_GL_VERSION_OVERRIDE").map(String::as_str), Some("4.3"));
        assert_eq!(plan.set.get("MESA_GLSL_VERSION_OVERRIDE").map(String::as_str), Some("430"));
        assert_eq!(plan.set.get("MESA_EXTENSION_OVERRIDE").map(String::as_str), Some("-GL_ARB_multi_draw_indirect"));
        assert_eq!(plan.set.get("MESA_DISK_CACHE_SINGLE_FILE").map(String::as_str), Some("0"));
        assert_eq!(plan.set.get("MESA_DISK_CACHE_DISABLE").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("MESA_SHADER_CACHE_MAX_SIZE").map(String::as_str), Some("512M"));
    }

    #[test]
    fn plans_direct_vulkan_strips_mesa_and_zink() {
        let mut req = base_req();
        req.has_vulkan_mod = true;
        req.compat_env.insert("MESA_GL_VERSION_OVERRIDE".to_string(), "4.6".to_string());
        req.compat_env.insert("ZINK_DEBUG".to_string(), "compact".to_string());

        let plan = plan_libre_mobile_env(&req);
        assert!(plan.direct_vulkan);
        assert_eq!(plan.set.get("LIBRE_GRAPHICS_API").map(String::as_str), Some("vulkan"));
        assert_eq!(plan.set.get("LIBRE_VULKANMOD_ACTIVE").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREMOBILE_FSR1").map(String::as_str), Some("0"));
        assert!(!plan.set.contains_key("MESA_GL_VERSION_OVERRIDE"));
        assert!(!plan.set.contains_key("ZINK_DEBUG"));
        assert!(plan.remove.iter().any(|k| k == "MESA_LOADER_DRIVER_OVERRIDE"));
        assert!(plan.remove.iter().any(|k| k == "MESA_VK_WSI_PRESENT_MODE"));
    }

    #[test]
    fn plans_xclipse_and_mali_variants() {
        let mut req = base_req();
        req.is_adreno = false;
        req.is_mali = true;
        let mali_plan = plan_libre_mobile_env(&req);
        assert_eq!(mali_plan.set.get("ZINK_DEBUG").map(String::as_str), Some("compact"));
        assert_eq!(mali_plan.set.get("MESA_SHADER_CACHE_MAX_SIZE").map(String::as_str), Some("512M"));

        req.is_mali = false;
        req.is_xclipse = true;
        let xclipse_plan = plan_libre_mobile_env(&req);
        assert_eq!(xclipse_plan.set.get("MESA_SHADER_CACHE_MAX_SIZE").map(String::as_str), Some("1024M"));
        assert!(xclipse_plan.remove.iter().any(|k| k == "RADV_DEBUG"));
    }

    #[test]
    fn selects_newest_compatible_turnip_driver() {
        let candidates = vec![
            DriverCandidate {
                index: 0,
                name: "Builtin".to_string(),
                desc: "turnip".to_string(),
                version: "99.0".to_string(),
                min_api: 0,
                is_builtin: true,
            },
            DriverCandidate {
                index: 1,
                name: "Turnip 24.3".to_string(),
                desc: "".to_string(),
                version: "24.3.0".to_string(),
                min_api: 28,
                is_builtin: false,
            },
            DriverCandidate {
                index: 2,
                name: "Turnip 25.0 R2".to_string(),
                desc: "".to_string(),
                version: "25.0.0-r2".to_string(),
                min_api: 35,
                is_builtin: false,
            },
            DriverCandidate {
                index: 3,
                name: "Mesa Turnip 25.0 R1".to_string(),
                desc: "".to_string(),
                version: "25.0.0-r1".to_string(),
                min_api: 28,
                is_builtin: false,
            },
        ];
        assert_eq!(select_best_turnip_driver(&candidates, 34), 3);
        assert_eq!(select_best_turnip_driver(&candidates, 35), 2);
        assert_eq!(select_best_turnip_driver(&candidates, 27), -1);
    }

    #[test]
    fn plans_libregl_backend_with_gpu_offload_and_cache() {
        let mut req = base_req();
        req.backend = "libregl".to_string();
        req.gl_version_override = "4.6".to_string();
        let plan = plan_libre_mobile_env(&req);
        assert!(!plan.direct_vulkan);
        assert_eq!(plan.set.get("LIBREMOBILE_BACKEND").map(String::as_str), Some("libregl"));
        assert_eq!(plan.set.get("LIBREGL_ACTIVE").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREGL_STATE_CACHE").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREGL_GPU_OFFLOAD").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREGL_GPU_FAMILY").map(String::as_str), Some("adreno"));
        assert_eq!(plan.set.get("LIBREGL_SHADER_CACHE_DIR").map(String::as_str), Some("/cache/libre_shaders"));
        assert_eq!(plan.set.get("MESA_LOADER_DRIVER_OVERRIDE").map(String::as_str), Some("zink"));
        assert_eq!(plan.set.get("MESA_GL_VERSION_OVERRIDE").map(String::as_str), Some("4.6"));
        assert_eq!(plan.set.get("MESA_GLSL_VERSION_OVERRIDE").map(String::as_str), Some("460"));
        assert_eq!(plan.set.get("MESA_NO_ERROR").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("MESA_VK_WSI_PRESENT_MODE").map(String::as_str), Some("mailbox"));
        assert_eq!(plan.set.get("MESA_SHADER_CACHE_DIR").map(String::as_str), Some("/cache/libre_shaders"));
        assert_eq!(plan.set.get("MESA_DISK_CACHE_SINGLE_FILE").map(String::as_str), Some("1"));
        assert!(plan
            .set
            .get("MESA_EXTENSION_OVERRIDE")
            .map(|e| e.contains("+GL_ARB_multi_draw_indirect"))
            .unwrap_or(false));
    }

    #[test]
    fn plans_libregl_disable_multidraw_and_version_override() {
        let mut req = base_req();
        req.backend = "libregl".to_string();
        req.disable_multidraw = true;
        req.gl_version_override = "4.3".to_string();
        req.is_adreno = false;
        req.is_mali = true;
        let plan = plan_libre_mobile_env(&req);
        assert_eq!(plan.set.get("LIBREGL_DISABLE_MULTIDRAW").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("MESA_GL_VERSION_OVERRIDE").map(String::as_str), Some("4.3"));
        assert_eq!(plan.set.get("MESA_GLSL_VERSION_OVERRIDE").map(String::as_str), Some("430"));
        assert_eq!(plan.set.get("ZINK_DEBUG").map(String::as_str), Some("compact"));
        assert!(plan
            .set
            .get("MESA_EXTENSION_OVERRIDE")
            .map(|e| e.contains("-GL_ARB_multi_draw_indirect") && !e.contains("+GL_ARB_multi_draw_indirect"))
            .unwrap_or(false));
    }

    #[test]
    fn libregl_bypassed_in_direct_vulkan_mode() {
        let mut req = base_req();
        req.backend = "libregl".to_string();
        req.has_vulkan_mod = true;
        let plan = plan_libre_mobile_env(&req);
        assert!(plan.direct_vulkan);
        assert!(!plan.set.contains_key("LIBREGL_ACTIVE"));
    }

    #[test]
    fn forced_mobileglues_overrides_vulkanmod_and_strips_mesa() {
        let mut req = base_req();
        req.backend = "mobileglues".to_string();
        req.force_backend = true;
        req.has_vulkan_mod = true;
        req.is_adreno = false;
        req.is_mali = true;
        let plan = plan_libre_mobile_env(&req);
        assert!(!plan.direct_vulkan);
        assert_eq!(plan.set.get("LIBREMOBILE_FORCE_BACKEND").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREMOBILE_BACKEND").map(String::as_str), Some("mobileglues"));
        assert_eq!(plan.set.get("MG_DIR_PATH").map(String::as_str), Some("/data/MobileGlues"));
        assert_eq!(plan.set.get("LIBGL_NOERROR").map(String::as_str), Some("1"));
        assert!(!plan.set.contains_key("MESA_LOADER_DRIVER_OVERRIDE"));
        assert!(!plan.set.contains_key("ZINK_DEBUG"));
        assert!(!plan.set.contains_key("LIBREGL_ACTIVE"));
    }

    #[test]
    fn forced_libregl_overrides_vulkanmod() {
        let mut req = base_req();
        req.backend = "libregl".to_string();
        req.force_backend = true;
        req.has_vulkan_mod = true;
        let plan = plan_libre_mobile_env(&req);
        assert!(!plan.direct_vulkan);
        assert_eq!(plan.set.get("LIBREMOBILE_FORCE_BACKEND").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREMOBILE_BACKEND").map(String::as_str), Some("libregl"));
        assert_eq!(plan.set.get("LIBREGL_ACTIVE").map(String::as_str), Some("1"));
    }

    #[test]
    fn forced_zink_overrides_native_vulkan_mode() {
        let mut req = base_req();
        req.backend = "zink".to_string();
        req.force_backend = true;
        req.native_vulkan_mode = true;
        let plan = plan_libre_mobile_env(&req);
        assert!(!plan.direct_vulkan);
        assert_eq!(plan.set.get("LIBREMOBILE_FORCE_BACKEND").map(String::as_str), Some("1"));
        assert_eq!(plan.set.get("LIBREMOBILE_BACKEND").map(String::as_str), Some("zink"));
        assert_eq!(plan.set.get("MESA_LOADER_DRIVER_OVERRIDE").map(String::as_str), Some("zink"));
    }
}
