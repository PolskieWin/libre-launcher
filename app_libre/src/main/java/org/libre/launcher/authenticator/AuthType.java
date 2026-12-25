package org.libre.launcher.authenticator;

import com.google.gson.annotations.SerializedName;

import org.libre.launcher.authenticator.impl.MicrosoftBackgroundLogin;

import org.libre.launcher.R;

public enum AuthType {
    @SerializedName("microsoft")
    MICROSOFT(
            MicrosoftBackgroundLogin.CREATOR,
            R.drawable.ic_auth_ms,
            "https://mineskin.eu/skin/%s" // Switched from mc-heads.net cause blocked in Russia
    );

    private final BackgroundLogin.Creator mCreator;
    public final int iconResource;
    public final String skinUrl;

    AuthType(BackgroundLogin.Creator creator, int iconResource, String skinUrl) {
        this.mCreator = creator;
        this.iconResource = iconResource;
        this.skinUrl = skinUrl;
    }

    public boolean requiresLogin() {
        return mCreator != null;
    }

    public BackgroundLogin createAuth() {
        if(mCreator == null) throw new RuntimeException("This account does not support login");
        return mCreator.create();
    }
}
