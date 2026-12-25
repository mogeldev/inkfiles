package com.dsh.inkfiles.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Persists saved connections - WebDAV collections and SMB shares alike - in shared preferences.
 *
 * <p>The password is stored as given; both protocols usually need it in the clear to build the
 * digest, the basic header or the NTLM response, and on API 19 there is no keystore-backed
 * encryption available to a plain app.</p>
 */
public class ServerStore {

    private static final String PREFS = "inkfiles";
    private static final String KEY_SERVERS = "servers";
    private static final String KEY_NEXT_ID = "next_server_id";

    private final SharedPreferences prefs;

    public ServerStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public SharedPreferences raw() {
        return prefs;
    }

    public List<ServerConfig> load() {
        List<ServerConfig> out = new ArrayList<>();
        String json = prefs.getString(KEY_SERVERS, null);
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) {
                    continue;
                }
                ServerConfig config = new ServerConfig();
                config.id = object.optLong("id", i + 1);
                config.name = object.optString("name", "");
                config.type = object.optString("type", ServerConfig.TYPE_WEBDAV);
                config.url = object.optString("url", "");
                config.host = object.optString("host", "");
                config.port = object.optInt("port", 0);
                config.share = object.optString("share", "");
                config.domain = object.optString("domain", "");
                config.dialect = object.optString("dialect", "");
                config.username = object.optString("username", "");
                config.password = object.optString("password", "");
                config.anonymous = object.optBoolean("anonymous", false);
                config.allowSelfSigned = object.optBoolean("allowSelfSigned", false);
                config.readOnly = object.optBoolean("readOnly", false);
                config.legacyTls = object.optBoolean("legacyTls", false);
                if (config.isValid()) {
                    out.add(config);
                }
            }
        } catch (JSONException e) {
            // A corrupt blob should not brick the app; start from an empty list.
        }
        return out;
    }

    public void save(List<ServerConfig> servers) {
        JSONArray array = new JSONArray();
        long maxId = 0;
        for (ServerConfig config : servers) {
            if (config.id <= 0) {
                config.id = nextId();
            }
            maxId = Math.max(maxId, config.id);
            JSONObject object = new JSONObject();
            try {
                object.put("id", config.id);
                object.put("name", config.name == null ? "" : config.name);
                object.put("type", config.type == null ? ServerConfig.TYPE_WEBDAV : config.type);
                object.put("url", config.url == null ? "" : config.url);
                object.put("host", config.host == null ? "" : config.host);
                object.put("port", config.port);
                object.put("share", config.share == null ? "" : config.share);
                object.put("domain", config.domain == null ? "" : config.domain);
                object.put("dialect", config.dialect == null ? "" : config.dialect);
                object.put("username", config.username == null ? "" : config.username);
                object.put("password", config.password == null ? "" : config.password);
                object.put("anonymous", config.anonymous);
                object.put("allowSelfSigned", config.allowSelfSigned);
                object.put("readOnly", config.readOnly);
                object.put("legacyTls", config.legacyTls);
            } catch (JSONException ignored) {
                continue;
            }
            array.put(object);
        }
        prefs.edit()
                .putString(KEY_SERVERS, array.toString())
                .putLong(KEY_NEXT_ID, maxId + 1)
                .apply();
    }

    public ServerConfig add(ServerConfig config) {
        List<ServerConfig> servers = load();
        config.id = nextId();
        servers.add(config);
        save(servers);
        return config;
    }

    public void update(ServerConfig config) {
        List<ServerConfig> servers = load();
        for (int i = 0; i < servers.size(); i++) {
            if (servers.get(i).id == config.id) {
                servers.set(i, config);
                save(servers);
                return;
            }
        }
        servers.add(config);
        save(servers);
    }

    public void delete(long id) {
        List<ServerConfig> servers = load();
        for (int i = servers.size() - 1; i >= 0; i--) {
            if (servers.get(i).id == id) {
                servers.remove(i);
            }
        }
        save(servers);
    }

    public ServerConfig find(long id) {
        for (ServerConfig config : load()) {
            if (config.id == id) {
                return config;
            }
        }
        return null;
    }

    private long nextId() {
        long id = prefs.getLong(KEY_NEXT_ID, 1L);
        prefs.edit().putLong(KEY_NEXT_ID, id + 1).apply();
        return id;
    }

    // ---- simple view preferences -------------------------------------------

    public boolean showHidden() {
        return prefs.getBoolean("showHidden", false);
    }

    public void setShowHidden(boolean value) {
        prefs.edit().putBoolean("showHidden", value).apply();
    }

    public String sortMode() {
        return prefs.getString("sortMode", "name");
    }

    public void setSortMode(String mode) {
        prefs.edit().putString("sortMode", mode).apply();
    }

    public boolean sortAscending() {
        return prefs.getBoolean("sortAscending", true);
    }

    public void setSortAscending(boolean value) {
        prefs.edit().putBoolean("sortAscending", value).apply();
    }

    /** "list" or "grid": the shape a folder listing is drawn in, remembered across launches. */
    public String viewMode() {
        return prefs.getString("viewMode", "list");
    }

    public void setViewMode(String mode) {
        prefs.edit().putString("viewMode", mode == null ? "list" : mode).apply();
    }

    public boolean trustAllCertificates() {
        return prefs.getBoolean("trustAllServers", false);
    }

    public void setTrustAllCertificates(boolean value) {
        prefs.edit().putBoolean("trustAllServers", value).apply();
    }

    /**
     * Whether opening a folder should repaint the whole panel. Defaults to on for an e-paper
     * screen, where the repaint is what clears the previous page's ghost, and off elsewhere.
     */
    public boolean einkFlash() {
        return prefs.getBoolean("einkFlash", com.dsh.inkfiles.android.EinkRefresh.isEinkDevice());
    }

    public void setEinkFlash(boolean value) {
        prefs.edit().putBoolean("einkFlash", value).apply();
    }

    public String lastServerUrl() {
        return prefs.getString("lastServerUrl", "");
    }

    public void setLastServerUrl(String url) {
        prefs.edit().putString("lastServerUrl", url == null ? "" : url).apply();
    }

    public String lastLocalPath() {
        return prefs.getString("lastLocalPath", "/");
    }

    public void setLastLocalPath(String path) {
        prefs.edit().putString("lastLocalPath", path == null ? "/" : path).apply();
    }
}
