//
// Created by whbex on 20.08.2026.
//

#include <assert.h>
#include <inttypes.h>
#include <stdint.h>
#include <string.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/window.h>
#include <android/log.h>
#include <sys/time.h>
#include <stdio.h>
#include <pthread.h>
#include "awt.h"
#include "../anw.h"

static jclass class_Frame;
static jclass class_Rectangle;
static jmethodID constructor_Rectangle;
static jmethodID method_GetFrames;
static jmethodID method_GetBounds;
static jmethodID method_SetBounds;

static jclass class_CTCScreen = NULL;
static jmethodID method_GetRGB = NULL;

jfieldID field_x;
jfieldID field_y;

static _Atomic bool is_rendering = false;
static pthread_t render_thread = 0;

void setup_jni(JNIEnv *env) {
    if(method_GetRGB != NULL) return;
    jclass localCls = (*env)->FindClass(env, "net/java/openjdk/cacio/ctc/CTCScreen");
    if ((*env)->ExceptionCheck(env) == JNI_TRUE) {
        (*env)->ExceptionClear(env);
        localCls = (*env)->FindClass(env, "com/github/caciocavallosilano/cacio/ctc/CTCScreen");
        if ((*env)->ExceptionCheck(env) == JNI_TRUE) {
            (*env)->ExceptionClear(env);
        }
    }
    if (localCls == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "AWTRender", "CTCScreen class not found; disabling AWT render loop");
        return;
    }
    jmethodID getRgb = (*env)->GetStaticMethodID(env, localCls, "getCurrentScreenRGB", "()[I");
    if ((*env)->ExceptionCheck(env) == JNI_TRUE) {
        (*env)->ExceptionClear(env);
    }
    if (getRgb == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "AWTRender", "CTCScreen.getCurrentScreenRGB not found; disabling AWT render loop");
        (*env)->DeleteLocalRef(env, localCls);
        return;
    }
    jclass globalCls = (jclass)(*env)->NewGlobalRef(env, localCls);
    (*env)->DeleteLocalRef(env, localCls);
    if (globalCls == NULL) {
        return;
    }
    class_CTCScreen = globalCls;
    method_GetRGB = getRgb;
}

static inline void add_nsec(long nsec, struct timespec *spec) {
    spec->tv_nsec += nsec;
    if(spec->tv_nsec >= 1000000000) {
        spec->tv_nsec -= 1000000000;
        spec->tv_sec += 1;
    }
}

static void* render_loop_thread(void* param) {
    ANativeWindow *window = (ANativeWindow*) param;
    JNIEnv *env = NULL;

    pthread_mutex_lock(&vm_wait_mutex);
    while (!isVmConnected && is_rendering) {
        pthread_cond_wait(&vm_wait_cond, &vm_wait_mutex);
    }
    pthread_mutex_unlock(&vm_wait_mutex);
    // If the VM was not connected but thread shutdown is wanted, then do not proceed,
    // just release and exit.
    if (!is_rendering || runtimeVM == NULL) goto exit;

    if ((*runtimeVM)->AttachCurrentThreadAsDaemon(runtimeVM, &env, NULL) != JNI_OK || env == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "AWTRender", "Failed to attach render thread to runtime VM");
        native_window_api_disconnect(window, NATIVE_WINDOW_API_CPU);
        ANativeWindow_release(window);
        return NULL;
    }

    setup_jni(env);
    if (class_CTCScreen == NULL || method_GetRGB == NULL) {
        (*runtimeVM)->DetachCurrentThread(runtimeVM);
        native_window_api_disconnect(window, NATIVE_WINDOW_API_CPU);
        ANativeWindow_release(window);
        return NULL;
    }

    ANativeWindow_Buffer buffer;
    struct timespec frame_now;

    while(is_rendering) {
        clock_gettime(CLOCK_MONOTONIC, &frame_now);
        add_nsec(4000000, &frame_now);

        jintArray array = (jintArray)(*env)->CallStaticObjectMethod(env, class_CTCScreen, method_GetRGB);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &frame_now, NULL);
            continue;
        }
        if (array == NULL) {
            clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &frame_now, NULL);
            continue;
        }

        int32_t res = ANativeWindow_lock(window, &buffer, NULL);
        if (res != 0) {
            __android_log_print(ANDROID_LOG_ERROR, "AWTRender", "Failed to lock buffer: %" PRIi32, res);
            (*env)->DeleteLocalRef(env, array);
            clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &frame_now, NULL);
            continue;
        }

        jsize arrayLen = (*env)->GetArrayLength(env, array);
        if (buffer.bits != NULL && buffer.width > 0 && buffer.height > 0 &&
            buffer.stride >= buffer.width &&
            (int64_t)arrayLen >= (int64_t)buffer.width * (int64_t)buffer.height) {
            jint *src = (jint*)(*env)->GetPrimitiveArrayCritical(env, array, NULL);
            if (src != NULL) {
                jint *dst = (jint*)buffer.bits;
                size_t row_bytes = (size_t)buffer.width * sizeof(jint);
                for (int y = 0; y < buffer.height; y++) {
                    memcpy(&dst[(size_t)y * (size_t)buffer.stride], &src[(size_t)y * (size_t)buffer.width], row_bytes);
                }
                (*env)->ReleasePrimitiveArrayCritical(env, array, src, JNI_ABORT);
            }
        }

        ANativeWindow_unlockAndPost(window);
        (*env)->DeleteLocalRef(env, array);
        clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &frame_now, NULL);
    }

    (*runtimeVM)->DetachCurrentThread(runtimeVM);
    native_window_api_disconnect(window, NATIVE_WINDOW_API_CPU);
    exit:
    ANativeWindow_release(window);

    return NULL;
}

