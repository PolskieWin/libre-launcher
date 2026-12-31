#define _POSIX_C_SOURCE 200809L

#include "auth_guard.h"

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#ifndef AUTH_GUARD_HOST_TEST
#include <jni.h>
#define TAG "AuthGuard"
#include "../log.h"
extern const char* mojo_get_native_lib_dir(void);
#else
#define LOGW(...) ((void)0)
#define LOGE(...) ((void)0)
#endif

#define AUTH_MAX_PATH 1024

// Masked AUTH_PEPPER matching rust/libre_controls/src/auth_guard.rs.
// Unmasked with byte[i] ^ (((i * 0x5d) + 0xa3) & 0xff).
static const uint8_t MASKED_PEPPER[32] = {
    0xdf, 0x31, 0xc7, 0x5e, 0x45, 0x7f, 0xbe, 0xf6,
    0x98, 0x4f, 0x00, 0x6c, 0x76, 0x7c, 0x4a, 0x4c,
    0xc2, 0xb4, 0x23, 0x17, 0xcf, 0x83, 0xe0, 0x04,
    0x6d, 0x3a, 0x48, 0x92, 0xd6, 0x58, 0x22, 0x85
};

// ------------------------------------------------------------------ Minimal Local Handshake Crypto

static const uint32_t HS_SHA256_K[64] = {
    0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
    0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
    0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
    0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
    0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
    0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
    0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
    0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
};

typedef struct {
    uint32_t state[8];
    uint64_t bitlen;
    uint8_t data[64];
    size_t datalen;
} hs_sha256_ctx;

static void auth_zero_mem(void* ptr, size_t len) {
    volatile uint8_t* p = (volatile uint8_t*)ptr;
    for (size_t i = 0; i < len; i++) {
        p[i] = 0;
    }
}

static bool auth_ct_eq(const uint8_t* a, const uint8_t* b, size_t len) {
    uint8_t diff = 0;
    for (size_t i = 0; i < len; i++) {
        diff |= (uint8_t)(a[i] ^ b[i]);
    }
    return diff == 0;
}

static uint32_t hs_rotr32(uint32_t x, uint32_t n) {
    return (x >> n) | (x << (32u - n));
}

static void hs_sha256_transform(hs_sha256_ctx* ctx, const uint8_t block[64]) {
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = ((uint32_t)block[i * 4] << 24)
             | ((uint32_t)block[i * 4 + 1] << 16)
             | ((uint32_t)block[i * 4 + 2] << 8)
             | ((uint32_t)block[i * 4 + 3]);
    }
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = hs_rotr32(w[i - 15], 7) ^ hs_rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = hs_rotr32(w[i - 2], 17) ^ hs_rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }

    uint32_t a = ctx->state[0];
    uint32_t b = ctx->state[1];
    uint32_t c = ctx->state[2];
    uint32_t d = ctx->state[3];
    uint32_t e = ctx->state[4];
    uint32_t f = ctx->state[5];
    uint32_t g = ctx->state[6];
    uint32_t h = ctx->state[7];

    for (int i = 0; i < 64; i++) {
        uint32_t S1 = hs_rotr32(e, 6) ^ hs_rotr32(e, 11) ^ hs_rotr32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = h + S1 + ch + HS_SHA256_K[i] + w[i];
        uint32_t S0 = hs_rotr32(a, 2) ^ hs_rotr32(a, 13) ^ hs_rotr32(a, 22);
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        uint32_t t2 = S0 + maj;

        h = g;
        g = f;
        f = e;
        e = d + t1;
        d = c;
        c = b;
        b = a;
        a = t1 + t2;
    }

    ctx->state[0] += a;
    ctx->state[1] += b;
    ctx->state[2] += c;
    ctx->state[3] += d;
    ctx->state[4] += e;
    ctx->state[5] += f;
    ctx->state[6] += g;
    ctx->state[7] += h;
}

static void hs_sha256_init(hs_sha256_ctx* ctx) {
    ctx->state[0] = 0x6a09e667u;
    ctx->state[1] = 0xbb67ae85u;
    ctx->state[2] = 0x3c6ef372u;
    ctx->state[3] = 0xa54ff53au;
    ctx->state[4] = 0x510e527fu;
    ctx->state[5] = 0x9b05688cu;
    ctx->state[6] = 0x1f83d9abu;
    ctx->state[7] = 0x5be0cd19u;
    ctx->bitlen = 0;
    ctx->datalen = 0;
}

