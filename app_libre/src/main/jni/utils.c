#include <jni.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <string.h>
#include <android/native_window_jni.h>

#include "log.h"
#include "utils.h"
#include <mojoexec.h>

typedef void (*android_update_LD_LIBRARY_PATH_t)(const char*);

static inline void hstr_free_part(heap_str_array* arr, jint start, jint end) {
    for(jint f = start; f < end; f++) {
        if(arr->strings[f]) free((void*) arr->strings[f]);
    }
    free(arr);
}

heap_str_array* hstr_from_jni(JNIEnv *env, jobjectArray jstringArray) {
    if(!jstringArray) return NULL;
    jint num_entries = (*env)->GetArrayLength(env, jstringArray), i = 0;
    if(num_entries < 0) return NULL;
    heap_str_array* ret_array = (heap_str_array*) malloc(sizeof(heap_str_array*) + num_entries * sizeof(const char*));
    if(!ret_array) return NULL;

    if((*env)->PushLocalFrame(env, num_entries) < 0) {
        free(ret_array);
        return NULL;
    }
    for(i = 0; i < num_entries; i++) {
        jstring entry = (*env)->GetObjectArrayElement(env, jstringArray, i);
        if(entry == NULL) {
            ret_array->strings[i] = NULL;
            continue;
        }
        const char* str_content = (*env)->GetStringUTFChars(env, entry, NULL);
        if(str_content == NULL) goto fail;
        const char* str_copy = strdup(str_content);
        (*env)->ReleaseStringUTFChars(env, entry, str_content);
        if(str_copy == NULL) goto fail;
        ret_array->strings[i] = str_copy;
    }
    (*env)->PopLocalFrame(env, NULL);

    ret_array->length = num_entries;

    printf("allocated array %p length %i\n", ret_array, ret_array->length);

    return ret_array;

    fail:
    (*env)->PopLocalFrame(env, NULL);
    hstr_free_part(ret_array, 0, i);
    return NULL;
}

jobjectArray hstr_to_jni(JNIEnv *env, heap_str_array* array, bool autofree) {
    jclass class_String = (*env)->FindClass(env, "java/lang/String");
    jobjectArray dstArray = (*env)->NewObjectArray(env, array->length, class_String, NULL);
    (*env)->DeleteLocalRef(env, class_String);
    (*env)->PushLocalFrame(env, array->length);
    jint i;

    for(i = 0; i < array->length; i++) {
        const char* str = array->strings[i];
        if(str == NULL) continue;
        jstring new_str = (*env)->NewStringUTF(env, str);
        if(new_str == NULL) goto fail;
        (*env)->SetObjectArrayElement(env, dstArray, i, new_str);
        if(autofree) {
            free((void*) str);
            array->strings[i] = NULL;
        }
    }
    if(autofree) free(array);
    (*env)->PopLocalFrame(env, NULL);
    return dstArray;

    fail:
    hstr_free_part(array, i, array->length);
    (*env)->PopLocalFrame(env, NULL);
    return NULL;
}

void hstr_free(heap_str_array* arr) {
    hstr_free_part(arr, 0, arr->length);
}

JNIEXPORT void JNICALL Java_org_libre_launcher_utils_JREUtils_setLdLibraryPath(JNIEnv *env, jclass clazz, jstring ldLibraryPath) {
	// jclass exception_cls = (*env)->FindClass(env, "java/lang/UnsatisfiedLinkError");
	
	android_update_LD_LIBRARY_PATH_t android_update_LD_LIBRARY_PATH;
	
	void *libdl_handle = dlopen("libdl.so", RTLD_LAZY);
	void *updateLdLibPath = dlsym(libdl_handle, "android_update_LD_LIBRARY_PATH");
	if (updateLdLibPath == NULL) {
		updateLdLibPath = dlsym(libdl_handle, "__loader_android_update_LD_LIBRARY_PATH");
		if (updateLdLibPath == NULL) {
			char *dl_error_c = dlerror();
			LOGE("Error getting symbol android_update_LD_LIBRARY_PATH: %s", dl_error_c);
			return;
		}
	}

    LOGI("updateLdLibPath: %p", updateLdLibPath);
	
	android_update_LD_LIBRARY_PATH = (android_update_LD_LIBRARY_PATH_t) updateLdLibPath;
	const char* ldLibPathUtf = (*env)->GetStringUTFChars(env, ldLibraryPath, 0);
	android_update_LD_LIBRARY_PATH(ldLibPathUtf);
	(*env)->ReleaseStringUTFChars(env, ldLibraryPath, ldLibPathUtf);
}

