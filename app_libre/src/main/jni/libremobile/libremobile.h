#pragma once

#include <jni.h>
#include "libremobile_caps.h"

#ifdef __cplusplus
extern "C" {
#endif

const unsigned char* libre_glGetString(unsigned int name);
const unsigned char* glGetString(unsigned int name);
void libre_glEnable(unsigned int cap);
void libre_glDisable(unsigned int cap);
void libre_glTexImage1D(unsigned int target, int level, int internalformat, int width, int border, unsigned int format, unsigned int type, const void* pixels);
void libre_glTexImage2D(unsigned int target, int level, int internalformat, int width, int height, int border, unsigned int format, unsigned int type, const void* pixels);
void libre_glTexImage3D(unsigned int target, int level, int internalformat, int width, int height, int depth, int border, unsigned int format, unsigned int type, const void* pixels);
void libre_glGetTexLevelParameteriv(unsigned int target, int level, unsigned int pname, int* params);
void libre_glGetTexLevelParameterfv(unsigned int target, int level, unsigned int pname, float* params);
void libre_glBindFramebuffer(unsigned int target, unsigned int framebuffer);
void libre_glDeleteFramebuffers(int n, const unsigned int* framebuffers);
void libre_glPopAttrib(void);
void libre_tbdr_invalidate_if_default_fbo(void);
void* libre_eglGetProcAddress(const char* procname);
unsigned int libre_eglMakeCurrent(void* dpy, void* draw, void* read, void* ctx);
void libre_adpf_report_swap();

JNIEXPORT jboolean JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeIsFlagshipAdreno(
        JNIEnv *env,
        jclass clazz);

JNIEXPORT jboolean JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeSetupSnapdragon(
        JNIEnv *env,
        jclass clazz);

JNIEXPORT jboolean JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeSetupMobile(
        JNIEnv *env,
        jclass clazz,
        jboolean isAdreno,
        jboolean isMali,
        jboolean isXclipse);

JNIEXPORT void JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeSetCapabilityMask(
        JNIEnv *env,
        jclass clazz,
        jlong mask);

JNIEXPORT jlong JNICALL
Java_git_artdeell_mojo_game_renderer_impl_LibreMobileRenderSpec_nativeGetActiveCapabilities(
        JNIEnv *env,
        jclass clazz);

#ifdef __cplusplus
}
#endif