static void hs_sha256_update(hs_sha256_ctx* ctx, const uint8_t* data, size_t len) {
    for (size_t i = 0; i < len; i++) {
        ctx->data[ctx->datalen++] = data[i];
        if (ctx->datalen == 64) {
            hs_sha256_transform(ctx, ctx->data);
            ctx->bitlen += 512;
            ctx->datalen = 0;
        }
    }
}

static void hs_sha256_final(hs_sha256_ctx* ctx, uint8_t out[32]) {
    size_t i = ctx->datalen;
    ctx->data[i++] = 0x80;
    if (i > 56) {
        while (i < 64) ctx->data[i++] = 0;
        hs_sha256_transform(ctx, ctx->data);
        i = 0;
    }
    while (i < 56) ctx->data[i++] = 0;

    ctx->bitlen += (uint64_t)ctx->datalen * 8u;
    ctx->data[56] = (uint8_t)(ctx->bitlen >> 56);
    ctx->data[57] = (uint8_t)(ctx->bitlen >> 48);
    ctx->data[58] = (uint8_t)(ctx->bitlen >> 40);
    ctx->data[59] = (uint8_t)(ctx->bitlen >> 32);
    ctx->data[60] = (uint8_t)(ctx->bitlen >> 24);
    ctx->data[61] = (uint8_t)(ctx->bitlen >> 16);
    ctx->data[62] = (uint8_t)(ctx->bitlen >> 8);
    ctx->data[63] = (uint8_t)(ctx->bitlen);
    hs_sha256_transform(ctx, ctx->data);

    for (int j = 0; j < 8; j++) {
        out[j * 4]     = (uint8_t)(ctx->state[j] >> 24);
        out[j * 4 + 1] = (uint8_t)(ctx->state[j] >> 16);
        out[j * 4 + 2] = (uint8_t)(ctx->state[j] >> 8);
        out[j * 4 + 3] = (uint8_t)(ctx->state[j]);
    }
    auth_zero_mem(ctx->data, sizeof(ctx->data));
}

static void hs_sha256(const uint8_t* data, size_t len, uint8_t out[32]) {
    hs_sha256_ctx ctx;
    hs_sha256_init(&ctx);
    if (data && len > 0) hs_sha256_update(&ctx, data, len);
    hs_sha256_final(&ctx, out);
}

static void hs_hmac_sha256(const uint8_t* key, size_t keyLen, const uint8_t* msg, size_t msgLen, uint8_t out[32]) {
    uint8_t kblock[64];
    uint8_t ipad[64];
    uint8_t opad[64];
    uint8_t inner[32];
    memset(kblock, 0, sizeof(kblock));

    if (keyLen > 64) {
        hs_sha256(key, keyLen, kblock);
    } else if (key && keyLen > 0) {
        memcpy(kblock, key, keyLen);
    }

    for (size_t i = 0; i < 64; i++) {
        ipad[i] = (uint8_t)(kblock[i] ^ 0x36u);
        opad[i] = (uint8_t)(kblock[i] ^ 0x5cu);
    }

    hs_sha256_ctx ctx;
    hs_sha256_init(&ctx);
    hs_sha256_update(&ctx, ipad, 64);
    if (msg && msgLen > 0) hs_sha256_update(&ctx, msg, msgLen);
    hs_sha256_final(&ctx, inner);

    hs_sha256_init(&ctx);
    hs_sha256_update(&ctx, opad, 64);
    hs_sha256_update(&ctx, inner, 32);
    hs_sha256_final(&ctx, out);

    auth_zero_mem(kblock, sizeof(kblock));
    auth_zero_mem(ipad, sizeof(ipad));
    auth_zero_mem(opad, sizeof(opad));
    auth_zero_mem(inner, sizeof(inner));
}

