#define _GNU_SOURCE
#include <jni.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <sys/mman.h>
#include <android/log.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>

#define TAG "LibreAudioTee"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define PCM_RING_BYTES (256 * 1024)
#define MAX_SL_WRAPPERS 16
#define MAX_AAUDIO_SLOTS 16

/* --------------------------------------------------------------------------
 * Frame-aligned PCM ring buffer (realtime audio thread uses trylock; never blocks)
 * -------------------------------------------------------------------------- */
static uint8_t s_ring[PCM_RING_BYTES];
static size_t s_ring_head = 0;
static size_t s_ring_tail = 0;
static size_t s_ring_len = 0;
static pthread_mutex_t s_ring_mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t s_ring_cond = PTHREAD_COND_INITIALIZER;
static bool s_cond_inited = false;

static volatile int s_tee_active = 0;
static volatile int s_sample_rate = 48000;
static volatile int s_channels = 2;
static volatile int s_has_audio = 0;
static volatile int s_hook_installed = 0;
static pthread_mutex_t s_hook_mutex = PTHREAD_MUTEX_INITIALIZER;

static void ensure_cond_init(void) {
    if (!__atomic_load_n(&s_cond_inited, __ATOMIC_ACQUIRE)) {
        pthread_mutex_lock(&s_ring_mutex);
        if (!s_cond_inited) {
            pthread_condattr_t attr;
            pthread_condattr_init(&attr);
            pthread_condattr_setclock(&attr, CLOCK_MONOTONIC);
            pthread_cond_init(&s_ring_cond, &attr);
            pthread_condattr_destroy(&attr);
            __atomic_store_n(&s_cond_inited, true, __ATOMIC_RELEASE);
        }
        pthread_mutex_unlock(&s_ring_mutex);
    }
}

static void ring_push_nonblocking(const uint8_t *data, size_t size, size_t frame_bytes) {
    if (!data || size == 0) return;
    if (!__atomic_load_n(&s_tee_active, __ATOMIC_ACQUIRE)) return;
    if (frame_bytes == 0) frame_bytes = 4;

    /* Drop trailing partial frame bytes to preserve PCM sample/channel alignment. */
    size = (size / frame_bytes) * frame_bytes;
    if (size == 0) return;

    __atomic_store_n(&s_has_audio, 1, __ATOMIC_RELEASE);

    /* Never block the realtime OpenSL / AAudio callback thread. */
    if (pthread_mutex_trylock(&s_ring_mutex) != 0) {
        return;
    }

    size_t max_aligned = (PCM_RING_BYTES / frame_bytes) * frame_bytes;
    if (size >= max_aligned) {
        size_t skip = size - max_aligned;
        /* Skip an exact multiple of frame_bytes so L/R channel order never flips. */
        skip = ((skip + frame_bytes - 1) / frame_bytes) * frame_bytes;
        if (skip >= size) {
            pthread_mutex_unlock(&s_ring_mutex);
            return;
        }
        data += skip;
        size -= skip;
        s_ring_head = 0;
        s_ring_tail = 0;
        s_ring_len = 0;
    } else if (s_ring_len + size > max_aligned) {
        size_t raw_drop = (s_ring_len + size) - max_aligned;
        size_t drop = ((raw_drop + frame_bytes - 1) / frame_bytes) * frame_bytes;
        if (drop > s_ring_len) drop = s_ring_len;
        s_ring_head = (s_ring_head + drop) % PCM_RING_BYTES;
        s_ring_len -= drop;
    }

    size_t first = PCM_RING_BYTES - s_ring_tail;
    if (first > size) first = size;
    memcpy(s_ring + s_ring_tail, data, first);
    if (size > first) {
        memcpy(s_ring, data + first, size - first);
    }
    s_ring_tail = (s_ring_tail + size) % PCM_RING_BYTES;
    s_ring_len += size;

    if (__atomic_load_n(&s_cond_inited, __ATOMIC_ACQUIRE)) {
        pthread_cond_signal(&s_ring_cond);
    }
    pthread_mutex_unlock(&s_ring_mutex);
}

static void tee_pcm_float_to_i16(const float *src, int32_t frames, int32_t ch) {
    if (!src || frames <= 0 || ch <= 0) return;
    if (!__atomic_load_n(&s_tee_active, __ATOMIC_ACQUIRE)) return;

    int32_t out_ch = (ch >= 2) ? 2 : 1;
    size_t frame_bytes = (size_t)out_ch * sizeof(int16_t);
    int16_t stack_buf[2048];
    int32_t chunk_frames = (int32_t)(sizeof(stack_buf) / frame_bytes);
    int32_t pos = 0;

    while (pos < frames) {
        int32_t n = frames - pos;
        if (n > chunk_frames) n = chunk_frames;
        for (int32_t i = 0; i < n; i++) {
            for (int32_t c = 0; c < out_ch; c++) {
                float v = src[(size_t)(pos + i) * (size_t)ch + (size_t)c];
                /* Guard NaN (!(v == v)) and clamp to [-1, 1]. */
                if (!(v == v)) v = 0.0f;
                else if (v > 1.0f) v = 1.0f;
                else if (v < -1.0f) v = -1.0f;
                stack_buf[i * out_ch + c] = (int16_t)(v * 32767.0f);
            }
        }
        ring_push_nonblocking((const uint8_t *)stack_buf, (size_t)n * frame_bytes, frame_bytes);
        pos += n;
    }
}

static void tee_pcm_i16(const int16_t *src, int32_t frames, int32_t ch) {
    if (!src || frames <= 0 || ch <= 0) return;
    if (!__atomic_load_n(&s_tee_active, __ATOMIC_ACQUIRE)) return;

    if (ch == 1 || ch == 2) {
        size_t frame_bytes = (size_t)ch * sizeof(int16_t);
        ring_push_nonblocking((const uint8_t *)src, (size_t)frames * frame_bytes, frame_bytes);
        return;
    }

    /* Downmix/copy first 2 channels when source stream has >2 channels. */
    int16_t stack_buf[2048];
    int32_t chunk_frames = (int32_t)(sizeof(stack_buf) / (2 * sizeof(int16_t)));
    int32_t pos = 0;
    while (pos < frames) {
        int32_t n = frames - pos;
        if (n > chunk_frames) n = chunk_frames;
        for (int32_t i = 0; i < n; i++) {
            size_t base = (size_t)(pos + i) * (size_t)ch;
            stack_buf[i * 2] = src[base];
            stack_buf[i * 2 + 1] = src[base + 1];
        }
        ring_push_nonblocking((const uint8_t *)stack_buf, (size_t)n * 2 * sizeof(int16_t), 4);
        pos += n;
    }
}

