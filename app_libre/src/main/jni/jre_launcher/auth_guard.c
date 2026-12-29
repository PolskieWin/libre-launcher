#define _POSIX_C_SOURCE 200809L

#include "auth_guard.h"

#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#ifndef AUTH_GUARD_HOST_TEST
#include <jni.h>
#define TAG "AuthGuard"
#include "../log.h"
#else
#define LOGW(...) ((void)0)
#define LOGE(...) ((void)0)
#endif

#define AUTH_MAX_PATH 1024
#define AUTH_KEY_LEN 32
#define AUTH_TICKET_TTL_SEC 120
#define AUTH_KEY_FILE_NAME ".libre_auth.key"
#define AUTH_JWT_MIN_LEN 100
#define AUTH_JWT_MAX_LEN 8192
#define AUTH_EXP_MIN 1700000000LL
#define AUTH_EXP_MAX 4102444800LL

// Domain separation pepper combined with per-install CSPRNG key.
static const uint8_t AUTH_PEPPER[32] = {
    0x7c, 0x31, 0x9a, 0xe4, 0x52, 0x0b, 0x6f, 0xd8,
    0x13, 0xa7, 0x45, 0xce, 0x89, 0x20, 0xf3, 0x5a,
    0xb1, 0x64, 0x0e, 0x9d, 0x28, 0xc7, 0x41, 0xfa,
    0x36, 0x82, 0x5d, 0xe0, 0x19, 0x74, 0xab, 0x63
};

static pthread_mutex_t g_auth_mutex = PTHREAD_MUTEX_INITIALIZER;
static char g_data_dir[AUTH_MAX_PATH];
static char g_game_home[AUTH_MAX_PATH];
static uint8_t g_hmac_key[32];
static bool g_hmac_key_ready = false;

static uint8_t g_launch_ticket[32];
static bool g_ticket_valid = false;
static int64_t g_ticket_mono_sec = 0;

// ------------------------------------------------------------------ SHA-256

static const uint32_t SHA256_K[64] = {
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
} sha256_ctx;

static uint32_t rotr32(uint32_t x, uint32_t n) {
    return (x >> n) | (x << (32u - n));
}

static void sha256_transform(sha256_ctx* ctx, const uint8_t block[64]) {
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = ((uint32_t)block[i * 4] << 24)
             | ((uint32_t)block[i * 4 + 1] << 16)
             | ((uint32_t)block[i * 4 + 2] << 8)
             | ((uint32_t)block[i * 4 + 3]);
    }
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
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
        uint32_t S1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = h + S1 + ch + SHA256_K[i] + w[i];
        uint32_t S0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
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