static void render_loop_shutdown() {
    if (!render_thread) return;
    pthread_mutex_lock(&vm_wait_mutex);
    is_rendering = false;
    pthread_cond_broadcast(&vm_wait_cond);
    pthread_mutex_unlock(&vm_wait_mutex);
    pthread_join(render_thread, NULL);
    render_thread = 0;
}

static void update_dims(jint width, jint height) {
    if (width <= 0 || height <= 0) return;
    inputXRatio = CANVAS_WIDTH / (float)width;
    inputYRatio = CANVAS_HEIGHT / (float)height;
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_awt_AWTBridge_nativeBeginRendering(JNIEnv *env,
                                                                               jclass clazz,
                                                                               jobject surface,
                                                                               jint bridge_width,
                                                                               jint bridge_height) {
    if (!surface) return;
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (!window) return;
    ANativeWindow_setBuffersGeometry(window, CANVAS_WIDTH, CANVAS_HEIGHT, AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM);
    if(render_thread) {
        render_loop_shutdown();
    }
    update_dims(bridge_width, bridge_height);
    is_rendering = true;
    if (pthread_create(&render_thread, NULL, render_loop_thread, window) != 0) {
        render_thread = 0;
        is_rendering = false;
        ANativeWindow_release(window);
    }
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_awt_AWTBridge_nativeMoveWindow(JNIEnv *env,
                                                                           jclass clazz, jint xoff,
                                                                           jint yoff) {
    if (JNIEnv_InputRuntime == NULL) {
        if (runtimeVM == NULL) {
            return;
        } else {
            if ((*runtimeVM)->AttachCurrentThreadAsDaemon(runtimeVM, &JNIEnv_InputRuntime, NULL) != JNI_OK || JNIEnv_InputRuntime == NULL) {
                return;
            }
        }
    }
    if(field_y == NULL) {
        jclass localFrame = (*JNIEnv_InputRuntime)->FindClass(JNIEnv_InputRuntime, "java/awt/Frame");
        if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
            (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
        }
        if (localFrame == NULL) return;

        jmethodID mGetFrames = (*JNIEnv_InputRuntime)->GetStaticMethodID(JNIEnv_InputRuntime, localFrame, "getFrames", "()[Ljava/awt/Frame;");
        jmethodID mGetBounds = (*JNIEnv_InputRuntime)->GetMethodID(JNIEnv_InputRuntime, localFrame, "getBounds", "(Ljava/awt/Rectangle;)Ljava/awt/Rectangle;");
        jmethodID mSetBounds = (*JNIEnv_InputRuntime)->GetMethodID(JNIEnv_InputRuntime, localFrame, "setBounds", "(Ljava/awt/Rectangle;)V");
        if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
            (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
        }
        if (mGetFrames == NULL || mGetBounds == NULL || mSetBounds == NULL) {
            (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, localFrame);
            return;
        }

        jclass localRect = (*JNIEnv_InputRuntime)->FindClass(JNIEnv_InputRuntime, "java/awt/Rectangle");
        if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
            (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
        }
        if (localRect == NULL) {
            (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, localFrame);
            return;
        }

        jmethodID mCtorRect = (*JNIEnv_InputRuntime)->GetMethodID(JNIEnv_InputRuntime, localRect, "<init>", "()V");
        jfieldID fX = (*JNIEnv_InputRuntime)->GetFieldID(JNIEnv_InputRuntime, localRect, "x", "I");
        jfieldID fY = (*JNIEnv_InputRuntime)->GetFieldID(JNIEnv_InputRuntime, localRect, "y", "I");
        if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
            (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
        }
        if (mCtorRect == NULL || fX == NULL || fY == NULL) {
            (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, localRect);
            (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, localFrame);
            return;
        }

        jclass globalFrame = (jclass)(*JNIEnv_InputRuntime)->NewGlobalRef(JNIEnv_InputRuntime, localFrame);
        jclass globalRect = (jclass)(*JNIEnv_InputRuntime)->NewGlobalRef(JNIEnv_InputRuntime, localRect);
        (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, localFrame);
        (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, localRect);
        if (globalFrame == NULL || globalRect == NULL) {
            if (globalFrame != NULL) (*JNIEnv_InputRuntime)->DeleteGlobalRef(JNIEnv_InputRuntime, globalFrame);
            if (globalRect != NULL) (*JNIEnv_InputRuntime)->DeleteGlobalRef(JNIEnv_InputRuntime, globalRect);
            return;
        }

        class_Frame = globalFrame;
        class_Rectangle = globalRect;
        method_GetFrames = mGetFrames;
        method_GetBounds = mGetBounds;
        method_SetBounds = mSetBounds;
        constructor_Rectangle = mCtorRect;
        field_x = fX;
        field_y = fY;
    }

    jobject rectangle = (*JNIEnv_InputRuntime)->NewObject(JNIEnv_InputRuntime, class_Rectangle, constructor_Rectangle);
    if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
        (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
    }
    if (rectangle == NULL) return;

    jobjectArray frames = (*JNIEnv_InputRuntime)->CallStaticObjectMethod(JNIEnv_InputRuntime, class_Frame, method_GetFrames);
    if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
        (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
    }
    if (frames == NULL) {
        (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, rectangle);
        return;
    }

    jsize len = (*JNIEnv_InputRuntime)->GetArrayLength(JNIEnv_InputRuntime, frames);
    for(jsize i = 0; i < len; i++) {
        jobject frame = (*JNIEnv_InputRuntime)->GetObjectArrayElement(JNIEnv_InputRuntime, frames, i);
        if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
            (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
            continue;
        }
        if (frame == NULL) continue;
        jobject bounds = (*JNIEnv_InputRuntime)->CallObjectMethod(JNIEnv_InputRuntime, frame, method_GetBounds, rectangle);
        if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
            (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
            if (bounds != NULL) (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, bounds);
            (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, frame);
            continue;
        }
        if (bounds != NULL) (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, bounds);
        (*JNIEnv_InputRuntime)->SetIntField(JNIEnv_InputRuntime, rectangle, field_x, (*JNIEnv_InputRuntime)->GetIntField(JNIEnv_InputRuntime, rectangle, field_x) + xoff);
        (*JNIEnv_InputRuntime)->SetIntField(JNIEnv_InputRuntime, rectangle, field_y, (*JNIEnv_InputRuntime)->GetIntField(JNIEnv_InputRuntime, rectangle, field_y) + yoff);
        (*JNIEnv_InputRuntime)->CallVoidMethod(JNIEnv_InputRuntime, frame, method_SetBounds, rectangle);
        if ((*JNIEnv_InputRuntime)->ExceptionCheck(JNIEnv_InputRuntime)) {
            (*JNIEnv_InputRuntime)->ExceptionClear(JNIEnv_InputRuntime);
        }
        (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, frame);
    }
    (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, rectangle);
    (*JNIEnv_InputRuntime)->DeleteLocalRef(JNIEnv_InputRuntime, frames);
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_awt_AWTBridge_nativeEndRendering(JNIEnv *env,
                                                                             jclass clazz) {
    render_loop_shutdown();
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_awt_AWTBridge_nativeResize(JNIEnv *env, jclass clazz,
                                                                       jint bridge_width,
                                                                       jint bridge_height) {
    update_dims(bridge_width, bridge_height);
}