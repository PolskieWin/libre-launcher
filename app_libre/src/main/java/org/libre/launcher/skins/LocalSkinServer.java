package org.libre.launcher.skins;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.libre.launcher.authenticator.accounts.Account;

/**
 * Disabled stub: pure Microsoft authentication is required.
 */
public final class LocalSkinServer {
    private static final String TAG = "LocalSkinServer";

    private LocalSkinServer() {}

    @Nullable
    public static synchronized String prepare(@NonNull Account account) {
        Log.w(TAG, "Local skin server is disabled: pure Microsoft authentication required.");
        return null;
    }
}
