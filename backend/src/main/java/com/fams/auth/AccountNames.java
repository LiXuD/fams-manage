package com.fams.auth;

import java.text.Normalizer;
import java.util.Locale;

/** Account creation and lookup must use the same persisted identity. */
final class AccountNames {
    private AccountNames() { }

    static String normalizeUsername(String username) {
        return username == null ? "" : Normalizer.normalize(username.strip(), Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
    }
}