static bool hs_read_urandom(uint8_t* out, size_t len) {
    int fd = open("/dev/urandom", O_RDONLY);
    if (fd < 0) return false;
    size_t got = 0;
    while (got < len) {
        ssize_t n = read(fd, out + got, len - got);
        if (n < 0) {
            if (errno == EINTR) continue;
            close(fd);
            return false;
        }
        if (n == 0) {
            close(fd);
            return false;
        }
        got += (size_t)n;
    }
    close(fd);
    return true;
}

// ------------------------------------------------------------------ Rust AuthGuard FFI Binding

typedef bool (*fn_auth_handshake_t)(const uint8_t* nonce32, uint8_t* out_mac32);
typedef void (*fn_auth_sha256_t)(const uint8_t* data, size_t len, uint8_t* out32);
typedef void (*fn_auth_hmac_sha256_t)(const uint8_t* key, size_t key_len, const uint8_t* msg, size_t msg_len, uint8_t* out32);
typedef bool (*fn_auth_init_t)(const char* data_dir, const char* game_home);
typedef bool (*fn_auth_is_valid_username_t)(const char* name);
typedef bool (*fn_auth_is_valid_uuid_t)(const char* uuid);
typedef bool (*fn_auth_validate_mc_jwt_t)(const char* token, bool check_expiry, int64_t now_sec);
typedef bool (*fn_auth_seal_account_t)(const char* profile_id, const char* username, const char* xuid,
                                       int64_t expires_at, const char* access_token, const char* refresh_token,
                                       char* out_hex, size_t out_hex_cap);
typedef bool (*fn_auth_verify_account_t)(const char* profile_id, const char* username, const char* xuid,
                                         int64_t expires_at, const char* access_token, const char* refresh_token,
                                         const char* integrity_tag);
typedef bool (*fn_auth_authorize_launch_t)(const char* profile_id, const char* username, const char* xuid,
                                           int64_t expires_at, const char* access_token, const char* refresh_token,
                                           const char* integrity_tag, int64_t now_sec);
typedef bool (*fn_auth_is_forbidden_jvm_arg_t)(const char* arg, const char* data_dir, const char* game_home);
typedef bool (*fn_auth_check_vm_args_t)(const char* const* args, int32_t count, char* err_buf, size_t err_buf_cap);
typedef bool (*fn_auth_is_minecraft_launch_t)(const char* main_class, const char* const* app_args, int32_t count);
typedef bool (*fn_auth_verify_launch_args_t)(const char* const* app_args, int32_t count, int64_t now_sec,
                                             char* err_buf, size_t err_buf_cap);

static pthread_once_t g_rust_auth_once = PTHREAD_ONCE_INIT;
static void* g_rust_auth_lib = NULL;
static bool g_rust_auth_ready = false;

static fn_auth_handshake_t p_auth_handshake = NULL;
static fn_auth_sha256_t p_auth_sha256 = NULL;
static fn_auth_hmac_sha256_t p_auth_hmac_sha256 = NULL;
static fn_auth_init_t p_auth_init = NULL;
static fn_auth_is_valid_username_t p_auth_is_valid_username = NULL;
static fn_auth_is_valid_uuid_t p_auth_is_valid_uuid = NULL;
static fn_auth_validate_mc_jwt_t p_auth_validate_mc_jwt = NULL;
static fn_auth_seal_account_t p_auth_seal_account = NULL;
static fn_auth_verify_account_t p_auth_verify_account = NULL;
static fn_auth_authorize_launch_t p_auth_authorize_launch = NULL;
static fn_auth_is_forbidden_jvm_arg_t p_auth_is_forbidden_jvm_arg = NULL;
static fn_auth_check_vm_args_t p_auth_check_vm_args = NULL;
static fn_auth_is_minecraft_launch_t p_auth_is_minecraft_launch = NULL;
static fn_auth_verify_launch_args_t p_auth_verify_launch_args = NULL;

