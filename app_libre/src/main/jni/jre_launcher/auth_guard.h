#ifndef LIBRE_AUTH_GUARD_H
#define LIBRE_AUTH_GUARD_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef AUTH_GUARD_HOST_TEST
typedef struct {
    int32_t length;
    const char* strings[0];
} heap_str_array;
#else
#include "../utils.h"
#endif

#ifdef __cplusplus
extern "C" {
#endif

bool auth_check_vm_args(const heap_str_array* vmArgs, char* errBuf, size_t errBufSize);
bool auth_is_minecraft_launch(const char* mainClass, const heap_str_array* appArgs);
bool auth_verify_launch_args(const heap_str_array* appArgs, char* errBuf, size_t errBufSize);

void auth_sha256(const uint8_t* data, size_t len, uint8_t out[32]);
void auth_hmac_sha256(const uint8_t* key, size_t keyLen, const uint8_t* msg, size_t msgLen, uint8_t out[32]);
bool auth_validate_mc_jwt(const char* token, bool checkExpiry, int64_t nowSec);
bool auth_is_valid_username(const char* name);
bool auth_is_valid_uuid(const char* uuid);
bool auth_is_forbidden_jvm_arg(const char* arg, const char* dataDir, const char* gameHome);

#ifdef AUTH_GUARD_HOST_TEST
void auth_guard_test_set_paths(const char* dataDir, const char* gameHome);
bool auth_guard_test_seal(const char* profileId, const char* username, const char* xuid,
                          int64_t expiresAt, const char* accessToken, const char* refreshToken,
                          char outHex[65]);
bool auth_guard_test_verify(const char* profileId, const char* username, const char* xuid,
                            int64_t expiresAt, const char* accessToken, const char* refreshToken,
                            const char* integrityTag);
bool auth_guard_test_authorize(const char* profileId, const char* username, const char* xuid,
                               int64_t expiresAt, const char* accessToken, const char* refreshToken,
                               const char* integrityTag, int64_t nowSec);
#endif

#ifdef __cplusplus
}
#endif

#endif // LIBRE_AUTH_GUARD_H
