extern const char* mojo_get_native_lib_dir(void);
//
// Created by maks on 20.09.2025.
//

#include <jni.h>
#include <dlfcn.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <linux/futex.h>
#include "../jvm_hooks/jvm_hooks.h"
#include "utils.h"
#include "load_stages.h"
#include "elf_hinter.h"
#include "auth_guard.h"
#include <mojoexec.h>

#define TAG __FILE_NAME__
#include "log.h"


typedef jint (*JNI_CreateJavaVM_t)(JavaVM** p_vm, JNIEnv** p_env, void* vm_args);

typedef struct {
    void* handle;
    JNI_CreateJavaVM_t JNI_CreateJavaVM;
    JNIEnv *vm_env;
    JavaVM *vm;
} java_vm_t;

extern void setup_abort_wait();
extern _Noreturn void abort_call(int code, bool is_signal);
extern void auth_clear_launch_ticket(void);

// Android 7+ requires the hinter to to provide proper library load paths.
bool apiRequiresHints() {
    static bool reqHints, reqReady = false;
    if(!reqReady) {
        reqHints = android_get_device_api_level() >= 24;
        reqReady = true;
    }
    return reqHints;
}

void throwException(JNIEnv *env, jint loadStage, jint errorCode, const char* errorInfo) {
    jclass loadException = (*env)->FindClass(env, "org/libre/launcher/utils/jre/VMLoadException");
    if(loadException == NULL) {
        jthrowable exception = (*env)->ExceptionOccurred(env);
        (*env)->Throw(env, exception);
        return;
    }
    jmethodID loadException_constructor = (*env)->GetMethodID(env, loadException, "<init>", "(Ljava/lang/String;II)V");
    if(errorInfo == NULL) errorInfo = "unspecified";
    jstring infoString = (*env)->NewStringUTF(env, errorInfo);
    jthrowable throwable = (*env)->NewObject(env,loadException, loadException_constructor, infoString, loadStage, errorCode);
    (*env)->DeleteLocalRef(env, infoString);
    (*env)->DeleteLocalRef(env, loadException);
    (*env)->Throw(env, throwable);
}

_Noreturn static void vm_exit(int code) {
    abort_call(code, false);
}

_Noreturn static void vm_abort() {
    abort_call(0, true);
}

static bool loadJavaVM(java_vm_t* java_vm, const char* jvm_path) {
    java_vm->handle = dlopen(jvm_path, RTLD_NOW | RTLD_GLOBAL);
    if(java_vm->handle == NULL) return false;
#define JVM_LOAD(name) java_vm->name = dlsym(java_vm->handle, #name)
    JVM_LOAD(JNI_CreateJavaVM);
#undef JVM_LOAD
    return java_vm->JNI_CreateJavaVM != NULL;
}

typedef struct {
    hinter_t awt;
    hinter_t nio;
    hinter_t instrument;
} vm_hinter_t;

// Some preloaded libs are still required. The main one is awt_headless, we must force Android to
// discover the correct version of libawt_xawt first.
// Separate hooks for agents are required because loading agents requires libinstrument which can't be loaded
// through our class loader hooks.
void vm_hinter_setup(vm_hinter_t* hinter, bool hasJavaAgents) {
    if(!apiRequiresHints()) return;
    hinter_process(&hinter->awt, "libawt_headless.so");
    hinter_process(&hinter->nio, "libnio.so");
    if(hasJavaAgents) {
        hinter_process(&hinter->instrument, "libinstrument.so");
    }
}

void vm_hinter_free(vm_hinter_t* hinter, bool hasJavaAgents) {
    if(!apiRequiresHints()) return;
    hinter_free(&hinter->awt);
    hinter_free(&hinter->nio);
    if(hasJavaAgents) {
        hinter_free(&hinter->instrument);
    }
}