static void sha256_init(sha256_ctx* ctx) {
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

static void sha256_update(sha256_ctx* ctx, const uint8_t* data, size_t len) {
    for (size_t i = 0; i < len; i++) {
        ctx->data[ctx->datalen++] = data[i];
        if (ctx->datalen == 64) {
            sha256_transform(ctx, ctx->data);
            ctx->bitlen += 512;
            ctx->datalen = 0;
        }
    }
}

static void sha256_final(sha256_ctx* ctx, uint8_t out[32]) {
    size_t i = ctx->datalen;
    ctx->data[i++] = 0x80;
    if (i > 56) {
        while (i < 64) ctx->data[i++] = 0;
        sha256_transform(ctx, ctx->data);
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
    sha256_transform(ctx, ctx->data);

    for (int j = 0; j < 8; j++) {
        out[j * 4]     = (uint8_t)(ctx->state[j] >> 24);
        out[j * 4 + 1] = (uint8_t)(ctx->state[j] >> 16);
        out[j * 4 + 2] = (uint8_t)(ctx->state[j] >> 8);
        out[j * 4 + 3] = (uint8_t)(ctx->state[j]);
    }
}

void auth_sha256(const uint8_t* data, size_t len, uint8_t out[32]) {
    sha256_ctx ctx;
    sha256_init(&ctx);
    if (data && len > 0) sha256_update(&ctx, data, len);
    sha256_final(&ctx, out);
}

void auth_hmac_sha256(const uint8_t* key, size_t keyLen, const uint8_t* msg, size_t msgLen, uint8_t out[32]) {
    uint8_t kblock[64];
    uint8_t ipad[64];
    uint8_t opad[64];
    uint8_t inner[32];
    memset(kblock, 0, sizeof(kblock));

    if (keyLen > 64) {
        auth_sha256(key, keyLen, kblock);
    } else if (key && keyLen > 0) {
        memcpy(kblock, key, keyLen);
    }

    for (size_t i = 0; i < 64; i++) {
        ipad[i] = (uint8_t)(kblock[i] ^ 0x36u);
        opad[i] = (uint8_t)(kblock[i] ^ 0x5cu);
    }

    sha256_ctx ctx;
    sha256_init(&ctx);
    sha256_update(&ctx, ipad, 64);
    if (msg && msgLen > 0) sha256_update(&ctx, msg, msgLen);
    sha256_final(&ctx, inner);

    sha256_init(&ctx);
    sha256_update(&ctx, opad, 64);
    sha256_update(&ctx, inner, 32);
    sha256_final(&ctx, out);

    volatile uint8_t* p = kblock;
    for (size_t i = 0; i < sizeof(kblock); i++) p[i] = 0;
}

static bool auth_ct_eq(const uint8_t* a, const uint8_t* b, size_t len) {
    uint8_t diff = 0;
    for (size_t i = 0; i < len; i++) {
        diff |= (uint8_t)(a[i] ^ b[i]);
    }
    return diff == 0;
}

static void auth_to_hex(const uint8_t* data, size_t len, char* outHex) {
    static const char HEX[] = "0123456789abcdef";
    for (size_t i = 0; i < len; i++) {
        outHex[i * 2]     = HEX[(data[i] >> 4) & 0x0f];
        outHex[i * 2 + 1] = HEX[data[i] & 0x0f];
    }
    outHex[len * 2] = '\0';
}

static void auth_zero_mem(void* ptr, size_t len) {
    volatile uint8_t* p = (volatile uint8_t*)ptr;
    for (size_t i = 0; i < len; i++) p[i] = 0;
}

// ------------------------------------------------------------------ Base64URL & JWT

static int b64url_val(unsigned char c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '-') return 62;
    if (c == '_') return 63;
    return -1;
}

static bool b64url_decode(const char* in, size_t inLen, uint8_t* out, size_t outCap, size_t* outLen) {
    if (!in || inLen == 0) return false;
    while (inLen > 0 && in[inLen - 1] == '=') inLen--;
    if (inLen == 0 || (inLen % 4) == 1) return false;

    size_t pos = 0;
    size_t i = 0;
    while (i < inLen) {
        int v0 = b64url_val((unsigned char)in[i++]);
        int v1 = (i < inLen) ? b64url_val((unsigned char)in[i++]) : -1;
        if (v0 < 0 || v1 < 0) return false;
        if (pos >= outCap) return false;
        out[pos++] = (uint8_t)((v0 << 2) | (v1 >> 4));

        if (i < inLen) {
            int v2 = b64url_val((unsigned char)in[i++]);
            if (v2 < 0) return false;
            if (pos >= outCap) return false;
            out[pos++] = (uint8_t)(((v1 & 0x0f) << 4) | (v2 >> 2));

            if (i < inLen) {
                int v3 = b64url_val((unsigned char)in[i++]);
                if (v3 < 0) return false;
                if (pos >= outCap) return false;
                out[pos++] = (uint8_t)(((v2 & 0x03) << 6) | v3);
            }
        }
    }
    *outLen = pos;
    return true;
}

static const char* json_find_key_value(const char* json, size_t jsonLen, const char* key) {
    size_t keyLen = strlen(key);
    const char* end = json + jsonLen;
    for (const char* p = json; p + keyLen + 3 <= end; p++) {
        if (*p != '"') continue;
        if (memcmp(p + 1, key, keyLen) != 0 || p[1 + keyLen] != '"') continue;
        const char* q = p + 2 + keyLen;
        while (q < end && (*q == ' ' || *q == '\t' || *q == '\r' || *q == '\n')) q++;
        if (q >= end || *q != ':') continue;
        q++;
        while (q < end && (*q == ' ' || *q == '\t' || *q == '\r' || *q == '\n')) q++;
        if (q >= end) return NULL;
        return q;
    }
    return NULL;
}

static bool json_parse_int64_claim(const char* json, size_t jsonLen, const char* key, int64_t* out) {
    const char* v = json_find_key_value(json, jsonLen, key);
    if (!v) return false;
    const char* end = json + jsonLen;
    if (v >= end || (*v < '0' || *v > '9')) return false;
    int64_t val = 0;
    while (v < end && *v >= '0' && *v <= '9') {
        if (val > (INT64_MAX - 9) / 10) return false;
        val = val * 10 + (*v - '0');
        v++;
    }
    *out = val;
    return true;
}

static bool str_eq_ci_prefix(const char* s, const char* prefix) {
    while (*prefix) {
        if (!*s || tolower((unsigned char)*s) != tolower((unsigned char)*prefix)) return false;
        s++;
        prefix++;
    }
    return true;
}

static bool str_eq_ci(const char* a, const char* b) {
    while (*a && *b) {
        if (tolower((unsigned char)*a) != tolower((unsigned char)*b)) return false;
        a++;
        b++;
    }
    return *a == '\0' && *b == '\0';
}

bool auth_validate_mc_jwt(const char* token, bool checkExpiry, int64_t nowSec) {
    if (!token) return false;
    size_t len = strlen(token);
    if (len < AUTH_JWT_MIN_LEN || len > AUTH_JWT_MAX_LEN) return false;

    const char* dot1 = strchr(token, '.');
    if (!dot1 || dot1 == token) return false;
    const char* dot2 = strchr(dot1 + 1, '.');
    if (!dot2 || dot2 == dot1 + 1) return false;
    if (strchr(dot2 + 1, '.') != NULL) return false;

    size_t hLen = (size_t)(dot1 - token);
    size_t pLen = (size_t)(dot2 - (dot1 + 1));
    size_t sLen = len - (size_t)((dot2 + 1) - token);
    if (hLen == 0 || pLen == 0 || sLen == 0) return false;

    uint8_t header[1024];
    uint8_t payload[6144];
    uint8_t sig[1024];
    size_t headerLen = 0, payloadLen = 0, sigLen = 0;

    if (!b64url_decode(token, hLen, header, sizeof(header) - 1, &headerLen)) return false;
    if (!b64url_decode(dot1 + 1, pLen, payload, sizeof(payload) - 1, &payloadLen)) return false;
    if (!b64url_decode(dot2 + 1, sLen, sig, sizeof(sig), &sigLen)) return false;

    if (headerLen < 8 || payloadLen < 16 || sigLen < 32) return false;
    header[headerLen] = '\0';
    payload[payloadLen] = '\0';

    if (header[0] != '{' || payload[0] != '{') return false;

    const char* algVal = json_find_key_value((const char*)header, headerLen, "alg");
    if (!algVal) return false;
    if (*algVal == '"') {
        const char* start = algVal + 1;
        size_t avail = (size_t)(((const char*)header + headerLen) - start);
        if (avail >= 5 && str_eq_ci_prefix(start, "none") && start[4] == '"') {
            return false;
        }
    }

    int64_t exp = 0;
    if (!json_parse_int64_claim((const char*)payload, payloadLen, "exp", &exp)) return false;
    if (exp < AUTH_EXP_MIN || exp > AUTH_EXP_MAX) return false;

    bool hasMcClaim =
        json_find_key_value((const char*)payload, payloadLen, "xuid") != NULL ||
        json_find_key_value((const char*)payload, payloadLen, "yggt") != NULL ||
        json_find_key_value((const char*)payload, payloadLen, "auth") != NULL ||
        json_find_key_value((const char*)payload, payloadLen, "pfd")  != NULL;
    if (!hasMcClaim) return false;

    if (checkExpiry) {
        if (nowSec >= exp + 60) return false;
        int64_t nbf = 0;
        if (json_parse_int64_claim((const char*)payload, payloadLen, "nbf", &nbf)) {
            if (nowSec + 300 < nbf) return false;
        }
    }
    return true;
}

// ------------------------------------------------------------------ Profile validation

bool auth_is_valid_username(const char* name) {
    if (!name) return false;
    size_t len = strlen(name);
    if (len < 3 || len > 16) return false;
    for (size_t i = 0; i < len; i++) {
        unsigned char c = (unsigned char)name[i];
        if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) {
            return false;
        }
    }
    static const char* const BLOCKLIST[] = {
        "steve", "alex", "player", "demo.player", "cracked", "offline", "null"
    };
    for (size_t i = 0; i < sizeof(BLOCKLIST) / sizeof(BLOCKLIST[0]); i++) {
        if (str_eq_ci(name, BLOCKLIST[i])) return false;
    }
    return true;
}

