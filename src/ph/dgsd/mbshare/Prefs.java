package ph.dgsd.mbshare;

import android.content.Context;
import android.content.SharedPreferences;

// Persistent configuration values are stored in the application's
// private SharedPreferences, readable only by this package's UID. The stored
// uploader password is held in plain text; this is acceptable for my personal
// use, but is far from idea.
final class Prefs {
    private static final String FILE = "mbshare_prefs";

    static final String KEY_BASE = "base_url";
    static final String KEY_PASSWORD = "uploader_password";
    static final String KEY_EXPIRATION = "expiration";
    static final String KEY_PRIVACY = "privacy";

    static final String DEFAULT_BASE = "<YOUR PUBLIC URL HERE, NO TRAILING SLASH>";
    static final String DEFAULT_EXPIRATION = "1week";
    static final String DEFAULT_PRIVACY = "public";

    private final SharedPreferences sp;

    Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    String baseUrl() {
        String v = sp.getString(KEY_BASE, DEFAULT_BASE).trim();
        // A trailing slash would yield a double slash once a path is appended.
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    String password() { return sp.getString(KEY_PASSWORD, ""); }

    String expiration() { return sp.getString(KEY_EXPIRATION, DEFAULT_EXPIRATION); }

    String privacy() { return sp.getString(KEY_PRIVACY, DEFAULT_PRIVACY); }

    void save(String base, String password, String expiration, String privacy) {
        sp.edit()
          .putString(KEY_BASE, base)
          .putString(KEY_PASSWORD, password)
          .putString(KEY_EXPIRATION, expiration)
          .putString(KEY_PRIVACY, privacy)
          .apply();
    }
}