static bool initializeJavaVM(java_vm_t* java_vm, JNIEnv *env, jstring vmpath, heap_str_array* vmargs, bool hasJavaAgents) {
    char* fail_msg;
#define FAIL(msg) {fail_msg = msg; goto fail;}

    const char* jvm_path = (*env)->GetStringUTFChars(env, vmpath, NULL);
    if(jvm_path == NULL) {
        hstr_free(vmargs);
        throwException(env, STAGE_LOAD_RUNTIME, JNI_ERR, "Failed to read JVM path");
        return false;
    }
    bool loaded = loadJavaVM(java_vm, jvm_path);
    const char* load_err = loaded ? NULL : dlerror();
    (*env)->ReleaseStringUTFChars(env, vmpath, jvm_path);
    if(!loaded) {
        hstr_free(vmargs);
        throwException(env, STAGE_LOAD_RUNTIME, JNI_ERR, load_err);
        return false;
    }

    jint userArgsCount = vmargs->length;
    jint javaVmArgsCount = userArgsCount + 2; // for exit and abort hooks
    JavaVMOption javaVmOptions[javaVmArgsCount];

    for(jint i = 0; i < userArgsCount; i++) {
        const char* arg = vmargs->strings[i];
        LOGI("VM arg: %s",arg);
        if(arg == NULL) FAIL("Unexpected NULL argument")
        javaVmOptions[i].optionString = arg;
    }

    javaVmOptions[userArgsCount].optionString = "exit";
    javaVmOptions[userArgsCount].extraInfo = vm_exit;
    javaVmOptions[userArgsCount + 1].optionString = "abort";
    javaVmOptions[userArgsCount + 1].extraInfo = vm_abort;

    JavaVMInitArgs initArgs;
    initArgs.nOptions = javaVmArgsCount;
    initArgs.options = javaVmOptions;
    initArgs.ignoreUnrecognized = JNI_TRUE;
    initArgs.version = JNI_VERSION_1_6;

    vm_hinter_t vh;
    vm_hinter_setup(&vh, hasJavaAgents);
    jint result = java_vm->JNI_CreateJavaVM(&java_vm->vm, &java_vm->vm_env, &initArgs);
    vm_hinter_free(&vh, hasJavaAgents);

    hstr_free(vmargs);

    if(result < 0) {
        dlclose(java_vm->handle);
        throwException(env, STAGE_CREATE_RUNTIME, result, NULL);
        return false;
    }
    return true;

    fail:
    hstr_free(vmargs);
    dlclose(java_vm->handle);
    throwException(env, STAGE_CREATE_RUNTIME, JNI_ERR, fail_msg);
    return false;
#undef FAIL
}