static bool normalize_uuid32(const char* uuid, char out32[33]) {
    if (!uuid) return false;
    size_t len = strlen(uuid);
    size_t j = 0;
    bool allZero = true;

    if (len == 32) {
        for (size_t i = 0; i < 32; i++) {
            unsigned char c = (unsigned char)uuid[i];
            if (!isxdigit(c)) return false;
            char lc = (char)tolower(c);
            if (lc != '0') allZero = false;
            out32[j++] = lc;
        }
    } else if (len == 36) {
        for (size_t i = 0; i < 36; i++) {
            unsigned char c = (unsigned char)uuid[i];
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (c != '-') return false;
                continue;
            }
            if (!isxdigit(c)) return false;
            char lc = (char)tolower(c);
            if (lc != '0') allZero = false;
            out32[j++] = lc;
        }
    } else {
        return false;
    }

    if (j != 32 || allZero) return false;
    out32[32] = '\0';
    return true;
}

bool auth_is_valid_uuid(const char* uuid) {
    char tmp[33];
    return normalize_uuid32(uuid, tmp);
}

// ------------------------------------------------------------------ Key management & HMAC

static bool read_exact_fd(int fd, uint8_t* buf, size_t len) {
    size_t got = 0;
    while (got < len) {
        ssize_t n = read(fd, buf + got, len - got);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (n == 0) return false;
        got += (size_t)n;
    }
    return true;
}

static bool write_exact_fd(int fd, const uint8_t* buf, size_t len) {
    size_t put = 0;
    while (put < len) {
        ssize_t n = write(fd, buf + put, len - put);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        put += (size_t)n;
    }
    return true;
}

static bool gen_random_bytes(uint8_t* out, size_t len) {
    int fd = open("/dev/urandom", O_RDONLY);
    if (fd < 0) return false;
    bool ok = read_exact_fd(fd, out, len);
    close(fd);
    return ok;
}

