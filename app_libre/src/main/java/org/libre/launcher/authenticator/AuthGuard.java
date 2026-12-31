package org.libre.launcher.authenticator;

import androidx.annotation.Nullable;

import org.libre.launcher.Tools;
import org.libre.launcher.authenticator.accounts.Account;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Rust-backed fail-closed authentication guard (liblibre_controls.so + libmojort.so).
 * Enforces official Microsoft OAuth JWT structure, per-install HMAC-SHA256 account sealing,
 * and keyed single-use launch authorization tickets verified via an anti-stub handshake
 * inside libmojort.so before JVM creation.
 */
public final class AuthGuard {
    private static final boolean sNativeLoaded;
    private static volatile boolean sInitialized;

    static {
        boolean loaded;
        try {
            System.loadLibrary("libre_controls");
            System.loadLibrary("mojort");
            loaded = true;
        } catch (Throwable t) {
            loaded = false;
        }
        sNativeLoaded = loaded;
    }

    private AuthGuard() {}

    public static void ensureInitialized() {
        if (!sNativeLoaded) return;
        String dataDir = Tools.DIR_DATA;
        String gameHome = Tools.DIR_GAME_HOME;
        if (dataDir == null || dataDir.isEmpty()) return;
        try {
            nativeInit(dataDir, gameHome != null ? gameHome : "");
            sInitialized = true;
        } catch (Throwable ignored) {
            sInitialized = false;
        }
    }

    @Nullable
    public static String sealAccount(@Nullable Account account) {
        if (!sNativeLoaded || account == null) return null;
        ensureInitialized();
        if (!sInitialized) return null;
        try {
            return nativeSealAccount(
                    account.profileId,
                    account.username,
                    account.xuid,
                    account.expiresAt,
                    account.accessToken,
                    account.refreshToken
            );
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean verifyAccount(@Nullable Account account) {
        if (!sNativeLoaded || account == null || account.integrityTag == null || account.integrityTag.length() != 64) {
            return false;
        }
        ensureInitialized();
        if (!sInitialized) return false;
        try {
            return nativeVerifyAccount(
                    account.profileId,
                    account.username,
                    account.xuid,
                    account.expiresAt,
                    account.accessToken,
                    account.refreshToken,
                    account.integrityTag
            );
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean validateJwt(@Nullable String token, boolean checkExpiry) {
        if (!sNativeLoaded || token == null || token.isEmpty()) return false;
        try {
            return nativeValidateJwt(token, checkExpiry);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean authorizeLaunch(@Nullable Account account) {
        if (!sNativeLoaded || account == null) return false;
        ensureInitialized();
        if (!sInitialized) return false;
        try {
            return nativeAuthorizeLaunch(
                    account.profileId,
                    account.username,
                    account.xuid,
                    account.expiresAt,
                    account.accessToken,
                    account.refreshToken,
                    account.integrityTag
            );
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isJvmArgForbidden(@Nullable String arg) {
        if (!sNativeLoaded || arg == null || arg.isEmpty()) return true;
        ensureInitialized();
        try {
            return nativeIsJvmArgForbidden(arg);
        } catch (Throwable t) {
            return true;
        }
    }

    public static boolean isValidUsername(@Nullable String name) {
        if (name == null) return false;
        int len = name.length();
        if (len < 3 || len > 16) return false;
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_';
            if (!ok) return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return !"steve".equals(lower)
                && !"alex".equals(lower)
                && !"player".equals(lower)
                && !"demo.player".equals(lower)
                && !"cracked".equals(lower)
                && !"offline".equals(lower)
                && !"null".equals(lower);
    }

    public static boolean isValidUuid(@Nullable String uuid) {
        if (uuid == null) return false;
        int len = uuid.length();
        boolean allZero = true;
        int hexCount = 0;
        if (len == 32) {
            for (int i = 0; i < 32; i++) {
                char c = uuid.charAt(i);
                if (!isHex(c)) return false;
                if (c != '0') allZero = false;
                hexCount++;
            }
        } else if (len == 36) {
            for (int i = 0; i < 36; i++) {
                char c = uuid.charAt(i);
                if (i == 8 || i == 13 || i == 18 || i == 23) {
                    if (c != '-') return false;
                    continue;
                }
                if (!isHex(c)) return false;
                if (c != '0') allZero = false;
                hexCount++;
            }
        } else {
            return false;
        }
        return hexCount == 32 && !allZero;
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean hasValidRefreshToken(@Nullable Account acc) {
        return acc != null
                && acc.refreshToken != null
                && !acc.refreshToken.equals("0")
                && acc.refreshToken.trim().length() >= 40;
    }

    public static boolean isAccountValid(@Nullable Account acc) {
        if (acc == null || acc.authType != AuthType.MICROSOFT || !acc.isMicrosoft) {
            return false;
        }
        if (!isValidUsername(acc.username) || !isValidUuid(acc.profileId)) {
            return false;
        }
        if (acc.integrityTag != null && !acc.integrityTag.isEmpty()) {
            return verifyAccount(acc) && (validateJwt(acc.accessToken, false) || hasValidRefreshToken(acc));
        }
        // Seamless upgrade path for pre-hardening accounts: require real MC JWT or MS refresh token.
        return validateJwt(acc.accessToken, false) || hasValidRefreshToken(acc);
    }

    public static List<String> redactLaunchArgsForLog(@Nullable List<String> args) {
        List<String> out = new ArrayList<>(args != null ? args.size() : 0);
        if (args == null) return out;
        boolean redactNext = false;
        for (String arg : args) {
            if (redactNext) {
                out.add("[REDACTED]");
                redactNext = false;
                continue;
            }
            if ("--accessToken".equals(arg) || "--session".equals(arg)) {
                out.add(arg);
                redactNext = true;
            } else if (arg != null && (arg.startsWith("--accessToken=") || arg.startsWith("--session="))) {
                int eq = arg.indexOf('=');
                out.add(arg.substring(0, eq + 1) + "[REDACTED]");
            } else {
                out.add(arg);
            }
        }
        return out;
    }

    private static native void nativeInit(String dataDir, String gameHome);
    private static native String nativeSealAccount(String profileId, String username, String xuid,
                                                   long expiresAt, String accessToken, String refreshToken);
    private static native boolean nativeVerifyAccount(String profileId, String username, String xuid,
                                                      long expiresAt, String accessToken, String refreshToken,
                                                      String integrityTag);
    private static native boolean nativeValidateJwt(String token, boolean checkExpiry);
    private static native boolean nativeAuthorizeLaunch(String profileId, String username, String xuid,
                                                        long expiresAt, String accessToken, String refreshToken,
                                                        String integrityTag);
    private static native boolean nativeIsJvmArgForbidden(String arg);
}