static bool verify_rust_handshake(void) {
    uint8_t nonce[32];
    uint8_t got_mac[32];
    uint8_t expected_mac[32];
    uint8_t hs_input[32 + 20];
    uint8_t hs_key[32];
    uint8_t hs_msg[17 + 32];

    if (!hs_read_urandom(nonce, sizeof(nonce))) {
        return false;
    }
    if (!p_auth_handshake(nonce, got_mac)) {
        auth_zero_mem(nonce, sizeof(nonce));
        return false;
    }

    for (size_t i = 0; i < 32; i++) {
        uint8_t mask = (uint8_t)(((i * 0x5du) + 0xa3u) & 0xffu);
        hs_input[i] = (uint8_t)(MASKED_PEPPER[i] ^ mask);
    }
    memcpy(hs_input + 32, "libre-auth-hs-key-v1", 20);
    hs_sha256(hs_input, sizeof(hs_input), hs_key);

    memcpy(hs_msg, "libre-auth-hs-v1|", 17);
    memcpy(hs_msg + 17, nonce, 32);
    hs_hmac_sha256(hs_key, sizeof(hs_key), hs_msg, sizeof(hs_msg), expected_mac);

    bool ok = auth_ct_eq(got_mac, expected_mac, sizeof(expected_mac));

    auth_zero_mem(nonce, sizeof(nonce));
    auth_zero_mem(got_mac, sizeof(got_mac));
    auth_zero_mem(expected_mac, sizeof(expected_mac));
    auth_zero_mem(hs_input, sizeof(hs_input));
    auth_zero_mem(hs_key, sizeof(hs_key));
    auth_zero_mem(hs_msg, sizeof(hs_msg));
    return ok;
}

static void resolve_rust_auth(void) {
    g_rust_auth_lib = dlopen("liblibre_controls.so", RTLD_NOW | RTLD_LOCAL);
#ifndef AUTH_GUARD_HOST_TEST
    if (!g_rust_auth_lib) {
        const char* libDir = mojo_get_native_lib_dir();
        if (libDir && libDir[0] != '\0') {
            char fullPath[AUTH_MAX_PATH];
            int n = snprintf(fullPath, sizeof(fullPath), "%s/liblibre_controls.so", libDir);
            if (n > 0 && (size_t)n < sizeof(fullPath)) {
                g_rust_auth_lib = dlopen(fullPath, RTLD_NOW | RTLD_LOCAL);
            }
        }
    }
#endif
    if (!g_rust_auth_lib) {
        LOGE("Failed to load liblibre_controls.so; AuthGuard failing closed");
        return;
    }

#define AUTH_SYM(field, sym) \
    field = (__typeof__(field))dlsym(g_rust_auth_lib, sym); \
    if (!(field)) { \
        LOGE("Missing symbol %s in liblibre_controls.so; AuthGuard failing closed", sym); \
        return; \
    }

    AUTH_SYM(p_auth_handshake, "libre_auth_handshake");
    AUTH_SYM(p_auth_sha256, "libre_auth_sha256");
    AUTH_SYM(p_auth_hmac_sha256, "libre_auth_hmac_sha256");
    AUTH_SYM(p_auth_init, "libre_auth_init");
    AUTH_SYM(p_auth_is_valid_username, "libre_auth_is_valid_username");
    AUTH_SYM(p_auth_is_valid_uuid, "libre_auth_is_valid_uuid");
    AUTH_SYM(p_auth_validate_mc_jwt, "libre_auth_validate_mc_jwt");
    AUTH_SYM(p_auth_seal_account, "libre_auth_seal_account");
    AUTH_SYM(p_auth_verify_account, "libre_auth_verify_account");
    AUTH_SYM(p_auth_authorize_launch, "libre_auth_authorize_launch");
    AUTH_SYM(p_auth_is_forbidden_jvm_arg, "libre_auth_is_forbidden_jvm_arg");
    AUTH_SYM(p_auth_check_vm_args, "libre_auth_check_vm_args");
    AUTH_SYM(p_auth_is_minecraft_launch, "libre_auth_is_minecraft_launch");
    AUTH_SYM(p_auth_verify_launch_args, "libre_auth_verify_launch_args");
#undef AUTH_SYM

    if (!verify_rust_handshake()) {
        LOGE("AuthGuard handshake verification failed; failing closed");
        return;
    }

    g_rust_auth_ready = true;
}

static bool ensure_rust_auth_ready(void) {
    pthread_once(&g_rust_auth_once, resolve_rust_auth);
    return g_rust_auth_ready;
}

static void write_err(char* errBuf, size_t errBufSize, const char* msg) {
    if (errBuf && errBufSize > 0) {
        snprintf(errBuf, errBufSize, "%s", msg);
    }
}