static bool ensure_hmac_key_locked(void) {
    if (g_hmac_key_ready) return true;
    if (g_data_dir[0] == '\0') return false;

    char keyPath[AUTH_MAX_PATH + 32];
    int kpLen = snprintf(keyPath, sizeof(keyPath), "%s/%s", g_data_dir, AUTH_KEY_FILE_NAME);
    if (kpLen <= 0 || (size_t)kpLen >= sizeof(keyPath)) return false;

    uint8_t installKey[AUTH_KEY_LEN];
    bool loaded = false;

    int fd = open(keyPath, O_RDONLY);
    if (fd >= 0) {
        loaded = read_exact_fd(fd, installKey, AUTH_KEY_LEN);
        close(fd);
    }

    if (!loaded) {
        for (int attempt = 0; attempt < 2 && !loaded; attempt++) {
            int cfd = open(keyPath, O_CREAT | O_EXCL | O_WRONLY, 0600);
            if (cfd >= 0) {
                (void)fchmod(cfd, 0600);
                if (gen_random_bytes(installKey, AUTH_KEY_LEN) &&
                    write_exact_fd(cfd, installKey, AUTH_KEY_LEN)) {
                    (void)fsync(cfd);
                    loaded = true;
                }
                close(cfd);
                if (!loaded) unlink(keyPath);
            } else if (errno == EEXIST) {
                // Another process/thread created the key; wait briefly if it is still writing.
                for (int r = 0; r < 20 && !loaded; r++) {
                    int rfd = open(keyPath, O_RDONLY);
                    if (rfd >= 0) {
                        loaded = read_exact_fd(rfd, installKey, AUTH_KEY_LEN);
                        close(rfd);
                        if (loaded) break;
                    }
                    struct timespec ts = {0, 5000000L}; // 5ms
                    nanosleep(&ts, NULL);
                }
                if (!loaded && attempt == 0) {
                    unlink(keyPath);
                }
            } else {
                break;
            }
        }
    }

    if (!loaded) return false;

    uint8_t combined[sizeof(AUTH_PEPPER) + AUTH_KEY_LEN];
    memcpy(combined, AUTH_PEPPER, sizeof(AUTH_PEPPER));
    memcpy(combined + sizeof(AUTH_PEPPER), installKey, AUTH_KEY_LEN);
    auth_sha256(combined, sizeof(combined), g_hmac_key);
    auth_zero_mem(installKey, sizeof(installKey));
    auth_zero_mem(combined, sizeof(combined));
    g_hmac_key_ready = true;
    return true;
}

static bool compute_account_hmac_locked(const char* profileId, const char* username, const char* xuid,
                                        int64_t expiresAt, const char* accessToken, const char* refreshToken,
                                        uint8_t outMac[32]) {
    char uuid32[33];
    if (!normalize_uuid32(profileId, uuid32)) return false;
    if (!auth_is_valid_username(username)) return false;
    if (!ensure_hmac_key_locked()) return false;

    const char* safeXuid = xuid ? xuid : "";
    const char* safeAccess = accessToken ? accessToken : "";
    const char* safeRefresh = refreshToken ? refreshToken : "";

    uint8_t accessDigest[32];
    uint8_t refreshDigest[32];
    char accessHex[65];
    char refreshHex[65];

    auth_sha256((const uint8_t*)safeAccess, strlen(safeAccess), accessDigest);
    auth_sha256((const uint8_t*)safeRefresh, strlen(safeRefresh), refreshDigest);
    auth_to_hex(accessDigest, 32, accessHex);
    auth_to_hex(refreshDigest, 32, refreshHex);

    size_t msgCap = 64 + strlen(username) + strlen(safeXuid) + 32 + 130;
    char* msg = (char*)malloc(msgCap);
    if (!msg) return false;

    int msgLen = snprintf(msg, msgCap, "libre-auth-v1|%s|%s|%s|%" PRId64 "|%s|%s",
                          uuid32, username, safeXuid, expiresAt, accessHex, refreshHex);
    bool ok = (msgLen > 0 && (size_t)msgLen < msgCap);
    if (ok) {
        auth_hmac_sha256(g_hmac_key, sizeof(g_hmac_key), (const uint8_t*)msg, (size_t)msgLen, outMac);
    }
    auth_zero_mem(msg, msgCap);
    free(msg);
    return ok;
}

static bool compute_ticket_digest(const char* username, const char* uuid, const char* accessToken, uint8_t out[32]) {
    char uuid32[33];
    if (!normalize_uuid32(uuid, uuid32) || !username || !accessToken) return false;

    size_t msgCap = 32 + strlen(username) + 34 + strlen(accessToken);
    char* msg = (char*)malloc(msgCap);
    if (!msg) return false;

    int msgLen = snprintf(msg, msgCap, "libre-ticket-v1|%s|%s|%s", username, uuid32, accessToken);
    bool ok = (msgLen > 0 && (size_t)msgLen < msgCap);
    if (ok) {
        auth_sha256((const uint8_t*)msg, (size_t)msgLen, out);
    }
    auth_zero_mem(msg, msgCap);
    free(msg);
    return ok;
}