static bool executeMain(JNIEnv* vm_env, const char* mainClass, jobjectArray vm_appArgs) {
#define EXCEPTION_CHECK if((*vm_env)->ExceptionCheck(vm_env)) {(*vm_env)->ExceptionDescribe(vm_env); return false;}
    if(mainClass == NULL || mainClass[0] == '\0') {
        LOGE("executeMain: mainClass is NULL or empty");
        return false;
    }

    const char* start = mainClass;
    while(*start == ' ' || *start == '\t' || *start == '\r' || *start == '\n') start++;
    size_t len = strlen(start);
    while(len > 0 && (start[len - 1] == ' ' || start[len - 1] == '\t' || start[len - 1] == '\r' || start[len - 1] == '\n')) len--;

    if(len >= 6 && strcmp(start + len - 6, ".class") == 0) {
        len -= 6;
    }

    char mainClassSlashed[len + 1];
    char mainClassDotted[len + 1];
    for(size_t i = 0; i < len; i++) {
        char c = start[i];
        if(c == '.' || c == '/') {
            mainClassSlashed[i] = '/';
            mainClassDotted[i] = '.';
        } else {
            mainClassSlashed[i] = c;
            mainClassDotted[i] = c;
        }
    }
    mainClassSlashed[len] = '\0';
    mainClassDotted[len] = '\0';

    LOGI("Executing main class: %s (slashed: %s)", mainClassDotted, mainClassSlashed);

    jclass mainClassObj = (*vm_env)->FindClass(vm_env, mainClassSlashed);
    if(mainClassObj == NULL) {
        if((*vm_env)->ExceptionCheck(vm_env)) {
            (*vm_env)->ExceptionClear(vm_env);
        }
        LOGW("FindClass failed for %s, trying Thread context ClassLoader...", mainClassSlashed);
        jclass threadCls = (*vm_env)->FindClass(vm_env, "java/lang/Thread");
        if(threadCls != NULL) {
            jmethodID currentThreadMid = (*vm_env)->GetStaticMethodID(vm_env, threadCls, "currentThread", "()Ljava/lang/Thread;");
            jmethodID getContextClassLoaderMid = (*vm_env)->GetMethodID(vm_env, threadCls, "getContextClassLoader", "()Ljava/lang/ClassLoader;");
            if(currentThreadMid != NULL && getContextClassLoaderMid != NULL) {
                jobject currentThreadObj = (*vm_env)->CallStaticObjectMethod(vm_env, threadCls, currentThreadMid);
                if(currentThreadObj != NULL) {
                    jobject clObj = (*vm_env)->CallObjectMethod(vm_env, currentThreadObj, getContextClassLoaderMid);
                    if(clObj != NULL) {
                        jclass clCls = (*vm_env)->FindClass(vm_env, "java/lang/ClassLoader");
                        if(clCls != NULL) {
                            jmethodID loadClassMid = (*vm_env)->GetMethodID(vm_env, clCls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
                            if(loadClassMid != NULL) {
                                jstring dottedStr = (*vm_env)->NewStringUTF(vm_env, mainClassDotted);
                                mainClassObj = (jclass)(*vm_env)->CallObjectMethod(vm_env, clObj, loadClassMid, dottedStr);
                                (*vm_env)->DeleteLocalRef(vm_env, dottedStr);
                            }
                            (*vm_env)->DeleteLocalRef(vm_env, clCls);
                        }
                        (*vm_env)->DeleteLocalRef(vm_env, clObj);
                    }
                    (*vm_env)->DeleteLocalRef(vm_env, currentThreadObj);
                }
            }
            (*vm_env)->DeleteLocalRef(vm_env, threadCls);
        }
    }
    EXCEPTION_CHECK
    if(mainClassObj == NULL) {
        LOGE("Failed to find or load main class: %s", mainClassDotted);
        return false;
    }
    jmethodID mainMethod = (*vm_env)->GetStaticMethodID(vm_env, mainClassObj, "main", "([Ljava/lang/String;)V"); EXCEPTION_CHECK
    (*vm_env)->CallStaticVoidMethod(vm_env, mainClassObj, mainMethod, vm_appArgs); EXCEPTION_CHECK
    return true;
#undef EXCEPTION_CHECK
}

static void unloadJavaVM(java_vm_t* java_vm) {
    JavaVM *vm = java_vm->vm;
    (*vm)->DestroyJavaVM(vm);
    dlclose(java_vm->handle);
}

static void prepareSignalHandlers() {
    // Unset all signal handlers to create a good slate for JVM signal detection.
    struct sigaction clean_sa;
    memset(&clean_sa, 0, sizeof (struct sigaction));
    for(int sigid = SIGHUP; sigid < NSIG; sigid++) {
        // For some reason Android specifically checks if you set SIGSEGV to SIG_DFL.
        // There's probably a good reason for that but the signal handler here is
        // temporary and will be replaced by the Java VM's signal/crash handler.
        // Work around the warning by using SIG_IGN for SIGSEGV
        if(sigid == SIGSEGV) clean_sa.sa_handler = SIG_IGN;
        else clean_sa.sa_handler = SIG_DFL;
        sigaction(sigid, &clean_sa, NULL);
    }
}

extern bool installClassLoaderHooks(JNIEnv *env, JNIEnv* vm_env);

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_utils_jre_JavaRunner_nativeLoadJVM(JNIEnv *env, jclass clazz, jstring vmpath, jlong vmArgsL, jstring mainClass, jlong appArgsL, jboolean hasJavaAgents) {
    heap_str_array* vmArgs = (heap_str_array*) vmArgsL;
    heap_str_array* appArgs = (heap_str_array*) appArgsL;

    if(mainClass == NULL) {
        hstr_free(vmArgs);
        hstr_free(appArgs);
        throwException(env, STAGE_RUN_MAIN, JNI_ERR, "Main class name is NULL");
        return JNI_FALSE;
    }

    const char* mainClassNameBuf = (*env)->GetStringUTFChars(env, mainClass, NULL);
    size_t mainClassLen = strlen(mainClassNameBuf) + 1;
    char mainClassName[mainClassLen + 1];
    strncpy(mainClassName, mainClassNameBuf, mainClassLen + 1);
    (*env)->ReleaseStringUTFChars(env, mainClass, mainClassNameBuf);

    char authErr[160];
    if(!auth_check_vm_args(vmArgs, authErr, sizeof(authErr))) {
        auth_clear_launch_ticket();
        hstr_free(vmArgs);
        hstr_free(appArgs);
        throwException(env, STAGE_CREATE_RUNTIME, JNI_ERR, authErr);
        return JNI_FALSE;
    }
    if(auth_is_minecraft_launch(mainClassName, appArgs)) {
        if(!auth_verify_launch_args(appArgs, authErr, sizeof(authErr))) {
            hstr_free(vmArgs);
            hstr_free(appArgs);
            throwException(env, STAGE_CREATE_RUNTIME, JNI_ERR, authErr);
            return JNI_FALSE;
        }
    }

    java_vm_t java_vm;
    setup_abort_wait();
    prepareSignalHandlers();
    if(!initializeJavaVM(&java_vm, env, vmpath, vmArgs, hasJavaAgents)) {
        hstr_free(appArgs);
        return JNI_FALSE;
    }
    JNIEnv *vm_env = java_vm.vm_env;
    if(!installClassLoaderHooks(env, vm_env)) {
        hstr_free(appArgs);
        return JNI_FALSE;
    }

    hookExec(vm_env);

    // Promote libmojort.so and libutxent_shim.so to RTLD_GLOBAL (in both app and mojoexec
    // linker namespaces) before main() so Java 25 FFM SymbolLookup.defaultLookup() resolves
    // setutxent/getutxent/endutxent even if OSHI runs before liblwjgl.so is loaded.
    dlopen("libmojort.so", RTLD_NOLOAD | RTLD_GLOBAL);
    const char* libDir = mojo_get_native_lib_dir();
    if (libDir != NULL && libDir[0] != '\0') {
        char mojortPath[512];
        snprintf(mojortPath, sizeof(mojortPath), "%s/libmojort.so", libDir);
        dlopen(mojortPath, RTLD_NOLOAD | RTLD_GLOBAL);
        mojoexec_dlopen(mojortPath, RTLD_NOW | RTLD_GLOBAL);
        char shimPath[512];
        snprintf(shimPath, sizeof(shimPath), "%s/libutxent_shim.so", libDir);
        dlopen(shimPath, RTLD_NOW | RTLD_GLOBAL);
        mojoexec_dlopen(shimPath, RTLD_NOW | RTLD_GLOBAL);
    }

    jobjectArray vm_appArgs = hstr_to_jni(vm_env, appArgs, true);

    bool main_result = executeMain(vm_env, mainClassName, vm_appArgs);
    unloadJavaVM(&java_vm);
    if(!main_result) {
        throwException(env, STAGE_RUN_MAIN, JNI_ERR, "Failed to start the main class. Check latestlog.txt");
        return JNI_FALSE;
    }else {
        return JNI_TRUE;
    }
    // If the main method exits
}

JNIEXPORT jlong JNICALL
Java_org_libre_launcher_utils_jre_JavaRunner_nativeTransferArguments(JNIEnv *env, jclass clazz,
                                                                      jobjectArray args) {
    return (jlong) hstr_from_jni(env, args);
}