/* --------------------------------------------------------------------------
 * OpenSL ES vtable wrappers (SLObjectItf, SLEngineItf, BufferQueueItf)
 * -------------------------------------------------------------------------- */
typedef struct SLObjectWrapper SLObjectWrapper;
typedef struct SLEngineWrapper SLEngineWrapper;
typedef struct SLBufQWrapper SLBufQWrapper;

struct SLBufQWrapper {
    const struct SLAndroidSimpleBufferQueueItf_ *vtbl;
    struct SLAndroidSimpleBufferQueueItf_ vtbl_storage;
    SLAndroidSimpleBufferQueueItf real_q;
    slAndroidSimpleBufferQueueCallback real_cb;
    void *real_ctx;
    pthread_mutex_t cb_mutex;
    int sample_rate;
    int channels;
    int bits_per_sample;
    bool is_float;
    bool in_use;
};

struct SLEngineWrapper {
    const struct SLEngineItf_ *vtbl;
    struct SLEngineItf_ vtbl_storage;
    SLEngineItf real_eng;
    bool in_use;
};

struct SLObjectWrapper {
    const struct SLObjectItf_ *vtbl;
    struct SLObjectItf_ vtbl_storage;
    SLObjectItf real_obj;
    int kind; /* 0 = engine, 1 = audio player */
    int child_eng_idx;
    int child_bq_idx;
    int sample_rate;
    int channels;
    int bits_per_sample;
    bool is_float;
    bool in_use;
};

static pthread_mutex_t s_sl_mutex = PTHREAD_MUTEX_INITIALIZER;
static SLObjectWrapper s_obj_wrappers[MAX_SL_WRAPPERS];
static SLEngineWrapper s_eng_wrappers[MAX_SL_WRAPPERS];
static SLBufQWrapper s_bq_wrappers[MAX_SL_WRAPPERS];

static SLObjectWrapper *obj_from_itf(SLObjectItf self) {
    return (SLObjectWrapper *)self;
}
static SLEngineWrapper *eng_from_itf(SLEngineItf self) {
    return (SLEngineWrapper *)self;
}
static SLBufQWrapper *bq_from_itf(SLAndroidSimpleBufferQueueItf self) {
    return (SLBufQWrapper *)self;
}

static void sl_bq_trampoline(SLAndroidSimpleBufferQueueItf caller, void *pContext) {
    (void)caller;
    SLBufQWrapper *w = (SLBufQWrapper *)pContext;
    if (!w) return;
    pthread_mutex_lock(&w->cb_mutex);
    slAndroidSimpleBufferQueueCallback cb = w->real_cb;
    void *ctx = w->real_ctx;
    pthread_mutex_unlock(&w->cb_mutex);
    if (cb) {
        cb((SLAndroidSimpleBufferQueueItf)&w->vtbl, ctx);
    }
}

static SLresult sl_bq_Enqueue(SLAndroidSimpleBufferQueueItf self, const void *pBuffer, SLuint32 size) {
    SLBufQWrapper *w = bq_from_itf(self);
    if (pBuffer && size > 0 && __atomic_load_n(&s_tee_active, __ATOMIC_ACQUIRE)) {
        int ch = w->channels > 0 ? w->channels : 2;
        if (w->is_float) {
            int32_t frames = (int32_t)((size_t)size / (sizeof(float) * (size_t)ch));
            tee_pcm_float_to_i16((const float *)pBuffer, frames, ch);
        } else {
            int32_t frames = (int32_t)((size_t)size / (sizeof(int16_t) * (size_t)ch));
            tee_pcm_i16((const int16_t *)pBuffer, frames, ch);
        }
    }
    return (*w->real_q)->Enqueue(w->real_q, pBuffer, size);
}

static SLresult sl_bq_Clear(SLAndroidSimpleBufferQueueItf self) {
    SLBufQWrapper *w = bq_from_itf(self);
    return (*w->real_q)->Clear(w->real_q);
}

static SLresult sl_bq_GetState(SLAndroidSimpleBufferQueueItf self, SLAndroidSimpleBufferQueueState *pState) {
    SLBufQWrapper *w = bq_from_itf(self);
    return (*w->real_q)->GetState(w->real_q, pState);
}

static SLresult sl_bq_RegisterCallback(
        SLAndroidSimpleBufferQueueItf self,
        slAndroidSimpleBufferQueueCallback callback,
        void *pContext) {
    SLBufQWrapper *w = bq_from_itf(self);
    pthread_mutex_lock(&w->cb_mutex);
    w->real_cb = callback;
    w->real_ctx = pContext;
    pthread_mutex_unlock(&w->cb_mutex);
    if (!callback) {
        return (*w->real_q)->RegisterCallback(w->real_q, NULL, NULL);
    }
    return (*w->real_q)->RegisterCallback(w->real_q, sl_bq_trampoline, w);
}

static SLAndroidSimpleBufferQueueItf wrap_buffer_queue(SLObjectWrapper *owner, SLAndroidSimpleBufferQueueItf real_q) {
    if (!real_q) return NULL;
    pthread_mutex_lock(&s_sl_mutex);
    if (owner->child_bq_idx >= 0 && owner->child_bq_idx < MAX_SL_WRAPPERS) {
        SLBufQWrapper *existing = &s_bq_wrappers[owner->child_bq_idx];
        if (existing->in_use && existing->real_q == real_q) {
            pthread_mutex_unlock(&s_sl_mutex);
            return (SLAndroidSimpleBufferQueueItf)&existing->vtbl;
        }
    }
    for (int i = 0; i < MAX_SL_WRAPPERS; i++) {
        if (!s_bq_wrappers[i].in_use) {
            SLBufQWrapper *w = &s_bq_wrappers[i];
            memset(w, 0, sizeof(*w));
            pthread_mutex_init(&w->cb_mutex, NULL);
            w->in_use = true;
            w->real_q = real_q;
            w->sample_rate = owner->sample_rate > 0 ? owner->sample_rate : 48000;
            w->channels = owner->channels > 0 ? owner->channels : 2;
            w->bits_per_sample = owner->bits_per_sample > 0 ? owner->bits_per_sample : 16;
            w->is_float = owner->is_float;
            w->vtbl_storage.Enqueue = sl_bq_Enqueue;
            w->vtbl_storage.Clear = sl_bq_Clear;
            w->vtbl_storage.GetState = sl_bq_GetState;
            w->vtbl_storage.RegisterCallback = sl_bq_RegisterCallback;
            w->vtbl = &w->vtbl_storage;
            owner->child_bq_idx = i;
            pthread_mutex_unlock(&s_sl_mutex);
            return (SLAndroidSimpleBufferQueueItf)&w->vtbl;
        }
    }
    pthread_mutex_unlock(&s_sl_mutex);
    return real_q;
}

