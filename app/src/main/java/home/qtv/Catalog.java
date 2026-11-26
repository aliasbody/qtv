package home.qtv;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

/**
 * One section (live, films or series) of one profile: its categories and items.
 *
 * <p>Three levels, fastest first:
 * <ol>
 *   <li>memory (MEMORY): switching section or category after the first time costs nothing;</li>
 *   <li>the disk cache (files/cache/&lt;profile id&gt;/cats_N.json, items_N.json): the panel's JSON as downloaded,
 *       re-read on a cold start;</li>
 *   <li>the panel: downloaded when there is no cache yet, or when the user presses Refresh (force).</li>
 * </ol>
 * All work runs on background threads; callbacks arrive on the main thread.
 */
final class Catalog {
    final int kind;                                        // Xtream.LIVE, MOVIES or SERIES
    final List<Xtream.Category> categories;                // in the panel's order
    final List<Xtream.Item> items;                         // every item of the section, in the panel's order
    final Map<String, List<Xtream.Item>> byCategory;       // the same items, grouped by category id
    final long updated;                                    // when the item list was downloaded (file time, ms)

    private Catalog(int kind, List<Xtream.Category> categories, List<Xtream.Item> items, long updated) {
        this.kind = kind;
        this.categories = Collections.unmodifiableList(categories);
        this.items = Collections.unmodifiableList(items);
        this.byCategory = Xtream.byCategory(items);
        this.updated = updated;
    }

    /** Result of load(): the catalogue (or null) and the error, if any; both can be set (an old list after a failed refresh). */
    interface Callback { void done(Catalog c, Exception error); }

    // ======================================================================== threads and memory

    /** Loading and parsing. Also used by the Settings screen for its tests. */
    static final ExecutorService IO = Executors.newFixedThreadPool(3);
    /** The second download of a refresh runs here, never in IO, which waits on it (one shared pool could deadlock). */
    private static final ExecutorService NET = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Catalog> MEMORY = new HashMap<>();

    private static String key(Store.Profile p, int kind) { return p.id + "/" + kind; }

    static Catalog cached(Store.Profile p, int kind) {
        synchronized (MEMORY) { return MEMORY.get(key(p, kind)); }
    }

    /** Drops a profile's lists from memory (after its login changes or it is deleted); the disk cache is untouched. */
    static void forget(Store.Profile p) {
        synchronized (MEMORY) { MEMORY.keySet().removeIf(k -> k.startsWith(p.id + "/")); }
    }

    private static File catsFile(File dir, int kind) { return new File(dir, "cats_" + kind + ".json"); }
    private static File itemsFile(File dir, int kind) { return new File(dir, "items_" + kind + ".json"); }

    // ======================================================================== loading

    /** From memory, else from disk, else downloaded; force always downloads. */
    static void load(Store store, Store.Profile p, int kind, boolean force, Callback cb) {
        Catalog mem = cached(p, kind);
        if (mem != null && !force) { cb.done(mem, null); return; }
        File dir = store.cacheDir(p);
        String ua = store.userAgent();
        IO.execute(() -> {
            Catalog c = null;
            Exception error = null;
            try {
                File cats = catsFile(dir, kind), items = itemsFile(dir, kind);
                if (force || !cats.exists() || !items.exists()) {
                    try {
                        fetch(p, kind, cats, items, ua);
                    } catch (Exception first) {
                        // Refused or dropped: log in to find the client identity this panel accepts, keep it for
                        // next time, and download again with it. A wrong password ends here instead.
                        Xtream.Account a = Xtream.login(p.server, p.user, p.pass, ua);
                        if (!a.auth) throw new Xtream.LoginRefused();
                        if (a.agent.equals(ua)) throw first;
                        store.setUserAgent(a.agent);
                        fetch(p, kind, cats, items, a.agent);
                    }
                }
                c = read(dir, kind);
                synchronized (MEMORY) { MEMORY.put(key(p, kind), c); }
            } catch (Exception e) {
                error = e instanceof ExecutionException && e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
                // A failed refresh still shows what was cached before.
                try { c = read(dir, kind); } catch (Exception ignored) { }
            }
            Catalog result = c;
            Exception err = error;
            MAIN.post(() -> cb.done(result, err));
        });
    }

    /** Downloads both lists at once: the item list is the slow one (tens of MB on big panels). */
    private static void fetch(Store.Profile p, int kind, File cats, File items, String ua) throws Exception {
        Future<?> f = NET.submit(() -> {
            Xtream.download(Xtream.api(p.server, p.user, p.pass, Xtream.categoriesAction(kind)), cats, ua);
            return null;
        });
        Xtream.download(Xtream.api(p.server, p.user, p.pass, Xtream.itemsAction(kind)), items, ua);
        f.get();
    }

    private static Catalog read(File dir, int kind) throws IOException {
        File cats = catsFile(dir, kind), items = itemsFile(dir, kind);
        List<Xtream.Category> cl;
        List<Xtream.Item> il;
        try (Reader r = reader(cats)) { cl = Xtream.parseCategories(r); }
        try (Reader r = reader(items)) { il = Xtream.parseItems(r, kind); }
        return new Catalog(kind, cl, il, items.lastModified());
    }

    static Reader reader(File f) throws IOException {
        return new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8), 64 * 1024);
    }

    // ======================================================================== series

    /** get_series_info for one series (its seasons and episodes), cached on disk like the lists. */
    static void episodes(Store store, Store.Profile p, String seriesId, boolean force,
                         BiConsumer<Map<Integer, List<Xtream.Episode>>, Exception> cb) {
        File f = new File(store.cacheDir(p), "series_" + seriesId + ".json");
        String ua = store.userAgent();
        IO.execute(() -> {
            Map<Integer, List<Xtream.Episode>> m = null;
            Exception error = null;
            try {
                if (force || !f.exists()) {
                    Xtream.download(Xtream.api(p.server, p.user, p.pass, "get_series_info&series_id=" + Xtream.enc(seriesId)), f, ua);
                }
                try (Reader r = reader(f)) { m = Xtream.parseEpisodes(r); }
            } catch (Exception e) {
                error = e;
            }
            Map<Integer, List<Xtream.Episode>> result = m;
            Exception err = error;
            MAIN.post(() -> cb.accept(result, err));
        });
    }
}