/**
 * Guard against SIGSEGV pc=0x0 in renderer/plugin initialization by verifying
 * required EGL entrypoints via dlsym before handing control to GLFW/SDL.
 * Returns NULL when all required symbols are present, or the missing symbol name.
 */
JNIEXPORT jstring JNICALL Java_org_libre_launcher_game_renderer_GameRenderer_nativeFindMissingEglSymbol(
        JNIEnv *env, jclass clazz, jstring libPathStr) {
    (void)clazz;
    if (libPathStr == NULL) return (*env)->NewStringUTF(env, "null_path");
    const char *libPath = (*env)->GetStringUTFChars(env, libPathStr, NULL);
    if (libPath == NULL) return (*env)->NewStringUTF(env, "invalid_path");

    void *handle = mojoexec_dlopen(libPath, RTLD_LAZY | RTLD_LOCAL);
    if (handle == NULL) {
        handle = dlopen(libPath, RTLD_LAZY | RTLD_LOCAL);
    }
    if (handle == NULL) {
        const char *err = dlerror();
        LOGE("EGL loader guard: dlopen failed for '%s': %s", libPath, err ? err : "unknown");
        (*env)->ReleaseStringUTFChars(env, libPathStr, libPath);
        return (*env)->NewStringUTF(env, "dlopen_failed");
    }

    static const char *const kRequiredEglSymbols[] = {
        "eglGetDisplay",
        "eglInitialize",
        "eglChooseConfig",
        "eglCreateWindowSurface",
        "eglCreateContext",
        "eglMakeCurrent",
        "eglSwapBuffers",
        "eglDestroyContext",
        "eglDestroySurface",
        "eglGetProcAddress"
    };
    const size_t symCount = sizeof(kRequiredEglSymbols) / sizeof(kRequiredEglSymbols[0]);
    const char *missing = NULL;
    for (size_t i = 0; i < symCount; i++) {
        if (dlsym(handle, kRequiredEglSymbols[i]) == NULL) {
            missing = kRequiredEglSymbols[i];
            LOGE("EGL loader guard: missing required symbol '%s' in '%s'", missing, libPath);
            break;
        }
    }

    dlclose(handle);
    (*env)->ReleaseStringUTFChars(env, libPathStr, libPath);
    return missing != NULL ? (*env)->NewStringUTF(env, missing) : NULL;
}


JNIEXPORT jintArray JNICALL Java_org_libre_launcher_game_GameView_nativeGetSurfaceSize(
        JNIEnv *env, jclass clazz, jobject surface) {
    (void)clazz;
    if (surface == NULL) return NULL;
    ANativeWindow *win = ANativeWindow_fromSurface(env, surface);
    if (win == NULL) return NULL;
    jint dims[2] = { ANativeWindow_getWidth(win), ANativeWindow_getHeight(win) };
    ANativeWindow_release(win);
    jintArray out = (*env)->NewIntArray(env, 2);
    if (out == NULL) return NULL;
    (*env)->SetIntArrayRegion(env, out, 0, 2, dims);
    return out;
}

JNIEXPORT jint JNICALL Java_org_libre_launcher_utils_JREUtils_chdir(JNIEnv *env, jclass clazz, jstring nameStr) {
	const char *name = (*env)->GetStringUTFChars(env, nameStr, NULL);
	int retval = chdir(name);
	(*env)->ReleaseStringUTFChars(env, nameStr, name);
	return retval;
}

JNIEnv* get_attached_env(JavaVM* jvm) {
    JNIEnv *jvm_env = NULL;
    jint env_result = (*jvm)->GetEnv(jvm, (void**)&jvm_env, JNI_VERSION_1_4);
    if(env_result == JNI_EDETACHED) {
        env_result = (*jvm)->AttachCurrentThreadAsDaemon(jvm, &jvm_env, NULL);
    }
    if(env_result != JNI_OK) {
        printf("get_attached_env failed: %i\n", env_result);
        return NULL;
    }
    return jvm_env;
}

// Android Bionic omits legacy utmp functions; stub them so Java 25 FFM OSHI (MC 26.4+) resolves CPU info
__attribute__((weak, visibility("default"), used)) void setutxent(void) {}
__attribute__((weak, visibility("default"), used)) void* getutxent(void) { return NULL; }
__attribute__((weak, visibility("default"), used)) void endutxent(void) {}

// Android Bionic omits legacy utmp functions; stub them so Java 25 FFM OSHI (MC 26.4+) resolves CPU info