static int64_t monotonic_sec(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (int64_t)ts.tv_sec;
}

// ------------------------------------------------------------------ JVM arg & launch checks

static bool is_allowed_agent_path(const char* path, const char* dataDir, const char* gameHome) {
    if (!path || path[0] == '\0') return false;
    if (strstr(path, "..") != NULL) return false;
    for (const char* p = path; *p; p++) {
        if (isspace((unsigned char)*p)) return false;
    }

    if (dataDir && dataDir[0] != '\0') {
        char forgeInstallerPath[AUTH_MAX_PATH + 48];
        int fiLen = snprintf(forgeInstallerPath, sizeof(forgeInstallerPath), "%s/forge_installer/forge_installer.jar", dataDir);
        if (fiLen > 0 && (size_t)fiLen < sizeof(forgeInstallerPath)) {
            if (strcmp(path, forgeInstallerPath) == 0) {
                return true;
            }
        }
        char forgeInstallerOfPath[AUTH_MAX_PATH + 52];
        int fioLen = snprintf(forgeInstallerOfPath, sizeof(forgeInstallerOfPath), "%s/forge_installer/forge_installer.jar=OF", dataDir);
        if (fioLen > 0 && (size_t)fioLen < sizeof(forgeInstallerOfPath)) {
            if (strcmp(path, forgeInstallerOfPath) == 0) {
                return true;
            }
        }
    }

    if (strchr(path, '=') != NULL) return false;

    size_t pathLen = strlen(path);

    const char* effectiveHome = (gameHome && gameHome[0] != '\0') ? gameHome : getenv("HOME");
    if (effectiveHome && effectiveHome[0] != '\0') {
        char prefix[AUTH_MAX_PATH + 32];
        int pLen = snprintf(prefix, sizeof(prefix), "%s/caciocavallo17/", effectiveHome);
        if (pLen > 0 && (size_t)pLen < sizeof(prefix)) {
            if (strncmp(path, prefix, (size_t)pLen) == 0 &&
                pathLen > (size_t)pLen + 4 &&
                strcmp(path + pathLen - 4, ".jar") == 0) {
                return true;
            }
        }
    }

    if (dataDir && dataDir[0] != '\0') {
        char patcherPath[AUTH_MAX_PATH + 48];
        int ppLen = snprintf(patcherPath, sizeof(patcherPath), "%s/libre-lib-patcher.jar", dataDir);
        if (ppLen > 0 && (size_t)ppLen < sizeof(patcherPath) && strcmp(path, patcherPath) == 0) {
            return true;
        }
    }

    return false;
}

bool auth_is_forbidden_jvm_arg(const char* arg, const char* dataDir, const char* gameHome) {
    if (!arg || arg[0] == '\0') return false;

    if (str_eq_ci_prefix(arg, "-agentlib:") || str_eq_ci_prefix(arg, "-agentpath:")) {
        return true;
    }
    if (str_eq_ci_prefix(arg, "-Dminecraft.api.") ||
        str_eq_ci_prefix(arg, "-Dyggdrasil.") ||
        str_eq_ci_prefix(arg, "-Dauthlibinjector.") ||
        str_eq_ci_prefix(arg, "-Dauthlib.")) {
        return true;
    }
    if (str_eq_ci_prefix(arg, "-javaagent:")) {
        const char* agentPath = arg + strlen("-javaagent:");
        return !is_allowed_agent_path(agentPath, dataDir, gameHome);
    }
    return false;
}

bool auth_check_vm_args(const heap_str_array* vmArgs, char* errBuf, size_t errBufSize) {
    if (!vmArgs || vmArgs->length < 0) {
        if (errBuf && errBufSize > 0) snprintf(errBuf, errBufSize, "Invalid JVM argument list");
        return false;
    }
    char dataDir[AUTH_MAX_PATH];
    char gameHome[AUTH_MAX_PATH];
    pthread_mutex_lock(&g_auth_mutex);
    strncpy(dataDir, g_data_dir, sizeof(dataDir));
    dataDir[sizeof(dataDir) - 1] = '\0';
    strncpy(gameHome, g_game_home, sizeof(gameHome));
    gameHome[sizeof(gameHome) - 1] = '\0';
    pthread_mutex_unlock(&g_auth_mutex);

    for (int32_t i = 0; i < vmArgs->length; i++) {
        const char* arg = vmArgs->strings[i];
        if (!arg) continue;
        if (auth_is_forbidden_jvm_arg(arg, dataDir, gameHome)) {
            LOGW("Blocked forbidden JVM arg: %.48s", arg);
            if (errBuf && errBufSize > 0) {
                snprintf(errBuf, errBufSize, "Forbidden JVM authentication/agent argument blocked");
            }
            return false;
        }
    }
    return true;
}

