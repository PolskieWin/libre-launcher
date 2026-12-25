package org.libre.launcher.authenticator;

import androidx.annotation.NonNull;

import org.libre.launcher.authenticator.listener.LoginListener;
import org.libre.launcher.authenticator.accounts.Account;

public interface BackgroundLogin {
    void createAccount(@NonNull LoginListener loginListener, String code);
    void refreshAccount(@NonNull LoginListener loginListener, Account account);
    interface Creator {
        BackgroundLogin create();
    }
}