// ------------------------------------------------------------------ Public C API (Fail-Closed Bridge)

void auth_sha256(const uint8_t* data, size_t len, uint8_t out[32]) {
    if (!out) return;
    if (!ensure_rust_auth_ready()) {
        memset(out, 0, 32);
        return;
    }
    p_auth_sha256(data, len, out);
}

void auth_hmac_sha256(const uint8_t* key, size_t keyLen, const uint8_t* msg, size_t msgLen, uint8_t out[32]) {
    if (!out) return;
    if (!ensure_rust_auth_ready()) {
        memset(out, 0, 32);
        return;
    }
    p_auth_hmac_sha256(key, keyLen, msg, msgLen, out);
}

bool auth_validate_mc_jwt(const char* token, bool checkExpiry, int64_t nowSec) {
    if (!ensure_rust_auth_ready()) return false;
    return p_auth_validate_mc_jwt(token, checkExpiry, nowSec);
}

bool auth_is_valid_username(const char* name) {
    if (!ensure_rust_auth_ready()) return false;
    return p_auth_is_valid_username(name);
}

bool auth_is_valid_uuid(const char* uuid) {
    if (!ensure_rust_auth_ready()) return false;
    return p_auth_is_valid_uuid(uuid);
}

bool auth_is_forbidden_jvm_arg(const char* arg, const char* dataDir, const char* gameHome) {
    if (!ensure_rust_auth_ready()) return true;
    return p_auth_is_forbidden_jvm_arg(arg, dataDir, gameHome);
}

bool auth_check_vm_args(const heap_str_array* vmArgs, char* errBuf, size_t errBufSize) {
    if (!ensure_rust_auth_ready()) {
        write_err(errBuf, errBufSize, "Native auth engine unavailable");
        return false;
    }
    if (!vmArgs || vmArgs->length < 0) {
        write_err(errBuf, errBufSize, "Invalid JVM argument list");
        return false;
    }
    if (!p_auth_check_vm_args((const char* const*)vmArgs->strings, (int32_t)vmArgs->length, errBuf, errBufSize)) {
        LOGW("Blocked forbidden JVM arg");
        return false;
    }
    return true;
}

bool auth_is_minecraft_launch(const char* mainClass, const heap_str_array* appArgs) {
    if (!ensure_rust_auth_ready()) return true;
    const char* const* args = appArgs ? (const char* const*)appArgs->strings : NULL;
    int32_t count = appArgs ? (int32_t)appArgs->length : 0;
    return p_auth_is_minecraft_launch(mainClass, args, count);
}

bool auth_verify_launch_args(const heap_str_array* appArgs, char* errBuf, size_t errBufSize) {
    if (!ensure_rust_auth_ready()) {
        write_err(errBuf, errBufSize, "Native auth engine unavailable");
        return false;
    }
    const char* const* args = appArgs ? (const char* const*)appArgs->strings : NULL;
    int32_t count = appArgs ? (int32_t)appArgs->length : 0;
    return p_auth_verify_launch_args(args, count, (int64_t)time(NULL), errBuf, errBufSize);
}

// ------------------------------------------------------------------ Host test hooks / JNI

#ifdef AUTH_GUARD_HOST_TEST

void auth_guard_test_set_paths(const char* dataDir, const char* gameHome) {
    if (!ensure_rust_auth_ready()) return;
    (void)p_auth_init(dataDir ? dataDir : "", gameHome ? gameHome : "");
}

bool auth_guard_test_seal(const char* profileId, const char* username, const char* xuid,
                          int64_t expiresAt, const char* accessToken, const char* refreshToken,
                          char outHex[65]) {
    if (!ensure_rust_auth_ready()) return false;
    return p_auth_seal_account(profileId, username, xuid, expiresAt, accessToken, refreshToken, outHex, 65);
}

bool auth_guard_test_verify(const char* profileId, const char* username, const char* xuid,
                            int64_t expiresAt, const char* accessToken, const char* refreshToken,
                            const char* integrityTag) {
    if (!ensure_rust_auth_ready()) return false;
    return p_auth_verify_account(profileId, username, xuid, expiresAt, accessToken, refreshToken, integrityTag);
}