static SLresult sl_obj_Realize(SLObjectItf self, SLboolean async) {
    SLObjectWrapper *w = obj_from_itf(self);
    return (*w->real_obj)->Realize(w->real_obj, async);
}
static SLresult sl_obj_Resume(SLObjectItf self, SLboolean async) {
    SLObjectWrapper *w = obj_from_itf(self);
    return (*w->real_obj)->Resume(w->real_obj, async);
}
static SLresult sl_obj_GetState(SLObjectItf self, SLuint32 *pState) {
    SLObjectWrapper *w = obj_from_itf(self);
    return (*w->real_obj)->GetState(w->real_obj, pState);
}
static SLresult sl_obj_RegisterCallback(SLObjectItf self, slObjectCallback callback, void *pContext) {
    SLObjectWrapper *w = obj_from_itf(self);
    return (*w->real_obj)->RegisterCallback(w->real_obj, callback, pContext);
}
static void sl_obj_AbortAsyncOperation(SLObjectItf self) {
    SLObjectWrapper *w = obj_from_itf(self);
    (*w->real_obj)->AbortAsyncOperation(w->real_obj);
}
static void sl_obj_Destroy(SLObjectItf self) {
    SLObjectWrapper *w = obj_from_itf(self);
    SLObjectItf real = w->real_obj;
    if (real) {
        (*real)->Destroy(real);
    }
    pthread_mutex_lock(&s_sl_mutex);
    if (w->child_eng_idx >= 0 && w->child_eng_idx < MAX_SL_WRAPPERS) {
        s_eng_wrappers[w->child_eng_idx].in_use = false;
        s_eng_wrappers[w->child_eng_idx].real_eng = NULL;
    }
    if (w->child_bq_idx >= 0 && w->child_bq_idx < MAX_SL_WRAPPERS) {
        SLBufQWrapper *bq = &s_bq_wrappers[w->child_bq_idx];
        pthread_mutex_destroy(&bq->cb_mutex);
        bq->in_use = false;
        bq->real_q = NULL;
        bq->real_cb = NULL;
        bq->real_ctx = NULL;
    }
    w->child_eng_idx = -1;
    w->child_bq_idx = -1;
    w->in_use = false;
    w->real_obj = NULL;
    pthread_mutex_unlock(&s_sl_mutex);
}
static SLresult sl_obj_SetPriority(SLObjectItf self, SLint32 priority, SLboolean preemptable) {
    SLObjectWrapper *w = obj_from_itf(self);
    return (*w->real_obj)->SetPriority(w->real_obj, priority, preemptable);
}
static SLresult sl_obj_GetPriority(SLObjectItf self, SLint32 *pPriority, SLboolean *pPreemptable) {
    SLObjectWrapper *w = obj_from_itf(self);
    return (*w->real_obj)->GetPriority(w->real_obj, pPriority, pPreemptable);
}
static SLresult sl_obj_SetLossOfControlInterfaces(
        SLObjectItf self,
        SLint16 numInterfaces,
        SLInterfaceID *pInterfaceIDs,
        SLboolean enabled) {
    SLObjectWrapper *w = obj_from_itf(self);
    return (*w->real_obj)->SetLossOfControlInterfaces(w->real_obj, numInterfaces, pInterfaceIDs, enabled);
}

static SLObjectItf wrap_sl_object(SLObjectItf real_obj, int kind, int rate, int ch, int bps, bool is_float);
static SLEngineItf wrap_sl_engine(SLObjectWrapper *owner, SLEngineItf real_eng);

static SLInterfaceID s_iid_engine = NULL;
static SLInterfaceID s_iid_bufq = NULL;

static void resolve_sl_iids(void) {
    if (!s_iid_engine) {
        SLInterfaceID *p = (SLInterfaceID *)dlsym(RTLD_DEFAULT, "SL_IID_ENGINE");
        if (p) s_iid_engine = *p;
    }
    if (!s_iid_bufq) {
        SLInterfaceID *p = (SLInterfaceID *)dlsym(RTLD_DEFAULT, "SL_IID_ANDROIDSIMPLEBUFFERQUEUE");
        if (p) s_iid_bufq = *p;
    }
}

static bool sl_iid_eq(SLInterfaceID a, SLInterfaceID b) {
    if (!a || !b) return false;
    return a == b || memcmp(a, b, sizeof(struct SLInterfaceID_)) == 0;
}

static SLresult sl_obj_GetInterface(SLObjectItf self, const SLInterfaceID iid, void *pInterface) {
    SLObjectWrapper *w = obj_from_itf(self);
    SLresult res = (*w->real_obj)->GetInterface(w->real_obj, iid, pInterface);
    if (res != SL_RESULT_SUCCESS || !pInterface) return res;

    resolve_sl_iids();
    if (w->kind == 0 && sl_iid_eq(iid, s_iid_engine)) {
        SLEngineItf *out = (SLEngineItf *)pInterface;
        *out = wrap_sl_engine(w, *out);
        LOGI("Wrapped OpenSL SLEngineItf");
    } else if (w->kind == 1 && sl_iid_eq(iid, s_iid_bufq)) {
        SLAndroidSimpleBufferQueueItf *out = (SLAndroidSimpleBufferQueueItf *)pInterface;
        *out = wrap_buffer_queue(w, *out);
        LOGI("Wrapped OpenSL BufferQueue (rate=%d ch=%d bps=%d float=%d)",
             w->sample_rate, w->channels, w->bits_per_sample, w->is_float ? 1 : 0);
    }
    return res;
}

static SLObjectItf wrap_sl_object(SLObjectItf real_obj, int kind, int rate, int ch, int bps, bool is_float) {
    if (!real_obj) return NULL;
    pthread_mutex_lock(&s_sl_mutex);
    for (int i = 0; i < MAX_SL_WRAPPERS; i++) {
        if (!s_obj_wrappers[i].in_use) {
            SLObjectWrapper *w = &s_obj_wrappers[i];
            memset(w, 0, sizeof(*w));
            w->in_use = true;
            w->real_obj = real_obj;
            w->kind = kind;
            w->child_eng_idx = -1;
            w->child_bq_idx = -1;
            w->sample_rate = rate;
            w->channels = ch;
            w->bits_per_sample = bps;
            w->is_float = is_float;
            w->vtbl_storage.Realize = sl_obj_Realize;
            w->vtbl_storage.Resume = sl_obj_Resume;
            w->vtbl_storage.GetState = sl_obj_GetState;
            w->vtbl_storage.GetInterface = sl_obj_GetInterface;
            w->vtbl_storage.RegisterCallback = sl_obj_RegisterCallback;
            w->vtbl_storage.AbortAsyncOperation = sl_obj_AbortAsyncOperation;
            w->vtbl_storage.Destroy = sl_obj_Destroy;
            w->vtbl_storage.SetPriority = sl_obj_SetPriority;
            w->vtbl_storage.GetPriority = sl_obj_GetPriority;
            w->vtbl_storage.SetLossOfControlInterfaces = sl_obj_SetLossOfControlInterfaces;
            w->vtbl = &w->vtbl_storage;
            pthread_mutex_unlock(&s_sl_mutex);
            return (SLObjectItf)&w->vtbl;
        }
    }
    pthread_mutex_unlock(&s_sl_mutex);
    return real_obj;
}