bool auth_is_minecraft_launch(const char* mainClass, const heap_str_array* appArgs) {
    if (mainClass) {
        static const char* const MC_TOKENS[] = {
            "net.minecraft", "net/minecraft", "KnotClient", "BootstrapLauncher",
            "LaunchWrapper", "org.quiltmc.loader", "modlauncher", "legacywrapper",
            "babric", "ornithe", "net.fabricmc.loader"
        };
        for (size_t i = 0; i < sizeof(MC_TOKENS) / sizeof(MC_TOKENS[0]); i++) {
            if (strstr(mainClass, MC_TOKENS[i]) != NULL) return true;
        }
    }
    if (appArgs && appArgs->length > 0) {
        for (int32_t i = 0; i < appArgs->length; i++) {
            const char* a = appArgs->strings[i];
            if (!a) continue;
            if (strcmp(a, "--accessToken") == 0 ||
                strcmp(a, "--username") == 0 ||
                strcmp(a, "--uuid") == 0 ||
                strcmp(a, "--userType") == 0) {
                return true;
            }
        }
    }
    return false;
}

static const char* find_app_arg(const heap_str_array* appArgs, const char* flag) {
    if (!appArgs || !flag) return NULL;
    size_t flagLen = strlen(flag);
    for (int32_t i = 0; i < appArgs->length; i++) {
        const char* a = appArgs->strings[i];
        if (!a) continue;
        if (strcmp(a, flag) == 0 && i + 1 < appArgs->length) {
            return appArgs->strings[i + 1];
        }
        if (strncmp(a, flag, flagLen) == 0 && a[flagLen] == '=') {
            return a + flagLen + 1;
        }
    }
    return NULL;
}

void auth_clear_launch_ticket(void) {
    pthread_mutex_lock(&g_auth_mutex);
    auth_zero_mem(g_launch_ticket, sizeof(g_launch_ticket));
    g_ticket_valid = false;
    g_ticket_mono_sec = 0;
    pthread_mutex_unlock(&g_auth_mutex);
}

bool auth_verify_launch_args(const heap_str_array* appArgs, char* errBuf, size_t errBufSize) {
    const char* username = find_app_arg(appArgs, "--username");
    const char* uuid = find_app_arg(appArgs, "--uuid");
    const char* accessToken = find_app_arg(appArgs, "--accessToken");
    const char* userType = find_app_arg(appArgs, "--userType");

    if (!auth_is_valid_username(username)) {
        if (errBuf && errBufSize > 0) snprintf(errBuf, errBufSize, "Invalid Minecraft username");
        return false;
    }
    if (!auth_is_valid_uuid(uuid)) {
        if (errBuf && errBufSize > 0) snprintf(errBuf, errBufSize, "Invalid Minecraft profile UUID");
        return false;
    }
    if (userType && !str_eq_ci(userType, "msa") && !str_eq_ci(userType, "mojang")) {
        if (errBuf && errBufSize > 0) snprintf(errBuf, errBufSize, "Unsupported account type");
        return false;
    }
    if (!auth_validate_mc_jwt(accessToken, true, (int64_t)time(NULL))) {
        if (errBuf && errBufSize > 0) snprintf(errBuf, errBufSize, "Valid non-expired Microsoft access token required");
        return false;
    }

    uint8_t digest[32];
    if (!compute_ticket_digest(username, uuid, accessToken, digest)) {
        if (errBuf && errBufSize > 0) snprintf(errBuf, errBufSize, "Launch ticket computation failed");
        return false;
    }

    pthread_mutex_lock(&g_auth_mutex);
    int64_t nowMono = monotonic_sec();
    bool valid = g_ticket_valid &&
                 nowMono >= g_ticket_mono_sec &&
                 (nowMono - g_ticket_mono_sec) <= AUTH_TICKET_TTL_SEC &&
                 auth_ct_eq(digest, g_launch_ticket, sizeof(digest));
    // Single-use ticket: consume immediately regardless of match.
    auth_zero_mem(g_launch_ticket, sizeof(g_launch_ticket));
    g_ticket_valid = false;
    g_ticket_mono_sec = 0;
    pthread_mutex_unlock(&g_auth_mutex);

    auth_zero_mem(digest, sizeof(digest));

    if (!valid) {
        if (errBuf && errBufSize > 0) snprintf(errBuf, errBufSize, "Missing or invalid native launch authorization");
        return false;
    }
    return true;
}

static bool seal_account_internal(const char* profileId, const char* username, const char* xuid,
                                  int64_t expiresAt, const char* accessToken, const char* refreshToken,
                                  char outHex[65]) {
    uint8_t mac[32];
    pthread_mutex_lock(&g_auth_mutex);
    bool ok = compute_account_hmac_locked(profileId, username, xuid, expiresAt, accessToken, refreshToken, mac);
    pthread_mutex_unlock(&g_auth_mutex);
    if (!ok) return false;
    auth_to_hex(mac, 32, outHex);
    auth_zero_mem(mac, sizeof(mac));
    return true;
}

