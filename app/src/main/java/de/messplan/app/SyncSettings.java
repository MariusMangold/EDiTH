package de.messplan.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.NetworkSecurityPolicy;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** Where plans are synced, and which server version the plan on this device is based on. */
final class SyncSettings {
    static final int MAX_DEVICE_LENGTH = 40;

    /** Used unless another server is entered in Settings. See server/README.md for running one. */
    static final String DEFAULT_SERVER = "https://edithserver.pythonanywhere.com";
    /** The access code for the default server, or empty if this build has none. */
    static final String DEFAULT_CODE = BuildConfig.SYNC_CODE;

    private static final String PREFS_NAME = "sync_settings";
    private static final String KEY_SERVER = "server";
    private static final String KEY_CODE = "code";
    private static final String KEY_DEVICE = "device";
    private static final String KEY_VERSION = "version";
    private static final String KEY_SYNCED_AT = "synced_at";

    final String server;
    final String code;
    final String device;
    /** The version last uploaded or downloaded here, or 0. */
    final int version;
    /** When that version was uploaded, or 0. */
    final long syncedAt;

    private SyncSettings(SharedPreferences preferences) {
        server = preferences.getString(KEY_SERVER, DEFAULT_SERVER);
        code = preferences.getString(KEY_CODE, defaultCode(server));
        device = preferences.getString(KEY_DEVICE, "");
        version = preferences.getInt(KEY_VERSION, 0);
        syncedAt = preferences.getLong(KEY_SYNCED_AT, 0L);
    }

    static SyncSettings load(Context context) {
        return new SyncSettings(preferences(context));
    }

    boolean isConfigured() {
        return !code.isEmpty();
    }

    /** The name others see for uploads from this device. */
    String deviceLabel() {
        return device.isEmpty() ? Build.MODEL : device;
    }

    /** Expects a server and code that {@link #normalizeServer} and {@link #normalizeCode} returned. */
    static void save(Context context, String server, String code, String device) {
        SyncSettings current = load(context);
        SharedPreferences.Editor editor = preferences(context).edit()
                .putString(KEY_DEVICE, device.trim());
        // Defaults are not stored, so that they follow a later EDiTH version that changes them.
        putUnlessDefault(editor, KEY_SERVER, server, DEFAULT_SERVER);
        putUnlessDefault(editor, KEY_CODE, code, defaultCode(server));
        if (!current.server.equals(server) || !current.code.equals(code)) {
            editor.remove(KEY_VERSION).remove(KEY_SYNCED_AT);
        }
        editor.apply();
    }

    /** The code to use on this server if none is entered, or empty. */
    static String defaultCode(String server) {
        return server.equals(DEFAULT_SERVER) ? DEFAULT_CODE : "";
    }

    private static void putUnlessDefault(SharedPreferences.Editor editor, String key, String value,
                                         String defaultValue) {
        if (value.equals(defaultValue)) {
            editor.remove(key);
        } else {
            editor.putString(key, value);
        }
    }

    /** Remembers the synced version, unless the settings now point to another plan. */
    void saveVersion(Context context, SyncClient.RemotePlan synced) {
        SyncSettings current = load(context);
        if (current.server.equals(server) && current.code.equals(code)) {
            preferences(context).edit()
                    .putInt(KEY_VERSION, synced.version)
                    .putLong(KEY_SYNCED_AT, synced.uploadedAt)
                    .apply();
        }
    }

    /** Returns the address as https://host[/path], the default server if empty, or null if it cannot be used. */
    static String normalizeServer(String input) {
        String address = input.trim();
        if (address.isEmpty()) {
            return DEFAULT_SERVER;
        }
        if (!address.contains("://")) {
            address = "https://" + address;
        }
        while (address.endsWith("/")) {
            address = address.substring(0, address.length() - 1);
        }
        try {
            URI uri = new URI(address);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            // Release builds do not permit unencrypted traffic. Debug builds do, to test a local server.
            boolean usable = scheme.equals("https") || (scheme.equals("http")
                    && NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted());
            if (!usable || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null) {
                return null;
            }
            return address;
        } catch (URISyntaxException exception) {
            return null;
        }
    }

    /** Codes are letters and digits. Case, spaces and dashes do not matter, on the server either. */
    static String normalizeCode(String input) {
        return input.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
