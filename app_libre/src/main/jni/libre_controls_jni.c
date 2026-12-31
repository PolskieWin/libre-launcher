#include <jni.h>
#include <stdint.h>
#include <stdbool.h>
#include <dlfcn.h>
#include <pthread.h>

#define LIBRE_RT_MAX_CONTROLS 256
#define LIBRE_RT_MAX_ACTIONS 64
#define LIBRE_RT_FLOATS_PER_CTRL 10

typedef struct { float dx; float dy; int32_t status; } LibreMotionResult;
typedef struct { float dx; float dy; } LibreAimResult;

typedef void (*fn_init_t)(void);
typedef void (*fn_reset_t)(void);
typedef void (*fn_smoothing_t)(float);
typedef LibreMotionResult (*fn_touch_t)(int32_t, int32_t, float, float, float);
typedef int32_t (*fn_joy_id_t)(int32_t, int32_t, int32_t);
typedef LibreAimResult (*fn_aim_t)(float, float, float, int32_t, float);
typedef int32_t (*fn_key_t)(int32_t);
typedef char* (*fn_conv_libre_t)(const char*, float, float, float);
typedef char* (*fn_libre_pojav_t)(const char*);
typedef void (*fn_free_str_t)(char*);

typedef float (*fn_eval_expr_t)(const char*, float, float, float, float, float, float, float);
typedef void (*fn_rt_clear_t)(void);
typedef int32_t (*fn_rt_add_control_t)(
    int32_t, uint32_t, int32_t, int32_t,
    float, float, float,
    int32_t, int32_t, int32_t, int32_t,
    const char*, const char*);
typedef void (*fn_rt_layout_t)(float, float, float, float, float);
typedef int32_t (*fn_rt_set_visibility_t)(bool, bool, int32_t*, int32_t);
typedef int32_t (*fn_rt_on_touch_t)(int32_t, int32_t, float, float, float, int32_t*, int32_t);
typedef int32_t (*fn_rt_release_all_t)(int32_t*, int32_t);
typedef int32_t (*fn_rt_get_count_t)(void);
typedef int32_t (*fn_rt_copy_render_state_t)(float*, int32_t, int32_t*, int32_t);

static pthread_once_t s_once = PTHREAD_ONCE_INIT;
static void* s_lib = NULL;
static fn_init_t p_init = NULL;
static fn_reset_t p_reset = NULL;
static fn_smoothing_t p_smoothing = NULL;
static fn_touch_t p_touch = NULL;
static fn_joy_id_t p_joy_id = NULL;
static fn_aim_t p_aim = NULL;
static fn_key_t p_key = NULL;
static fn_conv_libre_t p_conv_libre = NULL;
static fn_libre_pojav_t p_libre_pojav = NULL;
static fn_free_str_t p_free_str = NULL;

static fn_eval_expr_t p_eval_expr = NULL;
static fn_rt_clear_t p_rt_clear = NULL;
static fn_rt_add_control_t p_rt_add_control = NULL;
static fn_rt_layout_t p_rt_layout = NULL;
static fn_rt_set_visibility_t p_rt_set_visibility = NULL;
static fn_rt_on_touch_t p_rt_on_touch = NULL;
static fn_rt_release_all_t p_rt_release_all = NULL;
static fn_rt_get_count_t p_rt_get_count = NULL;
static fn_rt_copy_render_state_t p_rt_copy_render_state = NULL;