static bool verify_account_internal(const char* profileId, const char* username, const char* xuid,
                                    int64_t expiresAt, const char* accessToken, const char* refreshToken,
                                    const char* integrityTag) {
    if (!integrityTag || strlen(integrityTag) != 64) return false;
    uint8_t expectedMac[32];
    pthread_mutex_lock(&g_auth_mutex);
    bool ok = compute_account_hmac_locked(profileId, username, xuid, expiresAt, accessToken, refreshToken, expectedMac);
    pthread_mutex_unlock(&g_auth_mutex);
    if (!ok) return false;

    char expectedHex[65];
    auth_to_hex(expectedMac, 32, expectedHex);
    auth_zero_mem(expectedMac, sizeof(expectedMac));
    bool match = auth_ct_eq((const uint8_t*)expectedHex, (const uint8_t*)integrityTag, 64);
    auth_zero_mem(expectedHex, sizeof(expectedHex));
    return match;
}

static bool authorize_launch_internal(const char* profileId, const char* username, const char* xuid,
                                      int64_t expiresAt, const char* accessToken, const char* refreshToken,
                                      const char* integrityTag, int64_t nowSec) {
    if (!auth_is_valid_username(username) || !auth_is_valid_uuid(profileId)) return false;
    if (!auth_validate_mc_jwt(accessToken, true, nowSec)) return false;
    if (!verify_account_internal(profileId, username, xuid, expiresAt, accessToken, refreshToken, integrityTag)) {
        return false;
    }

    uint8_t digest[32];
    if (!compute_ticket_digest(username, profileId, accessToken, digest)) return false;

    pthread_mutex_lock(&g_auth_mutex);
    memcpy(g_launch_ticket, digest, sizeof(digest));
    g_ticket_valid = true;
    g_ticket_mono_sec = monotonic_sec();
    pthread_mutex_unlock(&g_auth_mutex);

    auth_zero_mem(digest, sizeof(digest));
    return true;
}

// ------------------------------------------------------------------ Host test hooks / JNI

#ifdef AUTH_GUARD_HOST_TEST

void auth_guard_test_set_paths(const char* dataDir, const char* gameHome) {
    pthread_mutex_lock(&g_auth_mutex);
    strncpy(g_data_dir, dataDir ? dataDir : "", sizeof(g_data_dir) - 1);
    g_data_dir[sizeof(g_data_dir) - 1] = '\0';
    strncpy(g_game_home, gameHome ? gameHome : "", sizeof(g_game_home) - 1);
    g_game_home[sizeof(g_game_home) - 1] = '\0';
    g_hmac_key_ready = false;
    auth_zero_mem(g_hmac_key, sizeof(g_hmac_key));
    pthread_mutex_unlock(&g_auth_mutex);
}

bool auth_guard_test_seal(const char* profileId, const char* username, const char* xuid,
                          int64_t expiresAt, const char* accessToken, const char* refreshToken,
                          char outHex[65]) {
    return seal_account_internal(profileId, username, xuid, expiresAt, accessToken, refreshToken, outHex);
}

bool auth_guard_test_verify(const char* profileId, const char* username, const char* xuid,
                            int64_t expiresAt, const char* accessToken, const char* refreshToken,
                            const char* integrityTag) {
    return verify_account_internal(profileId, username, xuid, expiresAt, accessToken, refreshToken, integrityTag);
}

bool auth_guard_test_authorize(const char* profileId, const char* username, const char* xuid,
                               int64_t expiresAt, const char* accessToken, const char* refreshToken,
                               const char* integrityTag, int64_t nowSec) {
    return authorize_launch_internal(profileId, username, xuid, expiresAt, accessToken, refreshToken, integrityTag, nowSec);
}

#else

JNIEXPORT void JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeInit(JNIEnv* env, jclass clazz,
                                                           jstring dataDir, jstring gameHome) {
    (void)clazz;
    pthread_mutex_lock(&g_auth_mutex);
    if (dataDir) {
        const char* s = (*env)->GetStringUTFChars(env, dataDir, NULL);
        if (s) {
            if (strcmp(g_data_dir, s) != 0) {
                strncpy(g_data_dir, s, sizeof(g_data_dir) - 1);
                g_data_dir[sizeof(g_data_dir) - 1] = '\0';
                g_hmac_key_ready = false;
                auth_zero_mem(g_hmac_key, sizeof(g_hmac_key));
            }
            (*env)->ReleaseStringUTFChars(env, dataDir, s);
        }
    }
    if (gameHome) {
        const char* s = (*env)->GetStringUTFChars(env, gameHome, NULL);
        if (s) {
            strncpy(g_game_home, s, sizeof(g_game_home) - 1);
            g_game_home[sizeof(g_game_home) - 1] = '\0';
            (*env)->ReleaseStringUTFChars(env, gameHome, s);
        }
    }
    pthread_mutex_unlock(&g_auth_mutex);
}

