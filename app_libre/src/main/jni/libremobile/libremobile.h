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
void libre_glUseProgram(unsigned int program);
void libre_glBindVertexArray(unsigned int vao);
void libre_glBindBuffer(unsigned int target, unsigned int buffer);
void libre_glActiveTexture(unsigned int unit);
void libre_glBindTexture(unsigned int target, unsigned int tex);
void libre_glBindSampler(unsigned int unit, unsigned int sampler);
void libre_glDepthMask(unsigned char flag);
void libre_glColorMask(unsigned char r, unsigned char g, unsigned char b, unsigned char a);
void libre_glDepthFunc(unsigned int func);
void libre_glCullFace(unsigned int mode);
void libre_glFrontFace(unsigned int mode);
void libre_glBlendFunc(unsigned int sfactor, unsigned int dfactor);
void libre_glBlendFuncSeparate(unsigned int src_rgb, unsigned int dst_rgb, unsigned int src_alpha, unsigned int dst_alpha);
void libre_glBlendEquation(unsigned int mode);
void libre_glBlendEquationSeparate(unsigned int mode_rgb, unsigned int mode_alpha);
void libre_glViewport(int x, int y, int width, int height);
void libre_glScissor(int x, int y, int width, int height);
void libre_glEnablei(unsigned int cap, unsigned int index);
void libre_glDisablei(unsigned int cap, unsigned int index);
void libre_glDeleteProgram(unsigned int program);
void libre_glDeleteVertexArrays(int n, const unsigned int* arrays);
void libre_glDeleteBuffers(int n, const unsigned int* buffers);
void libre_glDeleteTextures(int n, const unsigned int* textures);
void libre_glDeleteSamplers(int n, const unsigned int* samplers);
void libre_glMultiDrawElements(unsigned int mode, const int* count, unsigned int type, const void* const* indices, int drawcount);
void libre_glMultiDrawArrays(unsigned int mode, const int* first, const int* count, int drawcount);
void libre_glMultiDrawElementsBaseVertex(unsigned int mode, const int* count, unsigned int type, const void* const* indices, int drawcount, const int* basevertex);
void libre_glMultiDrawElementsIndirect(unsigned int mode, unsigned int type, const void* indirect, int drawcount, int stride);
void libre_glMultiDrawArraysIndirect(unsigned int mode, const void* indirect, int drawcount, int stride);
void libre_fsr1_postprocess_before_swap(void* dpy, void* surf);
void libre_tbdr_invalidate_if_default_fbo(void);
void* libre_eglGetProcAddress(const char* procname);
unsigned int libre_eglMakeCurrent(void* dpy, void* draw, void* read, void* ctx);
void libre_adpf_report_swap();

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_GameView_nativeGetLiveViewportMetrics(
        JNIEnv *env,
        jclass clazz,
        jintArray out6);

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeIsFlagshipAdreno(
        JNIEnv *env,
        jclass clazz);

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeSetupSnapdragon(
        JNIEnv *env,
        jclass clazz);

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeSetupMobile(
        JNIEnv *env,
        jclass clazz,
        jboolean isAdreno,
        jboolean isMali,
        jboolean isXclipse);

JNIEXPORT void JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeSetCapabilityMask(
        JNIEnv *env,
        jclass clazz,
        jlong mask);

JNIEXPORT jlong JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeGetActiveCapabilities(
        JNIEnv *env,
        jclass clazz);

JNIEXPORT jstring JNICALL
Java_org_libre_launcher_game_renderer_impl_LibreMobileRenderSpec_nativeGetLibreGLStatsJson(
        JNIEnv *env,
        jclass clazz);

#ifdef __cplusplus
}
#endif
