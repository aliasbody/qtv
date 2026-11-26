package home.qtv;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * The Xtream Codes "player API", which IPTV panels (XUI, Xtream UI…) expose at {@code <server>/player_api.php}.
 *
 * <p>Everything an Xtream client needs lives here: building the API and stream addresses, downloading the lists into
 * the cache, logging in, and reading the JSON the panels send. The class uses no Android APIs, so all of it is covered
 * by plain JVM unit tests (XtreamTest). Errors are thrown as the exception types at the bottom of this file; turning
 * them into text for the user, in the user's language, is {@link Errors}'s job.
 *
 * <p>The API in short (all GET, the login in the query string):
 * <pre>
 *   player_api.php?username=U&amp;password=P                          the account (user_info, server_info)
 *   …&amp;action=get_live_categories | get_live_streams                  live TV
 *   …&amp;action=get_vod_categories  | get_vod_streams                   films ("VOD")
 *   …&amp;action=get_series_categories | get_series | get_series_info  series
 *   /live/U/P/&lt;stream_id&gt;.ts|m3u8   /movie/U/P/&lt;id&gt;.&lt;ext&gt;   /series/U/P/&lt;episode id&gt;.&lt;ext&gt;
 * </pre>
 */
final class Xtream {
    private Xtream() {}

    /** The three sections of a panel. Used as list indexes and in cache file names, so keep the values. */
    static final int LIVE = 0, MOVIES = 1, SERIES = 2;

    /*
     * Client identity. Many panels drop connections from clients they do not recognise; OkHttp's default agent (what
     * most Android IPTV apps send) is the one they all accept. AGENTS are tried in turn by login() when a panel refuses.
     */
    static final String DEFAULT_UA = "okhttp/4.12.0";
    static final String[] AGENTS = {
            DEFAULT_UA,
            "Mozilla/5.0 (Linux; Android 11; Tablet) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Dalvik/2.1.0 (Linux; U; Android 11)",
            "IPTVSmartersPlayer",
    };

    // ======================================================================== data

    /** A category of one section ("EN | News", "EN | Action"…). */
    static final class Category {
        final String id, name;
        Category(String id, String name) { this.id = id; this.name = name; }
    }

    /** A channel, a film or a series. id is the stream_id (live, films) or the series_id (series). */
    static final class Item {
        final String id, name, icon, categoryId, ext;
        final int num;   // the panel's channel number, 0 if none
        Item(String id, String name, String icon, String categoryId, String ext, int num) {
            this.id = id; this.name = name; this.icon = icon; this.categoryId = categoryId; this.ext = ext; this.num = num;
        }
    }

    /** One episode of a series. plot is read for a future details screen; nothing shows it yet. */
    static final class Episode {
        final String id, title, ext, plot;
        final int season, number;
        Episode(String id, String title, String ext, int season, int number, String plot) {
            this.id = id; this.title = title; this.ext = ext; this.season = season; this.number = number; this.plot = plot;
        }
    }

    /** The account part of the login answer (user_info). */
    static final class Account {
        boolean auth;          // false: wrong username or password
        String status = "";    // "Active", "Expired", "Banned"…
        long expires;          // seconds since 1970, 0 = never / unknown
        int maxConnections, activeConnections;
        String agent = "";     // the User-Agent this panel answered (see login())
        final List<String> formats = new ArrayList<>();   // live formats allowed: "ts", "m3u8"
    }

    // ======================================================================== addresses