static void resolve_rust_symbols(void) {
    s_lib = dlopen("liblibre_controls.so", RTLD_NOW | RTLD_LOCAL);
    if (!s_lib) return;
    p_init = (fn_init_t)dlsym(s_lib, "libre_controls_init");
    p_reset = (fn_reset_t)dlsym(s_lib, "libre_controls_reset");
    p_smoothing = (fn_smoothing_t)dlsym(s_lib, "libre_controls_set_smoothing");
    p_touch = (fn_touch_t)dlsym(s_lib, "libre_controls_process_touch");
    p_joy_id = (fn_joy_id_t)dlsym(s_lib, "libre_controls_process_joystick_id");
    p_aim = (fn_aim_t)dlsym(s_lib, "libre_controls_process_aim");
    p_key = (fn_key_t)dlsym(s_lib, "libre_controls_map_android_keycode");
    p_conv_libre = (fn_conv_libre_t)dlsym(s_lib, "libre_controls_convert_to_libre_json");
    p_libre_pojav = (fn_libre_pojav_t)dlsym(s_lib, "libre_controls_convert_libre_to_pojav_json");
    p_free_str = (fn_free_str_t)dlsym(s_lib, "libre_controls_free_string");

    p_eval_expr = (fn_eval_expr_t)dlsym(s_lib, "libre_controls_eval_expr");
    p_rt_clear = (fn_rt_clear_t)dlsym(s_lib, "libre_controls_rt_clear");
    p_rt_add_control = (fn_rt_add_control_t)dlsym(s_lib, "libre_controls_rt_add_control");
    p_rt_layout = (fn_rt_layout_t)dlsym(s_lib, "libre_controls_rt_layout");
    p_rt_set_visibility = (fn_rt_set_visibility_t)dlsym(s_lib, "libre_controls_rt_set_visibility");
    p_rt_on_touch = (fn_rt_on_touch_t)dlsym(s_lib, "libre_controls_rt_on_touch");
    p_rt_release_all = (fn_rt_release_all_t)dlsym(s_lib, "libre_controls_rt_release_all");
    p_rt_get_count = (fn_rt_get_count_t)dlsym(s_lib, "libre_controls_rt_get_count");
    p_rt_copy_render_state = (fn_rt_copy_render_state_t)dlsym(s_lib, "libre_controls_rt_copy_render_state");
    if (p_init) p_init();
}

static inline bool ensure_loaded(void) {
    pthread_once(&s_once, resolve_rust_symbols);
    return s_lib != NULL;
}

