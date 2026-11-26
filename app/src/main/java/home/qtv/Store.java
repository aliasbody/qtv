package home.qtv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Everything the user sets up: servers, profiles, favourites and options, kept in the app's private
 * SharedPreferences ("qtv"). Lists are stored as small JSON arrays.
 *
 * <p>Profile passwords are stored encrypted with a key in the Android Keystore ({@link Secret}). A password saved in
 * plain text by an older version is read as it is and saved again encrypted the first time the profiles are read.
 */
final class Store {
    /** A server from the list in Settings: a name the user chose and the base address. */
    static final class Server {
        String name, url;
        Server(String name, String url) { this.name = name; this.url = url; }
    }

    /** An account on a server. server holds the address (not the server's name), so renaming a server is harmless. */
    static final class Profile {
        String id, name, server, user, pass;
        Profile(String id, String name, String server, String user, String pass) {
            this.id = id; this.name = name; this.server = server; this.user = user; this.pass = pass;
        }
    }

    private final SharedPreferences prefs;
    private final File filesDir;

    Store(Context ctx) {
        prefs = ctx.getSharedPreferences("qtv", Context.MODE_PRIVATE);
        filesDir = ctx.getFilesDir();
    }

    // ======================================================================== servers

    List<Server> servers() {
        List<Server> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs.getString("servers", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Server(o.optString("name"), o.optString("url")));
            }
        } catch (JSONException ignored) {
            // Unreadable (never written by this app): start from an empty list.
        }
        return out;
    }

    void saveServers(List<Server> list) {
        JSONArray a = new JSONArray();
        try {
            for (Server s : list) a.put(new JSONObject().put("name", s.name).put("url", s.url));
        } catch (JSONException e) { throw new IllegalStateException(e); }
        prefs.edit().putString("servers", a.toString()).apply();
    }

    // ======================================================================== profiles

    List<Profile> profiles() {
        List<Profile> out = new ArrayList<>();
        boolean plain = false;
        try {
            JSONArray a = new JSONArray(prefs.getString("profiles", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String stored = o.optString("pass");
                if (!stored.isEmpty() && !Secret.isEncrypted(stored)) plain = true;
                out.add(new Profile(o.optString("id"), o.optString("name"), o.optString("server"),
                        o.optString("user"), Secret.decrypt(stored)));
            }
        } catch (JSONException ignored) {
            // As for servers().
        }
        // Passwords from an older version, still in plain text: save them again, encrypted.
        if (plain) saveProfiles(out);
        return out;
    }

    void saveProfiles(List<Profile> list) {
        JSONArray a = new JSONArray();
        try {
            for (Profile p : list) {
                String pass = Secret.encrypt(p.pass);
                a.put(new JSONObject().put("id", p.id).put("name", p.name).put("server", p.server)
                        .put("user", p.user).put("pass", pass != null ? pass : p.pass));   // null: Keystore unusable
            }
        } catch (JSONException e) { throw new IllegalStateException(e); }
        prefs.edit().putString("profiles", a.toString()).apply();
    }

    /** A short random id; it names the profile's cache folder and its favourites. */
    static String newId() { return UUID.randomUUID().toString().substring(0, 8); }

    /** The profile in use: the one chosen in Settings, else the first, else null. */
    Profile active() {
        List<Profile> all = profiles();
        String id = prefs.getString("active", "");
        for (Profile p : all) if (p.id.equals(id)) return p;
        return all.isEmpty() ? null : all.get(0);
    }

    void setActive(String id) { prefs.edit().putString("active", id).apply(); }

    /** Each profile keeps its own cached lists, so switching profiles never shows another account's channels. */
    File cacheDir(Profile p) {
        File d = new File(filesDir, "cache/" + p.id);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    // ======================================================================== favourites

    /**
     * The favourites of one section of one profile, as keys: "cat:<category id>" for a category,
     * "ch:<item id>" for a channel, film or series. Returns a copy the caller may change and save back.
     */
    Set<String> favourites(Profile p, int kind) {
        return new HashSet<>(prefs.getStringSet("fav_" + p.id + "_" + kind, new HashSet<>()));
    }

    void saveFavourites(Profile p, int kind, Set<String> favs) {
        prefs.edit().putStringSet("fav_" + p.id + "_" + kind, new HashSet<>(favs)).apply();
    }

    // ======================================================================== options

    /** Live channel format: "ts" (the default; starts faster) or "m3u8" (HLS). The player tries the other if one fails. */
    String liveFormat() { return prefs.getString("live_format", "ts"); }
    void setLiveFormat(String f) { prefs.edit().putString("live_format", f).apply(); }

    /** The User-Agent sent to the panel and the streams; login() may change it to one the panel accepts. */
    String userAgent() { return prefs.getString("ua", Xtream.DEFAULT_UA); }
    void setUserAgent(String ua) {
        prefs.edit().putString("ua", ua == null || ua.trim().isEmpty() ? Xtream.DEFAULT_UA : ua.trim()).apply();
    }
}