    /**
     * The server's base address, from whatever the user typed or pasted: "example.com:8080/",
     * "http://example.com:8080/player_api.php?username=…" and "…/get.php?…" (an M3U link) all become
     * "http://example.com:8080". Empty input gives "".
     */
    static String base(String server) {
        String s = server == null ? "" : server.trim();
        if (s.isEmpty()) return "";
        if (!s.matches("(?i)^https?://.*")) s = "http://" + s;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        for (String tail : new String[]{"/player_api.php", "/get.php", "/panel_api.php", "/xmltv.php", "/c/"}) {
            int i = s.toLowerCase(Locale.ROOT).indexOf(tail);
            if (i > 8) s = s.substring(0, i);   // past "https://", so a host can never be cut
        }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** URL-encodes a username or password; spaces as %20, which panels accept in both query and path. */
    static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);   // UTF-8 always exists
        }
    }

    /** player_api.php with the login and, unless null, an action (which may carry its own "&key=value"). */
    static String api(String server, String user, String pass, String action) {
        return base(server) + "/player_api.php?username=" + enc(user) + "&password=" + enc(pass)
                + (action == null ? "" : "&action=" + action);
    }

    static String categoriesAction(int kind) {
        return kind == LIVE ? "get_live_categories" : kind == MOVIES ? "get_vod_categories" : "get_series_categories";
    }

    static String itemsAction(int kind) {
        return kind == LIVE ? "get_live_streams" : kind == MOVIES ? "get_vod_streams" : "get_series";
    }

    /**
     * The address a player opens: LIVE /live/u/p/id.ts|m3u8, MOVIES /movie/u/p/id.ext, SERIES (an episode id)
     * /series/u/p/id.ext. Without an extension, live falls back to ts and the others to mp4.
     */
    static String streamUrl(String server, String user, String pass, int kind, String id, String ext) {
        String path = kind == LIVE ? "/live/" : kind == MOVIES ? "/movie/" : "/series/";
        String e = ext == null || ext.isEmpty() ? (kind == LIVE ? "ts" : "mp4") : ext;
        return base(server) + path + enc(user) + "/" + enc(pass) + "/" + id + "." + e;
    }

    // ======================================================================== network

    /**
     * Downloads a list into dest. It is written to "dest.part" first and renamed only when complete, so a failed
     * refresh leaves the previous cache in place. A connection the panel drops is retried once on a new one.
     */
    static void download(String url, File dest, String userAgent) throws IOException {
        try {
            downloadOnce(url, dest, userAgent);
        } catch (java.io.EOFException | java.net.SocketException e) {
            downloadOnce(url, dest, userAgent);
        } catch (IOException e) {
            // Android's HTTP stack reports a socket the server closed without answering this way.
            if (!String.valueOf(e.getMessage()).contains("unexpected end of stream")) throw e;
            downloadOnce(url, dest, userAgent);
        }
    }

    private static void downloadOnce(String url, File dest, String userAgent) throws IOException {
        HttpURLConnection c = open(url, userAgent, 15000, 60000);
        try {
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new HttpStatus(code);
            File tmp = new File(dest.getPath() + ".part");
            try (InputStream in = body(c); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                boolean first = true;
                for (int n; (n = in.read(buf)) > 0; ) {
                    // The API always answers JSON; anything else is a block or parking page, not a list.
                    if (first) {
                        first = false;
                        int i = 0;
                        while (i < n && Character.isWhitespace(buf[i])) i++;
                        if (i < n && buf[i] != '[' && buf[i] != '{') throw new NotJson();
                    }
                    out.write(buf, 0, n);
                }
            }
            if (!tmp.renameTo(dest)) throw new IOException("cannot write " + dest);
        } finally {
            c.disconnect();
        }
    }

    /** How long the server takes to answer player_api.php at all (no account needed), in ms; -1 if it does not. */
    static long ping(String server, String userAgent) {
        long t0 = System.nanoTime();
        try {
            HttpURLConnection c = open(base(server) + "/player_api.php", userAgent, 5000, 5000);
            try {
                c.getResponseCode();
                return (System.nanoTime() - t0) / 1_000_000;
            } finally {
                c.disconnect();
            }
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }

    /**
     * Logs in with userAgent, then with each other entry of AGENTS, until the panel answers with its JSON.
     * Account.agent says which one worked (the caller keeps it for the lists and the streams). A wrong password
     * still counts as an answer (Account.auth false). If no agent gets an answer, NoAgentAccepted lists each try.
     */
    static Account login(String server, String user, String pass, String userAgent) throws IOException {
        List<String> agents = new ArrayList<>();
        agents.add(userAgent == null || userAgent.isEmpty() ? DEFAULT_UA : userAgent);
        for (String a : AGENTS) if (!agents.contains(a)) agents.add(a);
        StringBuilder tried = new StringBuilder();
        for (String agent : agents) {
            try {
                Account a = loginOnce(server, user, pass, agent);
                a.agent = agent;
                return a;
            } catch (IOException e) {
                tried.append("\n• ").append(agent.length() > 24 ? agent.substring(0, 24) + "…" : agent)
                        .append(": ").append(e.getClass().getSimpleName())
                        .append(e instanceof HttpStatus ? " " + ((HttpStatus) e).code : "");
            }
        }
        throw new NoAgentAccepted(tried.toString());
    }

    private static Account loginOnce(String server, String user, String pass, String userAgent) throws IOException {
        HttpURLConnection c = open(api(server, user, pass, null), userAgent, 10000, 15000);
        try {
            if (c.getResponseCode() / 100 != 2) throw new HttpStatus(c.getResponseCode());
            String type = c.getContentType();
            if (type != null && type.toLowerCase(Locale.ROOT).contains("html")) throw new NotJson();
            try (Reader r = new InputStreamReader(body(c), StandardCharsets.UTF_8)) {
                return parseAccount(r);
            }
        } finally {
            c.disconnect();
        }
    }

    /** A GET with our agent, gzip, and no keep-alive (panels close idle sockets; a reused one then fails). */
    private static HttpURLConnection open(String url, String userAgent, int connectMs, int readMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(connectMs);
        c.setReadTimeout(readMs);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", userAgent == null || userAgent.isEmpty() ? DEFAULT_UA : userAgent);
        c.setRequestProperty("Accept-Encoding", "gzip");
        c.setRequestProperty("Connection", "close");
        return c;
    }

    private static InputStream body(HttpURLConnection c) throws IOException {
        InputStream in = new BufferedInputStream(c.getInputStream(), 64 * 1024);
        return "gzip".equalsIgnoreCase(c.getContentEncoding()) ? new GZIPInputStream(in) : in;
    }

    // ======================================================================== parsing
    //
    // The lists can be large (50,000 channels, 200,000 films), so they are read with a streaming JsonReader that
    // keeps only the fields the app uses. Panels are inconsistent about types ("12" or 12, null or false for
    // "nothing"), so every value goes through text().

    /** Any JSON value as text: numbers without a trailing ".0", null and false as "", true as "1". */
    static String text(JsonReader r) throws IOException {
        JsonToken t = r.peek();
        switch (t) {
            case STRING: return r.nextString();
            case NUMBER: {
                String n = r.nextString();
                return n.endsWith(".0") ? n.substring(0, n.length() - 2) : n;
            }
            case BOOLEAN: return r.nextBoolean() ? "1" : "";
            case NULL: r.nextNull(); return "";
            default: r.skipValue(); return "";
        }
    }

    /** A number from text(), 0 when empty or not a number. */
    static int number(String s) {
        try {
            return s.isEmpty() ? 0 : (int) Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** get_*_categories: [{"category_id": …, "category_name": …}, …]. Entries without an id are left out. */
    static List<Category> parseCategories(Reader in) throws IOException {
        List<Category> out = new ArrayList<>();
        JsonReader r = new JsonReader(in);
        r.setLenient(true);
        if (r.peek() != JsonToken.BEGIN_ARRAY) { r.skipValue(); return out; }
        r.beginArray();
        while (r.hasNext()) {
            String id = "", name = "";
            r.beginObject();
            while (r.hasNext()) {
                String k = r.nextName();
                if (k.equals("category_id")) id = text(r);
                else if (k.equals("category_name")) name = text(r);
                else r.skipValue();
            }
            r.endObject();
            if (!id.isEmpty()) out.add(new Category(id, name.trim()));
        }
        r.endArray();
        return out;
    }

    /**
     * get_live_streams, get_vod_streams or get_series: one array of objects. Live and films are keyed by stream_id,
     * series by series_id; the picture is stream_icon (channels, films) or cover (series). Panels differ in small
     * ways, all accepted: the name may come as "title", and newer panels give the category as a "category_ids"
     * array (the first one is used) with "category_id" empty or missing.
     */
    static List<Item> parseItems(Reader in, int kind) throws IOException {
        List<Item> out = new ArrayList<>();
        JsonReader r = new JsonReader(in);
        r.setLenient(true);
        if (r.peek() != JsonToken.BEGIN_ARRAY) { r.skipValue(); return out; }
        r.beginArray();
        while (r.hasNext()) {
            String id = "", name = "", title = "", icon = "", cat = "", firstCat = "", ext = "", num = "";
            r.beginObject();
            while (r.hasNext()) {
                switch (r.nextName()) {
                    case "stream_id": if (kind != SERIES) id = text(r); else r.skipValue(); break;
                    case "series_id": if (kind == SERIES) id = text(r); else r.skipValue(); break;
                    case "name": name = text(r); break;
                    case "title": title = text(r); break;
                    case "category_ids":
                        if (r.peek() == JsonToken.BEGIN_ARRAY) {
                            r.beginArray();
                            while (r.hasNext()) { String v = text(r); if (firstCat.isEmpty()) firstCat = v; }
                            r.endArray();
                        } else r.skipValue();
                        break;
                    case "stream_icon": case "cover": { String v = text(r); if (icon.isEmpty()) icon = v; break; }
                    case "category_id": cat = text(r); break;
                    case "container_extension": ext = text(r); break;
                    case "num": num = text(r); break;
                    default: r.skipValue();
                }
            }
            r.endObject();
            if (name.trim().isEmpty()) name = title;
            if (cat.isEmpty()) cat = firstCat;
            if (!id.isEmpty()) out.add(new Item(id, name.trim(), icon, cat, ext, number(num)));
        }
        r.endArray();
        return out;
    }

    /**
     * get_series_info: the "episodes" field, keyed by season ({"1": [...], "2": [...]}) or, on some panels, an
     * array of season arrays. Seasons come back sorted.
     */
    static Map<Integer, List<Episode>> parseEpisodes(Reader in) throws IOException {
        Map<Integer, List<Episode>> seasons = new TreeMap<>();
        JsonReader r = new JsonReader(in);
        r.setLenient(true);
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return seasons; }
        r.beginObject();
        while (r.hasNext()) {
            if (!r.nextName().equals("episodes")) { r.skipValue(); continue; }
            JsonToken t = r.peek();
            if (t == JsonToken.BEGIN_OBJECT) {
                r.beginObject();
                while (r.hasNext()) {
                    int season = number(r.nextName());
                    readEpisodeArray(r, season, seasons);
                }
                r.endObject();
            } else if (t == JsonToken.BEGIN_ARRAY) {
                r.beginArray();
                int index = 1;
                while (r.hasNext()) readEpisodeArray(r, index++, seasons);
                r.endArray();
            } else {
                r.skipValue();
            }
        }
        r.endObject();
        return seasons;
    }

    /** One season's array of episodes; an episode's own "season" field wins over the position it was found at. */
    private static void readEpisodeArray(JsonReader r, int fallbackSeason, Map<Integer, List<Episode>> seasons) throws IOException {
        if (r.peek() != JsonToken.BEGIN_ARRAY) { r.skipValue(); return; }
        r.beginArray();
        while (r.hasNext()) {
            String id = "", title = "", ext = "", season = "", num = "", plot = "";
            r.beginObject();
            while (r.hasNext()) {
                switch (r.nextName()) {
                    case "id": id = text(r); break;
                    case "title": title = text(r); break;
                    case "container_extension": ext = text(r); break;
                    case "season": season = text(r); break;
                    case "episode_num": num = text(r); break;
                    case "info":
                        // An object with the plot on most panels; an empty array on some.
                        if (r.peek() == JsonToken.BEGIN_OBJECT) {
                            r.beginObject();
                            while (r.hasNext()) {
                                if (r.nextName().equals("plot")) plot = text(r); else r.skipValue();
                            }
                            r.endObject();
                        } else r.skipValue();
                        break;
                    default: r.skipValue();
                }
            }
            r.endObject();
            int s = season.isEmpty() ? fallbackSeason : number(season);
            if (!id.isEmpty()) seasons.computeIfAbsent(s, k -> new ArrayList<>())
                    .add(new Episode(id, title.trim(), ext, s, number(num), plot));
        }
        r.endArray();
    }

    /** The login answer: {"user_info": {...}, "server_info": {...}}. Anything else reads as a refused login. */
    static Account parseAccount(Reader in) throws IOException {
        Account a = new Account();
        JsonReader r = new JsonReader(in);
        r.setLenient(true);
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return a; }
        r.beginObject();
        while (r.hasNext()) {
            if (!r.nextName().equals("user_info") || r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue; }
            r.beginObject();
            while (r.hasNext()) {
                switch (r.nextName()) {
                    case "auth": a.auth = number(text(r)) == 1; break;
                    case "status": a.status = text(r); break;
                    case "exp_date": {
                        // Seconds since 1970; past 2038 it no longer fits an int, so not number().
                        String v = text(r);
                        try { a.expires = v.isEmpty() ? 0 : (long) Double.parseDouble(v); } catch (NumberFormatException e) { a.expires = 0; }
                        break;
                    }
                    case "max_connections": a.maxConnections = number(text(r)); break;
                    case "active_cons": a.activeConnections = number(text(r)); break;
                    case "allowed_output_formats":
                        if (r.peek() == JsonToken.BEGIN_ARRAY) {
                            r.beginArray();
                            while (r.hasNext()) a.formats.add(text(r));
                            r.endArray();
                        } else r.skipValue();
                        break;
                    default: r.skipValue();
                }
            }
            r.endObject();
        }
        r.endObject();
        return a;
    }

    /** Items grouped by category id, in list order, so switching category is a map lookup. */
    static Map<String, List<Item>> byCategory(List<Item> items) {
        Map<String, List<Item>> m = new LinkedHashMap<>();
        for (Item i : items) m.computeIfAbsent(i.categoryId, k -> new ArrayList<>()).add(i);
        return m;
    }

    // ======================================================================== errors
    //
    // Typed, so the UI can say what went wrong in the user's language (Errors.text()).

    /** The server answered with an HTTP error code. */
    static final class HttpStatus extends IOException {
        final int code;
        HttpStatus(int code) { super("HTTP " + code); this.code = code; }
    }

    /** The server answered with a web page (a block, redirect or parking page), not the API's JSON. */
    static final class NotJson extends IOException {
        NotJson() { super("not JSON"); }
    }

    /** The panel answered, but refused the username or password. */
    static final class LoginRefused extends IOException {
        LoginRefused() { super("login refused"); }
    }

    /** login() got no answer with any User-Agent; tried lists each attempt and what it got. */
    static final class NoAgentAccepted extends IOException {
        final String tried;
        NoAgentAccepted(String tried) { super("no agent accepted"); this.tried = tried; }
    }
}