JNIEXPORT jstring JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeSealAccount(JNIEnv* env, jclass clazz,
                                                                  jstring profileId, jstring username, jstring xuid,
                                                                  jlong expiresAt, jstring accessToken, jstring refreshToken) {
    (void)clazz;
    const char* pId = profileId ? (*env)->GetStringUTFChars(env, profileId, NULL) : NULL;
    const char* uName = username ? (*env)->GetStringUTFChars(env, username, NULL) : NULL;
    const char* xId = xuid ? (*env)->GetStringUTFChars(env, xuid, NULL) : NULL;
    const char* aTok = accessToken ? (*env)->GetStringUTFChars(env, accessToken, NULL) : NULL;
    const char* rTok = refreshToken ? (*env)->GetStringUTFChars(env, refreshToken, NULL) : NULL;

    char hex[65];
    bool ok = seal_account_internal(pId, uName, xId, (int64_t)expiresAt, aTok, rTok, hex);

    if (pId) (*env)->ReleaseStringUTFChars(env, profileId, pId);
    if (uName) (*env)->ReleaseStringUTFChars(env, username, uName);
    if (xId) (*env)->ReleaseStringUTFChars(env, xuid, xId);
    if (aTok) (*env)->ReleaseStringUTFChars(env, accessToken, aTok);
    if (rTok) (*env)->ReleaseStringUTFChars(env, refreshToken, rTok);

    return ok ? (*env)->NewStringUTF(env, hex) : NULL;
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeVerifyAccount(JNIEnv* env, jclass clazz,
                                                                    jstring profileId, jstring username, jstring xuid,
                                                                    jlong expiresAt, jstring accessToken, jstring refreshToken,
                                                                    jstring integrityTag) {
    (void)clazz;
    const char* pId = profileId ? (*env)->GetStringUTFChars(env, profileId, NULL) : NULL;
    const char* uName = username ? (*env)->GetStringUTFChars(env, username, NULL) : NULL;
    const char* xId = xuid ? (*env)->GetStringUTFChars(env, xuid, NULL) : NULL;
    const char* aTok = accessToken ? (*env)->GetStringUTFChars(env, accessToken, NULL) : NULL;
    const char* rTok = refreshToken ? (*env)->GetStringUTFChars(env, refreshToken, NULL) : NULL;
    const char* tag = integrityTag ? (*env)->GetStringUTFChars(env, integrityTag, NULL) : NULL;

    bool ok = verify_account_internal(pId, uName, xId, (int64_t)expiresAt, aTok, rTok, tag);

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
    if (!token) return JNI_FALSE;
    const char* tok = (*env)->GetStringUTFChars(env, token, NULL);
    bool ok = tok && auth_validate_mc_jwt(tok, checkExpiry == JNI_TRUE, (int64_t)time(NULL));
    if (tok) (*env)->ReleaseStringUTFChars(env, token, tok);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_libre_launcher_authenticator_AuthGuard_nativeAuthorizeLaunch(JNIEnv* env, jclass clazz,
                                                                      jstring profileId, jstring username, jstring xuid,
                                                                      jlong expiresAt, jstring accessToken, jstring refreshToken,
                                                                      jstring integrityTag) {
    (void)clazz;
    const char* pId = profileId ? (*env)->GetStringUTFChars(env, profileId, NULL) : NULL;
    const char* uName = username ? (*env)->GetStringUTFChars(env, username, NULL) : NULL;
    const char* xId = xuid ? (*env)->GetStringUTFChars(env, xuid, NULL) : NULL;
    const char* aTok = accessToken ? (*env)->GetStringUTFChars(env, accessToken, NULL) : NULL;
    const char* rTok = refreshToken ? (*env)->GetStringUTFChars(env, refreshToken, NULL) : NULL;
    const char* tag = integrityTag ? (*env)->GetStringUTFChars(env, integrityTag, NULL) : NULL;

    bool ok = authorize_launch_internal(pId, uName, xId, (int64_t)expiresAt, aTok, rTok, tag, (int64_t)time(NULL));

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
    if (!arg) return JNI_FALSE;
    const char* s = (*env)->GetStringUTFChars(env, arg, NULL);
    if (!s) return JNI_FALSE;

    char dataDir[AUTH_MAX_PATH];
    char gameHome[AUTH_MAX_PATH];
    pthread_mutex_lock(&g_auth_mutex);
    strncpy(dataDir, g_data_dir, sizeof(dataDir));
    dataDir[sizeof(dataDir) - 1] = '\0';
    strncpy(gameHome, g_game_home, sizeof(gameHome));
    gameHome[sizeof(gameHome) - 1] = '\0';
    pthread_mutex_unlock(&g_auth_mutex);

    bool forbidden = auth_is_forbidden_jvm_arg(s, dataDir, gameHome);
    (*env)->ReleaseStringUTFChars(env, arg, s);
    return forbidden ? JNI_TRUE : JNI_FALSE;
}

#endif