static inline int32_t max_actions_for_array(JNIEnv* env, jintArray outActions) {
    if (!outActions) return 0;
    jsize len = (*env)->GetArrayLength(env, outActions);
    int32_t cap = len / 3;
    if (cap <= 0) return 0;
    return cap > LIBRE_RT_MAX_ACTIONS ? LIBRE_RT_MAX_ACTIONS : cap;
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_input_LibreControls_nativeInit(JNIEnv* env, jclass clazz) {
    (void)env; (void)clazz;
    return ensure_loaded() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_input_LibreControls_nativeReset(JNIEnv* env, jclass clazz) {
    (void)env; (void)clazz;
    if (ensure_loaded() && p_reset) p_reset();
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_input_LibreControls_nativeSetSmoothing(JNIEnv* env, jclass clazz, jfloat factor) {
    (void)env; (void)clazz;
    if (ensure_loaded() && p_smoothing) p_smoothing(factor);
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeProcessJoystick(
        JNIEnv* env, jclass clazz, jint angle, jint strength, jint deadzone) {
    (void)env; (void)clazz;
    if (ensure_loaded() && p_joy_id) {
        return (jint)p_joy_id(angle, strength, deadzone);
    }
    if (strength <= deadzone) return -1;
    int norm = ((angle % 360) + 360) % 360;
    return ((int)((norm + 22.5f) / 45.0f)) % 8;
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_input_LibreControls_nativeProcessTouch(
        JNIEnv* env, jclass clazz, jint pointerId, jint action, jfloat x, jfloat y, jfloat sensitivity, jfloatArray outDelta) {
    (void)clazz;
    if (!outDelta || (*env)->GetArrayLength(env, outDelta) < 2) return;
    jfloat res[2] = { 0.0f, 0.0f };
    if (ensure_loaded() && p_touch) {
        LibreMotionResult r = p_touch(pointerId, action, x, y, sensitivity);
        res[0] = r.dx;
        res[1] = r.dy;
    }
    (*env)->SetFloatArrayRegion(env, outDelta, 0, 2, res);
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_input_LibreControls_nativeProcessAim(
        JNIEnv* env, jclass clazz, jfloat dx, jfloat dy, jfloat sensitivity, jint profile, jfloat accelExp, jfloatArray outDelta) {
    (void)clazz;
    if (!outDelta || (*env)->GetArrayLength(env, outDelta) < 2) return;
    jfloat res[2] = { dx * sensitivity, dy * sensitivity };
    if (ensure_loaded() && p_aim) {
        LibreAimResult r = p_aim(dx, dy, sensitivity, profile, accelExp);
        res[0] = r.dx;
        res[1] = r.dy;
    }
    (*env)->SetFloatArrayRegion(env, outDelta, 0, 2, res);
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeMapKeycode(JNIEnv* env, jclass clazz, jint androidKey) {
    (void)env; (void)clazz;
    if (ensure_loaded() && p_key) return (jint)p_key(androidKey);
    return 0;
}

JNIEXPORT jstring JNICALL
Java_org_libre_launcher_input_LibreControls_nativeConvertToLibreJson(
        JNIEnv* env, jclass clazz, jstring jsonStr, jfloat screenW, jfloat screenH, jfloat density) {
    (void)clazz;
    if (!jsonStr || !ensure_loaded() || !p_conv_libre || !p_free_str) return NULL;
    const char* raw = (*env)->GetStringUTFChars(env, jsonStr, NULL);
    if (!raw) return NULL;
    char* converted = p_conv_libre(raw, screenW, screenH, density);
    (*env)->ReleaseStringUTFChars(env, jsonStr, raw);
    if (!converted) return NULL;
    jstring out = (*env)->NewStringUTF(env, converted);
    p_free_str(converted);
    return out;
}

JNIEXPORT jstring JNICALL
Java_org_libre_launcher_input_LibreControls_nativeLibreToPojavJson(
        JNIEnv* env, jclass clazz, jstring libreJsonStr) {
    (void)clazz;
    if (!libreJsonStr || !ensure_loaded() || !p_libre_pojav || !p_free_str) return NULL;
    const char* raw = (*env)->GetStringUTFChars(env, libreJsonStr, NULL);
    if (!raw) return NULL;
    char* converted = p_libre_pojav(raw);
    (*env)->ReleaseStringUTFChars(env, libreJsonStr, raw);
    if (!converted) return NULL;
    jstring out = (*env)->NewStringUTF(env, converted);
    p_free_str(converted);
    return out;
}

JNIEXPORT jfloat JNICALL
Java_org_libre_launcher_input_LibreControls_nativeEvalExpr(
        JNIEnv* env, jclass clazz, jstring exprStr,
        jfloat screenW, jfloat screenH, jfloat width, jfloat height,
        jfloat margin, jfloat prefScale, jfloat density) {
    (void)clazz;
    if (!exprStr || !ensure_loaded() || !p_eval_expr) return 0.0f;
    const char* raw = (*env)->GetStringUTFChars(env, exprStr, NULL);
    if (!raw) return 0.0f;
    float result = p_eval_expr(raw, screenW, screenH, width, height, margin, prefScale, density);
    (*env)->ReleaseStringUTFChars(env, exprStr, raw);
    return result;
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtClear(JNIEnv* env, jclass clazz) {
    (void)env; (void)clazz;
    if (ensure_loaded() && p_rt_clear) p_rt_clear();
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtAddControl(
        JNIEnv* env, jclass clazz,
        jint kind, jint flags, jint parentDrawer, jint drawerOrient,
        jfloat widthPx, jfloat heightPx, jfloat cornerRadiusPct,
        jint k0, jint k1, jint k2, jint k3,
        jstring dynXStr, jstring dynYStr) {
    (void)clazz;
    if (!ensure_loaded() || !p_rt_add_control) return -1;
    const char* dx = dynXStr ? (*env)->GetStringUTFChars(env, dynXStr, NULL) : NULL;
    const char* dy = dynYStr ? (*env)->GetStringUTFChars(env, dynYStr, NULL) : NULL;
    int32_t idx = p_rt_add_control(
        kind, (uint32_t)flags, parentDrawer, drawerOrient,
        widthPx, heightPx, cornerRadiusPct,
        k0, k1, k2, k3,
        dx ? dx : "", dy ? dy : "");
    if (dx) (*env)->ReleaseStringUTFChars(env, dynXStr, dx);
    if (dy) (*env)->ReleaseStringUTFChars(env, dynYStr, dy);
    return (jint)idx;
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtLayout(
        JNIEnv* env, jclass clazz,
        jfloat screenW, jfloat screenH, jfloat density, jfloat marginPx, jfloat prefButtonSize) {
    (void)env; (void)clazz;
    if (ensure_loaded() && p_rt_layout) {
        p_rt_layout(screenW, screenH, density, marginPx, prefButtonSize);
    }
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtSetVisibility(
        JNIEnv* env, jclass clazz, jboolean controlsVisible, jboolean isGrabbing, jintArray outActions) {
    (void)clazz;
    if (!ensure_loaded() || !p_rt_set_visibility) return 0;
    int32_t cap = max_actions_for_array(env, outActions);
    int32_t actions[LIBRE_RT_MAX_ACTIONS * 3];
    int32_t count = p_rt_set_visibility(controlsVisible == JNI_TRUE, isGrabbing == JNI_TRUE, actions, cap);
    if (count > 0 && outActions && cap > 0) {
        int32_t copyCount = count > cap ? cap : count;
        (*env)->SetIntArrayRegion(env, outActions, 0, copyCount * 3, (const jint*)actions);
    }
    return (jint)count;
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtOnTouch(
        JNIEnv* env, jclass clazz,
        jint pointerId, jint action, jfloat x, jfloat y, jfloat density, jintArray outActions) {
    (void)clazz;
    if (!ensure_loaded() || !p_rt_on_touch) return 0;
    int32_t cap = max_actions_for_array(env, outActions);
    int32_t actions[LIBRE_RT_MAX_ACTIONS * 3];
    int32_t result = p_rt_on_touch(pointerId, action, x, y, density, actions, cap);
    int32_t count = result & 0xff;
    if (count > 0 && outActions && cap > 0) {
        int32_t copyCount = count > cap ? cap : count;
        (*env)->SetIntArrayRegion(env, outActions, 0, copyCount * 3, (const jint*)actions);
    }
    return (jint)result;
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtReleaseAll(
        JNIEnv* env, jclass clazz, jintArray outActions) {
    (void)clazz;
    if (!ensure_loaded() || !p_rt_release_all) return 0;
    int32_t cap = max_actions_for_array(env, outActions);
    int32_t actions[LIBRE_RT_MAX_ACTIONS * 3];
    int32_t count = p_rt_release_all(actions, cap);
    if (count > 0 && outActions && cap > 0) {
        int32_t copyCount = count > cap ? cap : count;
        (*env)->SetIntArrayRegion(env, outActions, 0, copyCount * 3, (const jint*)actions);
    }
    return (jint)count;
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtGetCount(JNIEnv* env, jclass clazz) {
    (void)env; (void)clazz;
    if (ensure_loaded() && p_rt_get_count) return (jint)p_rt_get_count();
    return 0;
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_input_LibreControls_nativeRtCopyRenderState(
        JNIEnv* env, jclass clazz, jfloatArray outFloats, jintArray outInts) {
    (void)clazz;
    if (!outFloats || !outInts || !ensure_loaded() || !p_rt_copy_render_state) return 0;
    jsize flen = (*env)->GetArrayLength(env, outFloats);
    jsize ilen = (*env)->GetArrayLength(env, outInts);
    int32_t maxByF = flen / LIBRE_RT_FLOATS_PER_CTRL;
    int32_t cap = ilen < maxByF ? ilen : maxByF;
    if (cap <= 0) return 0;
    if (cap > LIBRE_RT_MAX_CONTROLS) cap = LIBRE_RT_MAX_CONTROLS;

    float floats[LIBRE_RT_MAX_CONTROLS * LIBRE_RT_FLOATS_PER_CTRL];
    int32_t rflags[LIBRE_RT_MAX_CONTROLS];
    int32_t count = p_rt_copy_render_state(
        floats, cap * LIBRE_RT_FLOATS_PER_CTRL, rflags, cap);
    if (count > 0) {
        (*env)->SetFloatArrayRegion(env, outFloats, 0, count * LIBRE_RT_FLOATS_PER_CTRL, (const jfloat*)floats);
        (*env)->SetIntArrayRegion(env, outInts, 0, count, (const jint*)rflags);
    }
    return (jint)count;
}