bool auth_guard_test_authorize(const char* profileId, const char* username, const char* xuid,
                               int64_t expiresAt, const char* accessToken, const char* refreshToken,
                               const char* integrityTag, int64_t nowSec) {
    if (!ensure_rust_auth_ready()) return false;
    return p_auth_authorize_launch(profileId, username, xuid, expiresAt, accessToken, refreshToken, integrityTag, nowSec);
}

#else

static pthread_mutex_t g_path_mutex = PTHREAD_MUTEX_INITIALIZER;
static char g_data_dir[AUTH_MAX_PATH];
static char g_game_home[AUTH_MAX_PATH];

JNIEXPORT void JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeInit(JNIEnv* env, jclass clazz,
                                                           jstring dataDir, jstring gameHome) {
    (void)clazz;
    if (!ensure_rust_auth_ready()) return;

    const char* dStr = dataDir ? (*env)->GetStringUTFChars(env, dataDir, NULL) : NULL;
    const char* hStr = gameHome ? (*env)->GetStringUTFChars(env, gameHome, NULL) : NULL;

    pthread_mutex_lock(&g_path_mutex);
    if (dStr) {
        strncpy(g_data_dir, dStr, sizeof(g_data_dir) - 1);
        g_data_dir[sizeof(g_data_dir) - 1] = '\0';
    }
    if (hStr) {
        strncpy(g_game_home, hStr, sizeof(g_game_home) - 1);
        g_game_home[sizeof(g_game_home) - 1] = '\0';
    }
    (void)p_auth_init(g_data_dir, g_game_home);
    pthread_mutex_unlock(&g_path_mutex);

    if (dStr) (*env)->ReleaseStringUTFChars(env, dataDir, dStr);
    if (hStr) (*env)->ReleaseStringUTFChars(env, gameHome, hStr);
}