static SLresult sl_eng_CreateLEDDevice(SLEngineItf self, SLObjectItf *pDevice, SLuint32 deviceID, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateLEDDevice(eng_from_itf(self)->real_eng, pDevice, deviceID, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_CreateVibraDevice(SLEngineItf self, SLObjectItf *pDevice, SLuint32 deviceID, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateVibraDevice(eng_from_itf(self)->real_eng, pDevice, deviceID, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_CreateAudioPlayer(
        SLEngineItf self,
        SLObjectItf *pPlayer,
        SLDataSource *pAudioSrc,
        SLDataSink *pAudioSnk,
        SLuint32 numInterfaces,
        const SLInterfaceID *pInterfaceIds,
        const SLboolean *pInterfaceRequired) {
    SLEngineWrapper *w = eng_from_itf(self);
    SLresult res = (*w->real_eng)->CreateAudioPlayer(
            w->real_eng, pPlayer, pAudioSrc, pAudioSnk, numInterfaces, pInterfaceIds, pInterfaceRequired);
    if (res == SL_RESULT_SUCCESS && pPlayer && *pPlayer) {
        int rate = 48000;
        int ch = 2;
        int bps = 16;
        bool is_float = false;

        if (pAudioSrc && pAudioSrc->pFormat) {
            SLuint32 fmt = *(const SLuint32 *)pAudioSrc->pFormat;
            if (fmt == SL_DATAFORMAT_PCM) {
                const SLDataFormat_PCM *pcm = (const SLDataFormat_PCM *)pAudioSrc->pFormat;
                int hz = (int)(pcm->samplesPerSec / 1000);
                if (hz >= 8000 && hz <= 96000) rate = hz;
                if (pcm->numChannels >= 1 && pcm->numChannels <= 8) ch = (int)pcm->numChannels;
                if (pcm->bitsPerSample == 16 || pcm->bitsPerSample == 32) bps = (int)pcm->bitsPerSample;
            } else if (fmt == SL_ANDROID_DATAFORMAT_PCM_EX) {
                const SLAndroidDataFormat_PCM_EX *pcm_ex = (const SLAndroidDataFormat_PCM_EX *)pAudioSrc->pFormat;
                int hz = (int)(pcm_ex->sampleRate / 1000);
                if (hz >= 8000 && hz <= 96000) rate = hz;
                if (pcm_ex->numChannels >= 1 && pcm_ex->numChannels <= 8) ch = (int)pcm_ex->numChannels;
                if (pcm_ex->bitsPerSample == 16 || pcm_ex->bitsPerSample == 32) bps = (int)pcm_ex->bitsPerSample;
                is_float = (pcm_ex->representation == SL_ANDROID_PCM_REPRESENTATION_FLOAT);
            }
            __atomic_store_n(&s_sample_rate, rate, __ATOMIC_RELEASE);
            __atomic_store_n(&s_channels, ch >= 2 ? 2 : 1, __ATOMIC_RELEASE);
        }
        *pPlayer = wrap_sl_object(*pPlayer, 1, rate, ch, bps, is_float);
    }
    return res;
}
static SLresult sl_eng_CreateAudioRecorder(SLEngineItf self, SLObjectItf *pRecorder, SLDataSource *pAudioSrc, SLDataSink *pAudioSnk, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateAudioRecorder(eng_from_itf(self)->real_eng, pRecorder, pAudioSrc, pAudioSnk, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_CreateMidiPlayer(SLEngineItf self, SLObjectItf *pPlayer, SLDataSource *pMIDISrc, SLDataSource *pBankSrc, SLDataSink *pAudioOutput, SLDataSink *pVibra, SLDataSink *pLEDArray, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateMidiPlayer(eng_from_itf(self)->real_eng, pPlayer, pMIDISrc, pBankSrc, pAudioOutput, pVibra, pLEDArray, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_CreateListener(SLEngineItf self, SLObjectItf *pListener, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateListener(eng_from_itf(self)->real_eng, pListener, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_Create3DGroup(SLEngineItf self, SLObjectItf *pGroup, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->Create3DGroup(eng_from_itf(self)->real_eng, pGroup, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_CreateOutputMix(SLEngineItf self, SLObjectItf *pMix, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateOutputMix(eng_from_itf(self)->real_eng, pMix, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_CreateMetadataExtractor(SLEngineItf self, SLObjectItf *pMetadataExtractor, SLDataSource *pDataSource, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateMetadataExtractor(eng_from_itf(self)->real_eng, pMetadataExtractor, pDataSource, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_CreateExtensionObject(SLEngineItf self, SLObjectItf *pObject, void *pParameters, SLuint32 objectID, SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    return (*eng_from_itf(self)->real_eng)->CreateExtensionObject(eng_from_itf(self)->real_eng, pObject, pParameters, objectID, numInterfaces, pInterfaceIds, pInterfaceRequired);
}
static SLresult sl_eng_QueryNumSupportedInterfaces(SLEngineItf self, SLuint32 objectID, SLuint32 *pNumSupportedInterfaces) {
    return (*eng_from_itf(self)->real_eng)->QueryNumSupportedInterfaces(eng_from_itf(self)->real_eng, objectID, pNumSupportedInterfaces);
}
static SLresult sl_eng_QuerySupportedInterfaces(SLEngineItf self, SLuint32 objectID, SLuint32 index, SLInterfaceID *pInterfaceId) {
    return (*eng_from_itf(self)->real_eng)->QuerySupportedInterfaces(eng_from_itf(self)->real_eng, objectID, index, pInterfaceId);
}
static SLresult sl_eng_QueryNumSupportedExtensions(SLEngineItf self, SLuint32 *pNumExtensions) {
    return (*eng_from_itf(self)->real_eng)->QueryNumSupportedExtensions(eng_from_itf(self)->real_eng, pNumExtensions);
}
static SLresult sl_eng_QuerySupportedExtension(SLEngineItf self, SLuint32 index, SLchar *pExtensionName, SLint16 *pNameLength) {
    return (*eng_from_itf(self)->real_eng)->QuerySupportedExtension(eng_from_itf(self)->real_eng, index, pExtensionName, pNameLength);
}
static SLresult sl_eng_IsExtensionSupported(SLEngineItf self, const SLchar *pExtensionName, SLboolean *pSupported) {
    return (*eng_from_itf(self)->real_eng)->IsExtensionSupported(eng_from_itf(self)->real_eng, pExtensionName, pSupported);
}

static SLEngineItf wrap_sl_engine(SLObjectWrapper *owner, SLEngineItf real_eng) {
    if (!real_eng) return NULL;
    pthread_mutex_lock(&s_sl_mutex);
    if (owner->child_eng_idx >= 0 && owner->child_eng_idx < MAX_SL_WRAPPERS) {
        SLEngineWrapper *existing = &s_eng_wrappers[owner->child_eng_idx];
        if (existing->in_use && existing->real_eng == real_eng) {
            pthread_mutex_unlock(&s_sl_mutex);
            return (SLEngineItf)&existing->vtbl;
        }
    }
    for (int i = 0; i < MAX_SL_WRAPPERS; i++) {
        if (!s_eng_wrappers[i].in_use) {
            SLEngineWrapper *w = &s_eng_wrappers[i];
            memset(w, 0, sizeof(*w));
            w->in_use = true;
            w->real_eng = real_eng;
            w->vtbl_storage.CreateLEDDevice = sl_eng_CreateLEDDevice;
            w->vtbl_storage.CreateVibraDevice = sl_eng_CreateVibraDevice;
            w->vtbl_storage.CreateAudioPlayer = sl_eng_CreateAudioPlayer;
            w->vtbl_storage.CreateAudioRecorder = sl_eng_CreateAudioRecorder;
            w->vtbl_storage.CreateMidiPlayer = sl_eng_CreateMidiPlayer;
            w->vtbl_storage.CreateListener = sl_eng_CreateListener;
            w->vtbl_storage.Create3DGroup = sl_eng_Create3DGroup;
            w->vtbl_storage.CreateOutputMix = sl_eng_CreateOutputMix;
            w->vtbl_storage.CreateMetadataExtractor = sl_eng_CreateMetadataExtractor;
            w->vtbl_storage.CreateExtensionObject = sl_eng_CreateExtensionObject;
            w->vtbl_storage.QueryNumSupportedInterfaces = sl_eng_QueryNumSupportedInterfaces;
            w->vtbl_storage.QuerySupportedInterfaces = sl_eng_QuerySupportedInterfaces;
            w->vtbl_storage.QueryNumSupportedExtensions = sl_eng_QueryNumSupportedExtensions;
            w->vtbl_storage.QuerySupportedExtension = sl_eng_QuerySupportedExtension;
            w->vtbl_storage.IsExtensionSupported = sl_eng_IsExtensionSupported;
            w->vtbl = &w->vtbl_storage;
            owner->child_eng_idx = i;
            pthread_mutex_unlock(&s_sl_mutex);
            return (SLEngineItf)&w->vtbl;
        }
    }
    pthread_mutex_unlock(&s_sl_mutex);
    return real_eng;
}

typedef SLresult (*pfn_slCreateEngine_t)(SLObjectItf *, SLuint32, const SLEngineOption *, SLuint32, const SLInterfaceID *, const SLboolean *);
static pfn_slCreateEngine_t s_real_slCreateEngine = NULL;

static SLresult libre_slCreateEngine(
        SLObjectItf *pEngine,
        SLuint32 numOptions,
        const SLEngineOption *pEngineOptions,
        SLuint32 numInterfaces,
        const SLInterfaceID *pInterfaceIds,
        const SLboolean *pInterfaceRequired) {
    pfn_slCreateEngine_t fn = __atomic_load_n(&s_real_slCreateEngine, __ATOMIC_ACQUIRE);
    if (!fn) {
        void *sym = dlsym(RTLD_DEFAULT, "slCreateEngine");
        if (sym && sym != (void *)libre_slCreateEngine) {
            fn = (pfn_slCreateEngine_t)sym;
            __atomic_store_n(&s_real_slCreateEngine, fn, __ATOMIC_RELEASE);
        }
    }
    if (!fn) return SL_RESULT_FEATURE_UNSUPPORTED;
    SLresult res = fn(
            pEngine, numOptions, pEngineOptions, numInterfaces, pInterfaceIds, pInterfaceRequired);
    if (res == SL_RESULT_SUCCESS && pEngine && *pEngine) {
        *pEngine = wrap_sl_object(*pEngine, 0, 0, 0, 0, false);
        LOGI("Wrapped OpenSL engine object");
    }
    return res;
}

/* --------------------------------------------------------------------------
 * AAudio callback fallback tee (if user overrides ALSOFT_DRIVERS=aaudio)
 * -------------------------------------------------------------------------- */
typedef int32_t (*aaudio_data_cb_t)(void *stream, void *userData, void *audioData, int32_t numFrames);
typedef void (*pfn_AAudioSetDataCb_t)(void *builder, aaudio_data_cb_t cb, void *userData);
typedef int32_t (*pfn_AAudioOpenStream_t)(void *builder, void **stream);
typedef int32_t (*pfn_AAudioGetInt_t)(void *stream);
typedef int32_t (*pfn_AAudioClose_t)(void *stream);

typedef struct {
    aaudio_data_cb_t real_cb;
    void *real_user;
    void *builder;
    void *stream;
    bool in_use;
} AAudioSlot;

static pthread_mutex_t s_aa_mutex = PTHREAD_MUTEX_INITIALIZER;
static AAudioSlot s_aa_slots[MAX_AAUDIO_SLOTS];
static pfn_AAudioSetDataCb_t s_real_aa_set_cb = NULL;
static pfn_AAudioOpenStream_t s_real_aa_open_stream = NULL;
static pfn_AAudioClose_t s_real_aa_close = NULL;
static pfn_AAudioGetInt_t s_real_aa_get_rate = NULL;
static pfn_AAudioGetInt_t s_real_aa_get_ch = NULL;
static pfn_AAudioGetInt_t s_real_aa_get_fmt = NULL;

static int32_t libre_aaudio_data_cb(void *stream, void *userData, void *audioData, int32_t numFrames) {
    AAudioSlot *slot = (AAudioSlot *)userData;
    if (!slot) return 0;
    aaudio_data_cb_t cb = __atomic_load_n(&slot->real_cb, __ATOMIC_ACQUIRE);
    if (!cb) return 0;
    void *real_user = __atomic_load_n(&slot->real_user, __ATOMIC_ACQUIRE);
    __atomic_store_n(&slot->stream, stream, __ATOMIC_RELEASE);

    int32_t ret = cb(stream, real_user, audioData, numFrames);
    if (audioData && numFrames > 0 && __atomic_load_n(&s_tee_active, __ATOMIC_ACQUIRE)) {
        pfn_AAudioGetInt_t get_rate = __atomic_load_n(&s_real_aa_get_rate, __ATOMIC_ACQUIRE);
        pfn_AAudioGetInt_t get_ch = __atomic_load_n(&s_real_aa_get_ch, __ATOMIC_ACQUIRE);
        pfn_AAudioGetInt_t get_fmt = __atomic_load_n(&s_real_aa_get_fmt, __ATOMIC_ACQUIRE);
        int32_t rate = get_rate ? get_rate(stream) : 48000;
        int32_t ch = get_ch ? get_ch(stream) : 2;
        int32_t fmt = get_fmt ? get_fmt(stream) : 1; /* 1=I16, 2=FLOAT */
        if (rate >= 8000 && rate <= 96000) __atomic_store_n(&s_sample_rate, rate, __ATOMIC_RELEASE);
        if (ch >= 1) __atomic_store_n(&s_channels, ch >= 2 ? 2 : 1, __ATOMIC_RELEASE);
        if (fmt == 2) {
            tee_pcm_float_to_i16((const float *)audioData, numFrames, ch);
        } else {
            tee_pcm_i16((const int16_t *)audioData, numFrames, ch);
        }
    }
    return ret;
}

static void libre_AAudioStreamBuilder_setDataCallback(void *builder, aaudio_data_cb_t cb, void *userData) {
    pfn_AAudioSetDataCb_t real_set_cb = __atomic_load_n(&s_real_aa_set_cb, __ATOMIC_ACQUIRE);
    if (!real_set_cb) return;
    if (!cb) {
        pthread_mutex_lock(&s_aa_mutex);
        for (int i = 0; i < MAX_AAUDIO_SLOTS; i++) {
            if (s_aa_slots[i].in_use && s_aa_slots[i].builder == builder && s_aa_slots[i].stream == NULL) {
                __atomic_store_n(&s_aa_slots[i].real_cb, NULL, __ATOMIC_RELEASE);
                __atomic_store_n(&s_aa_slots[i].real_user, NULL, __ATOMIC_RELEASE);
                s_aa_slots[i].builder = NULL;
                s_aa_slots[i].in_use = false;
                break;
            }
        }
        pthread_mutex_unlock(&s_aa_mutex);
        real_set_cb(builder, NULL, userData);
        return;
    }
    pthread_mutex_lock(&s_aa_mutex);
    int slot_idx = -1;
    for (int i = 0; i < MAX_AAUDIO_SLOTS; i++) {
        if (s_aa_slots[i].in_use && s_aa_slots[i].builder == builder && s_aa_slots[i].stream == NULL) {
            slot_idx = i;
            break;
        }
        if (slot_idx < 0 && !s_aa_slots[i].in_use) {
            slot_idx = i;
        }
    }
    if (slot_idx >= 0) {
        AAudioSlot *slot = &s_aa_slots[slot_idx];
        slot->in_use = true;
        slot->builder = builder;
        slot->stream = NULL;
        __atomic_store_n(&slot->real_user, userData, __ATOMIC_RELEASE);
        __atomic_store_n(&slot->real_cb, cb, __ATOMIC_RELEASE);
        pthread_mutex_unlock(&s_aa_mutex);
        real_set_cb(builder, libre_aaudio_data_cb, slot);
        return;
    }
    pthread_mutex_unlock(&s_aa_mutex);
    real_set_cb(builder, cb, userData);
}

static int32_t libre_AAudioStreamBuilder_openStream(void *builder, void **stream) {
    pfn_AAudioOpenStream_t real_open_stream = __atomic_load_n(&s_real_aa_open_stream, __ATOMIC_ACQUIRE);
    if (!real_open_stream) return -1;
    int32_t res = real_open_stream(builder, stream);
    pthread_mutex_lock(&s_aa_mutex);
    if (res == 0 && stream && *stream) {
        for (int i = 0; i < MAX_AAUDIO_SLOTS; i++) {
            if (s_aa_slots[i].in_use && s_aa_slots[i].builder == builder && s_aa_slots[i].stream == NULL) {
                __atomic_store_n(&s_aa_slots[i].stream, *stream, __ATOMIC_RELEASE);
                break;
            }
        }
    } else {
        for (int i = 0; i < MAX_AAUDIO_SLOTS; i++) {
            if (s_aa_slots[i].in_use && s_aa_slots[i].builder == builder && s_aa_slots[i].stream == NULL) {
                __atomic_store_n(&s_aa_slots[i].real_cb, NULL, __ATOMIC_RELEASE);
                __atomic_store_n(&s_aa_slots[i].real_user, NULL, __ATOMIC_RELEASE);
                s_aa_slots[i].builder = NULL;
                s_aa_slots[i].in_use = false;
                break;
            }
        }
    }
    pthread_mutex_unlock(&s_aa_mutex);
    return res;
}

static int32_t libre_AAudioStream_close(void *stream) {
    /* Close the stream FIRST so AAudio joins its realtime callback before releasing the slot. */
    pfn_AAudioClose_t real_close = __atomic_load_n(&s_real_aa_close, __ATOMIC_ACQUIRE);
    int32_t res = real_close ? real_close(stream) : 0;
    pthread_mutex_lock(&s_aa_mutex);
    for (int i = 0; i < MAX_AAUDIO_SLOTS; i++) {
        if (s_aa_slots[i].in_use && s_aa_slots[i].stream == stream) {
            __atomic_store_n(&s_aa_slots[i].real_cb, NULL, __ATOMIC_RELEASE);
            __atomic_store_n(&s_aa_slots[i].real_user, NULL, __ATOMIC_RELEASE);
            s_aa_slots[i].builder = NULL;
            s_aa_slots[i].stream = NULL;
            s_aa_slots[i].in_use = false;
        }
    }
    pthread_mutex_unlock(&s_aa_mutex);
    return res;
}

/* --------------------------------------------------------------------------
 * ELF GOT hook strictly scoped to libopenal.so (relocated d_ptr + original prot)
 * -------------------------------------------------------------------------- */
static void *libre_openal_dlsym(void *handle, const char *symbol) {
    void *sym = dlsym(handle, symbol);
    if (!symbol || !sym) return sym;

    if (strcmp(symbol, "slCreateEngine") == 0) {
        if (sym != (void *)libre_slCreateEngine) {
            __atomic_store_n(&s_real_slCreateEngine, (pfn_slCreateEngine_t)sym, __ATOMIC_RELEASE);
        }
        return (void *)libre_slCreateEngine;
    }
    if (strcmp(symbol, "AAudioStreamBuilder_setDataCallback") == 0) {
        __atomic_store_n(&s_real_aa_set_cb, (pfn_AAudioSetDataCb_t)sym, __ATOMIC_RELEASE);
        return (void *)libre_AAudioStreamBuilder_setDataCallback;
    }
    if (strcmp(symbol, "AAudioStreamBuilder_openStream") == 0) {
        __atomic_store_n(&s_real_aa_open_stream, (pfn_AAudioOpenStream_t)sym, __ATOMIC_RELEASE);
        return (void *)libre_AAudioStreamBuilder_openStream;
    }
    if (strcmp(symbol, "AAudioStream_close") == 0) {
        __atomic_store_n(&s_real_aa_close, (pfn_AAudioClose_t)sym, __ATOMIC_RELEASE);
        return (void *)libre_AAudioStream_close;
    }
    if (strcmp(symbol, "AAudioStream_getSampleRate") == 0) {
        __atomic_store_n(&s_real_aa_get_rate, (pfn_AAudioGetInt_t)sym, __ATOMIC_RELEASE);
    } else if (strcmp(symbol, "AAudioStream_getChannelCount") == 0) {
        __atomic_store_n(&s_real_aa_get_ch, (pfn_AAudioGetInt_t)sym, __ATOMIC_RELEASE);
    } else if (strcmp(symbol, "AAudioStream_getFormat") == 0) {
        __atomic_store_n(&s_real_aa_get_fmt, (pfn_AAudioGetInt_t)sym, __ATOMIC_RELEASE);
    }
    return sym;
}

static int get_page_prot(uintptr_t addr) {
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return PROT_READ;
    char line[512];
    int prot = PROT_READ;
    while (fgets(line, sizeof(line), f)) {
        unsigned long long start = 0, end = 0;
        char perms[8] = {0};
        if (sscanf(line, "%llx-%llx %7s", &start, &end, perms) == 3) {
            if (addr >= (uintptr_t)start && addr < (uintptr_t)end) {
                prot = 0;
                if (perms[0] == 'r') prot |= PROT_READ;
                if (perms[1] == 'w') prot |= PROT_WRITE;
                if (perms[2] == 'x') prot |= PROT_EXEC;
                break;
            }
        }
    }
    fclose(f);
    return prot;
}

static bool patch_got_slot(void **slot, void *replacement) {
    if (!slot || *slot == replacement) return true;
    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) page_size = 4096;
    uintptr_t addr = (uintptr_t)slot;
    uintptr_t page = addr & ~(uintptr_t)(page_size - 1);
    int orig_prot = get_page_prot(addr);
    if (orig_prot & PROT_WRITE) {
        *slot = replacement;
        return true;
    }
    if (mprotect((void *)page, (size_t)page_size, orig_prot | PROT_WRITE) != 0) {
        return false;
    }
    *slot = replacement;
    mprotect((void *)page, (size_t)page_size, orig_prot);
    return true;
}

static uintptr_t relocate_dyn_ptr(ElfW(Addr) load_bias, ElfW(Addr) d_ptr) {
    if (d_ptr == 0) return 0;
    return (d_ptr < load_bias) ? (uintptr_t)(load_bias + d_ptr) : (uintptr_t)d_ptr;
}

static int patch_openal_cb(struct dl_phdr_info *info, size_t size, void *data) {
    (void)size;
    int *patched = (int *)data;
    if (!info || !info->dlpi_name || !strstr(info->dlpi_name, "libopenal")) {
        return 0;
    }

    const ElfW(Dyn) *dyn = NULL;
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; i++) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = (const ElfW(Dyn) *)(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (!dyn) return 0;

    const ElfW(Sym) *symtab = NULL;
    const char *strtab = NULL;
    const void *jmprel = NULL;
    size_t jmprel_sz = 0;
    const void *reltab = NULL;
    size_t reltab_sz = 0;
    bool use_rela = false;

    for (const ElfW(Dyn) *d = dyn; d->d_tag != DT_NULL; d++) {
        switch (d->d_tag) {
            case DT_SYMTAB: symtab = (const ElfW(Sym) *)relocate_dyn_ptr(info->dlpi_addr, d->d_un.d_ptr); break;
            case DT_STRTAB: strtab = (const char *)relocate_dyn_ptr(info->dlpi_addr, d->d_un.d_ptr); break;
            case DT_JMPREL: jmprel = (const void *)relocate_dyn_ptr(info->dlpi_addr, d->d_un.d_ptr); break;
            case DT_PLTRELSZ: jmprel_sz = (size_t)d->d_un.d_val; break;
            case DT_PLTREL: use_rela = (d->d_un.d_val == DT_RELA); break;
#if defined(__LP64__)
            case DT_RELA: reltab = (const void *)relocate_dyn_ptr(info->dlpi_addr, d->d_un.d_ptr); break;
            case DT_RELASZ: reltab_sz = (size_t)d->d_un.d_val; break;
#else
            case DT_REL: reltab = (const void *)relocate_dyn_ptr(info->dlpi_addr, d->d_un.d_ptr); break;
            case DT_RELSZ: reltab_sz = (size_t)d->d_un.d_val; break;
#endif
        }
    }
    if (!symtab || !strtab) return 0;

#if defined(__LP64__)
    const ElfW(Rela) *tables[2] = { (const ElfW(Rela) *)jmprel, (const ElfW(Rela) *)reltab };
    size_t sizes[2] = { use_rela ? jmprel_sz : 0, reltab_sz };
    for (int t = 0; t < 2; t++) {
        if (!tables[t] || sizes[t] == 0) continue;
        size_t count = sizes[t] / sizeof(ElfW(Rela));
        for (size_t i = 0; i < count; i++) {
            uint32_t rtype = (uint32_t)ELF64_R_TYPE(tables[t][i].r_info);
            if (rtype != R_AARCH64_JUMP_SLOT && rtype != R_AARCH64_GLOB_DAT) continue;
            uint32_t sym_idx = (uint32_t)ELF64_R_SYM(tables[t][i].r_info);
            if (sym_idx == 0) continue;
            const char *name = strtab + symtab[sym_idx].st_name;
            void **slot = (void **)(info->dlpi_addr + tables[t][i].r_offset);
            if (strcmp(name, "dlsym") == 0) {
                if (patch_got_slot(slot, (void *)libre_openal_dlsym)) {
                    *patched = 1;
                    LOGI("Hooked dlsym GOT slot in %s", info->dlpi_name);
                }
            } else if (strcmp(name, "slCreateEngine") == 0) {
                if (*slot != (void *)libre_slCreateEngine) {
                    __atomic_store_n(&s_real_slCreateEngine, (pfn_slCreateEngine_t)(*slot), __ATOMIC_RELEASE);
                }
                if (patch_got_slot(slot, (void *)libre_slCreateEngine)) {
                    *patched = 1;
                    LOGI("Hooked slCreateEngine GOT slot in %s", info->dlpi_name);
                }
            }
        }
    }
#else
    (void)use_rela;
    const ElfW(Rel) *tables[2] = { (const ElfW(Rel) *)jmprel, (const ElfW(Rel) *)reltab };
    size_t sizes[2] = { jmprel_sz, reltab_sz };
    for (int t = 0; t < 2; t++) {
        if (!tables[t] || sizes[t] == 0) continue;
        size_t count = sizes[t] / sizeof(ElfW(Rel));
        for (size_t i = 0; i < count; i++) {
            uint32_t rtype = (uint32_t)ELF32_R_TYPE(tables[t][i].r_info);
            if (rtype != R_ARM_JUMP_SLOT && rtype != R_ARM_GLOB_DAT) continue;
            uint32_t sym_idx = (uint32_t)ELF32_R_SYM(tables[t][i].r_info);
            if (sym_idx == 0) continue;
            const char *name = strtab + symtab[sym_idx].st_name;
            void **slot = (void **)(info->dlpi_addr + tables[t][i].r_offset);
            if (strcmp(name, "dlsym") == 0) {
                if (patch_got_slot(slot, (void *)libre_openal_dlsym)) {
                    *patched = 1;
                    LOGI("Hooked dlsym GOT slot in %s", info->dlpi_name);
                }
            } else if (strcmp(name, "slCreateEngine") == 0) {
                if (*slot != (void *)libre_slCreateEngine) {
                    __atomic_store_n(&s_real_slCreateEngine, (pfn_slCreateEngine_t)(*slot), __ATOMIC_RELEASE);
                }
                if (patch_got_slot(slot, (void *)libre_slCreateEngine)) {
                    *patched = 1;
                    LOGI("Hooked slCreateEngine GOT slot in %s", info->dlpi_name);
                }
            }
        }
    }
#endif
    return *patched ? 1 : 0;
}

__attribute__((visibility("default")))
void libre_audio_hook_install(void) {
    ensure_cond_init();
    if (__atomic_load_n(&s_hook_installed, __ATOMIC_ACQUIRE)) return;
    pthread_mutex_lock(&s_hook_mutex);
    if (!__atomic_load_n(&s_hook_installed, __ATOMIC_ACQUIRE)) {
        int patched = 0;
        dl_iterate_phdr(patch_openal_cb, &patched);
        if (patched) {
            __atomic_store_n(&s_hook_installed, 1, __ATOMIC_RELEASE);
        }
    }
    pthread_mutex_unlock(&s_hook_mutex);
}

/* --------------------------------------------------------------------------
 * JNI surface: org.libre.launcher.NativeAudioTee
 * -------------------------------------------------------------------------- */
JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_NativeAudioTee_nativeInstallHook(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    libre_audio_hook_install();
    return __atomic_load_n(&s_hook_installed, __ATOMIC_ACQUIRE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_libre_launcher_NativeAudioTee_nativeSetCaptureEnabled(JNIEnv *env, jclass cls, jboolean enabled) {
    (void)env;
    (void)cls;
    ensure_cond_init();
    pthread_mutex_lock(&s_ring_mutex);
    s_ring_head = 0;
    s_ring_tail = 0;
    s_ring_len = 0;
    __atomic_store_n(&s_tee_active, enabled ? 1 : 0, __ATOMIC_RELEASE);
    pthread_cond_broadcast(&s_ring_cond);
    pthread_mutex_unlock(&s_ring_mutex);
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_NativeAudioTee_nativeGetSampleRate(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return __atomic_load_n(&s_sample_rate, __ATOMIC_ACQUIRE);
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_NativeAudioTee_nativeGetChannelCount(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return __atomic_load_n(&s_channels, __ATOMIC_ACQUIRE);
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_NativeAudioTee_nativeHasReceivedAudio(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return __atomic_load_n(&s_has_audio, __ATOMIC_ACQUIRE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_org_libre_launcher_NativeAudioTee_nativeReadPcm(
        JNIEnv *env,
        jclass cls,
        jbyteArray out_buf,
        jint max_bytes,
        jint timeout_ms) {
    (void)cls;
    if (!out_buf || max_bytes <= 0) return 0;
    ensure_cond_init();

    jint arr_len = (*env)->GetArrayLength(env, out_buf);
    if (max_bytes > arr_len) max_bytes = arr_len;
    if (max_bytes <= 0) return 0;

    pthread_mutex_lock(&s_ring_mutex);
    if (s_ring_len == 0 && timeout_ms > 0 && __atomic_load_n(&s_tee_active, __ATOMIC_ACQUIRE)) {
        struct timespec ts;
        clock_gettime(CLOCK_MONOTONIC, &ts);
        ts.tv_sec += timeout_ms / 1000;
        ts.tv_nsec += (long)(timeout_ms % 1000) * 1000000L;
        if (ts.tv_nsec >= 1000000000L) {
            ts.tv_sec += 1;
            ts.tv_nsec -= 1000000000L;
        }
        pthread_cond_timedwait(&s_ring_cond, &s_ring_mutex, &ts);
    }

    size_t to_read = s_ring_len < (size_t)max_bytes ? s_ring_len : (size_t)max_bytes;
    if (to_read == 0) {
        pthread_mutex_unlock(&s_ring_mutex);
        return 0;
    }

    uint8_t stack_tmp[8192];
    uint8_t *tmp = to_read <= sizeof(stack_tmp) ? stack_tmp : (uint8_t *)malloc(to_read);
    if (!tmp) {
        pthread_mutex_unlock(&s_ring_mutex);
        return 0;
    }

    size_t first = PCM_RING_BYTES - s_ring_head;
    if (first > to_read) first = to_read;
    memcpy(tmp, s_ring + s_ring_head, first);
    if (to_read > first) {
        memcpy(tmp + first, s_ring, to_read - first);
    }
    s_ring_head = (s_ring_head + to_read) % PCM_RING_BYTES;
    s_ring_len -= to_read;
    pthread_mutex_unlock(&s_ring_mutex);

    (*env)->SetByteArrayRegion(env, out_buf, 0, (jsize)to_read, (const jbyte *)tmp);
    if (tmp != stack_tmp) free(tmp);
    return (jint)to_read;
}