JNIEXPORT jstring JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeSealAccount(JNIEnv* env, jclass clazz,
                                                                  jstring profileId, jstring username, jstring xuid,
                                                                  jlong expiresAt, jstring accessToken, jstring refreshToken) {
    (void)clazz;
    if (!ensure_rust_auth_ready()) return NULL;

    const char* pId = profileId ? (*env)->GetStringUTFChars(env, profileId, NULL) : NULL;
    const char* uName = username ? (*env)->GetStringUTFChars(env, username, NULL) : NULL;
    const char* xId = xuid ? (*env)->GetStringUTFChars(env, xuid, NULL) : NULL;
    const char* aTok = accessToken ? (*env)->GetStringUTFChars(env, accessToken, NULL) : NULL;
    const char* rTok = refreshToken ? (*env)->GetStringUTFChars(env, refreshToken, NULL) : NULL;

    char hex[65];
    bool ok = p_auth_seal_account(pId, uName, xId, (int64_t)expiresAt, aTok, rTok, hex, sizeof(hex));

    if (pId) (*env)->ReleaseStringUTFChars(env, profileId, pId);
    if (uName) (*env)->ReleaseStringUTFChars(env, username, uName);
    if (xId) (*env)->ReleaseStringUTFChars(env, xuid, xId);
    if (aTok) (*env)->ReleaseStringUTFChars(env, accessToken, aTok);
    if (rTok) (*env)->ReleaseStringUTFChars(env, refreshToken, rTok);

    jstring res = ok ? (*env)->NewStringUTF(env, hex) : NULL;
    auth_zero_mem(hex, sizeof(hex));
    return res;
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeVerifyAccount(JNIEnv* env, jclass clazz,
                                                                    jstring profileId, jstring username, jstring xuid,
                                                                    jlong expiresAt, jstring accessToken, jstring refreshToken,
                                                                    jstring integrityTag) {
    (void)clazz;
    if (!ensure_rust_auth_ready()) return JNI_FALSE;

    const char* pId = profileId ? (*env)->GetStringUTFChars(env, profileId, NULL) : NULL;
    const char* uName = username ? (*env)->GetStringUTFChars(env, username, NULL) : NULL;
    const char* xId = xuid ? (*env)->GetStringUTFChars(env, xuid, NULL) : NULL;
    const char* aTok = accessToken ? (*env)->GetStringUTFChars(env, accessToken, NULL) : NULL;
    const char* rTok = refreshToken ? (*env)->GetStringUTFChars(env, refreshToken, NULL) : NULL;
    const char* tag = integrityTag ? (*env)->GetStringUTFChars(env, integrityTag, NULL) : NULL;

    bool ok = p_auth_verify_account(pId, uName, xId, (int64_t)expiresAt, aTok, rTok, tag);

    if (pId) (*env)->ReleaseStringUTFChars(env, profileId, pId);
    if (uName) (*env)->ReleaseStringUTFChars(env, username, uName);
    if (xId) (*env)->ReleaseStringUTFChars(env, xuid, xId);
    if (aTok) (*env)->ReleaseStringUTFChars(env, accessToken, aTok);
    if (rTok) (*env)->ReleaseStringUTFChars(env, refreshToken, rTok);
    if (tag) (*env)->ReleaseStringUTFChars(env, integrityTag, tag);

    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeValidateJwt(JNIEnv* env, jclass clazz,
                                                                  jstring token, jboolean checkExpiry) {
    (void)clazz;
    if (!ensure_rust_auth_ready() || !token) return JNI_FALSE;
    const char* tok = (*env)->GetStringUTFChars(env, token, NULL);
    bool ok = tok && p_auth_validate_mc_jwt(tok, checkExpiry == JNI_TRUE, (int64_t)time(NULL));
    if (tok) (*env)->ReleaseStringUTFChars(env, token, tok);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeAuthorizeLaunch(JNIEnv* env, jclass clazz,
                                                                      jstring profileId, jstring username, jstring xuid,
                                                                      jlong expiresAt, jstring accessToken, jstring refreshToken,
                                                                      jstring integrityTag) {
    (void)clazz;
    if (!ensure_rust_auth_ready()) return JNI_FALSE;

    const char* pId = profileId ? (*env)->GetStringUTFChars(env, profileId, NULL) : NULL;
    const char* uName = username ? (*env)->GetStringUTFChars(env, username, NULL) : NULL;
    const char* xId = xuid ? (*env)->GetStringUTFChars(env, xuid, NULL) : NULL;
    const char* aTok = accessToken ? (*env)->GetStringUTFChars(env, accessToken, NULL) : NULL;
    const char* rTok = refreshToken ? (*env)->GetStringUTFChars(env, refreshToken, NULL) : NULL;
    const char* tag = integrityTag ? (*env)->GetStringUTFChars(env, integrityTag, NULL) : NULL;

    bool ok = p_auth_authorize_launch(pId, uName, xId, (int64_t)expiresAt, aTok, rTok, tag, (int64_t)time(NULL));

    if (pId) (*env)->ReleaseStringUTFChars(env, profileId, pId);
    if (uName) (*env)->ReleaseStringUTFChars(env, username, uName);
    if (xId) (*env)->ReleaseStringUTFChars(env, xuid, xId);
    if (aTok) (*env)->ReleaseStringUTFChars(env, accessToken, aTok);
    if (rTok) (*env)->ReleaseStringUTFChars(env, refreshToken, rTok);
    if (tag) (*env)->ReleaseStringUTFChars(env, integrityTag, tag);

    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeIsJvmArgForbidden(JNIEnv* env, jclass clazz,
                                                                        jstring arg) {
    (void)clazz;
    if (!ensure_rust_auth_ready() || !arg) return JNI_TRUE;
    const char* s = (*env)->GetStringUTFChars(env, arg, NULL);
    if (!s) return JNI_TRUE;

    char dataDir[AUTH_MAX_PATH];
    char gameHome[AUTH_MAX_PATH];
    pthread_mutex_lock(&g_path_mutex);
    strncpy(dataDir, g_data_dir, sizeof(dataDir));
    dataDir[sizeof(dataDir) - 1] = '\0';
    strncpy(gameHome, g_game_home, sizeof(gameHome));
    gameHome[sizeof(gameHome) - 1] = '\0';
    pthread_mutex_unlock(&g_path_mutex);

    bool forbidden = p_auth_is_forbidden_jvm_arg(s, dataDir, gameHome);
    (*env)->ReleaseStringUTFChars(env, arg, s);
    return forbidden ? JNI_TRUE : JNI_FALSE;
}

#endif
