package home.qtv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The main screen, in three columns:
 * <ul>
 *   <li>left: the profile, the three sections (Live, Movies, Series), Refresh with the time of the last download,
 *       and Settings;</li>
 *   <li>middle: the section's categories, with two built-in ones on top (★ Favourites and All) and the user's
 *       favourite categories next;</li>
 *   <li>right: a search box and the open category's items, as a channel list (live) or a poster grid.</li>
 * </ul>
 * The data comes from {@link Catalog}; a tap on an item opens {@link PlayerActivity} or, for a series,
 * {@link SeriesActivity}. The open section and each section's open category are remembered ("ui" preferences).
 *
 * <p>notifyDataSetChanged() is used on purpose: a category switch replaces the whole list, often thousands of rows,
 * and a diff would cost more than rebinding the few rows on screen.
 */
@SuppressLint("NotifyDataSetChanged")
public class MainActivity extends Activity {
    /** Ids of the two built-in categories; the leading \0 keeps them apart from any panel's category id. */
    static final String FAV_CATEGORY = "\u0000fav", ALL_CATEGORY = "\u0000all";

    private Store store;
    private Store.Profile profile;           // the active profile, null until one is set up
    private SharedPreferences ui;           // open section and open category per section
    private int kind = Xtream.LIVE;         // the open section
    private Catalog catalog;                // the open section's data, null while loading or without data
    private Set<String> favs;               // the open section's favourites (see Store.favourites)
    private String selectedCategory;
    private String query = "";              // the search box, lower case

    private TextView profileName, status, refreshedAt, empty, tabLive, tabMovies, tabSeries;
    private View progress;
    private RecyclerView categoriesView, itemsView;
    private final CategoryAdapter categoryAdapter = new CategoryAdapter();
    private final ItemAdapter itemAdapter = new ItemAdapter();
    private final List<Xtream.Category> shownCategories = new ArrayList<>();
    private final List<Xtream.Item> shownItems = new ArrayList<>();

    // ======================================================================== lifecycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        SystemBars.pad(((android.view.ViewGroup) findViewById(android.R.id.content)).getChildAt(0));
        store = new Store(this);
        ui = getSharedPreferences("ui", MODE_PRIVATE);
        profileName = findViewById(R.id.profileName);
        status = findViewById(R.id.status);
        refreshedAt = findViewById(R.id.refreshedAt);
        empty = findViewById(R.id.empty);
        progress = findViewById(R.id.progress);
        tabLive = findViewById(R.id.tabLive);
        tabMovies = findViewById(R.id.tabMovies);
        tabSeries = findViewById(R.id.tabSeries);
        categoriesView = findViewById(R.id.categories);
        itemsView = findViewById(R.id.items);

        categoriesView.setLayoutManager(new LinearLayoutManager(this));
        categoriesView.setAdapter(categoryAdapter);
        categoriesView.setHasFixedSize(true);
        itemsView.setAdapter(itemAdapter);
        itemsView.setHasFixedSize(true);
        itemsView.setItemViewCacheSize(30);   // smoother scrolling back up through posters

        tabLive.setOnClickListener(v -> showSection(Xtream.LIVE));
        tabMovies.setOnClickListener(v -> showSection(Xtream.MOVIES));
        tabSeries.setOnClickListener(v -> showSection(Xtream.SERIES));
        findViewById(R.id.btnRefresh).setOnClickListener(v -> load(true));
        findViewById(R.id.btnSettings).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        ((EditText) findViewById(R.id.search)).addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                showItems();
            }
        });
        kind = ui.getInt("kind", Xtream.LIVE);
    }

    /**
     * Back from Settings (or first start): reload only if the active profile, its server or its login changed;
     * otherwise just bring the "last updated" time up to date.
     */
    @Override
    protected void onResume() {
        super.onResume();
        Store.Profile p = store.active();
        boolean changed = p == null || profile == null || !p.id.equals(profile.id) || !p.server.equals(profile.server)
                || !p.user.equals(profile.user) || !p.pass.equals(profile.pass);
        if (profile != null && p != null && changed) Catalog.forget(profile);
        profile = p;
        if (profile == null) {
            profileName.setText(R.string.app_name);
            status.setText("");
            refreshedAt.setText("");
            catalog = null;
            shownCategories.clear();
            shownItems.clear();
            categoryAdapter.notifyDataSetChanged();
            itemAdapter.notifyDataSetChanged();
            empty.setText(R.string.no_profile);
            empty.setVisibility(View.VISIBLE);
            return;
        }
        profileName.setText(profile.name);
        if (changed || catalog == null) showSection(kind); else updateStatus(null);
    }

    // ======================================================================== sections and loading

    /** Opens Live, Movies or Series: highlights its button, picks the list layout, and loads its data. */
    private void showSection(int k) {
        kind = k;
        ui.edit().putInt("kind", k).apply();
        tabLive.setSelected(k == Xtream.LIVE);
        tabMovies.setSelected(k == Xtream.MOVIES);
        tabSeries.setSelected(k == Xtream.SERIES);
        if (profile == null) return;
        favs = store.favourites(profile, k);
        selectedCategory = ui.getString("cat_" + profile.id + "_" + k, null);
        if (k == Xtream.LIVE) {
            itemsView.setLayoutManager(new LinearLayoutManager(this));
        } else {
            // As many ~170 dp poster columns as fit beside the two left columns (~520 dp), at least 2.
            float dpWidth = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
            itemsView.setLayoutManager(new GridLayoutManager(this, Math.max(2, (int) (dpWidth - 520) / 170)));
        }
        load(false);
    }

    /** Loads the open section (force: download it again, the Refresh button). */
    private void load(boolean force) {
        if (profile == null) return;
        int k = kind;
        progress.setVisibility(View.VISIBLE);
        empty.setVisibility(View.GONE);
        if (force) refreshedAt.setText(R.string.updating);
        Catalog.load(store, profile, k, force, (c, error) -> {
            if (k != kind || isFinishing()) return;   // the user moved on to another section meanwhile
            progress.setVisibility(View.GONE);
            catalog = c;
            if (error != null) {
                Toast.makeText(this, getString(R.string.error_prefix, Errors.text(this, error)), Toast.LENGTH_LONG).show();
            }
            updateStatus(error);
            showCategories();
        });
    }

    /**
     * Under Refresh: when this section was last downloaded ("3 weeks ago", in the device's language).
     * Under the profile name: what went wrong, if anything.
     */
    private void updateStatus(Exception error) {
        status.setText(error == null ? ""
                : getString(catalog == null ? R.string.no_data : R.string.old_list, Errors.text(this, error)));
        if (catalog == null) {
            refreshedAt.setText(error != null ? getString(R.string.update_failed) : "");
            return;
        }
        refreshedAt.setText(DateUtils.getRelativeTimeSpanString(catalog.updated, System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS));
    }

    // ======================================================================== categories

    /** Rebuilds the category column: ★ Favourites, All, the favourite categories, then the rest. */
    private void showCategories() {
        shownCategories.clear();
        if (catalog != null) {
            shownCategories.add(new Xtream.Category(FAV_CATEGORY, getString(R.string.favourites)));
            shownCategories.add(new Xtream.Category(ALL_CATEGORY, getString(R.string.all)));
            for (Xtream.Category c : catalog.categories) if (favs.contains("cat:" + c.id)) shownCategories.add(c);
            for (Xtream.Category c : catalog.categories) if (!favs.contains("cat:" + c.id)) shownCategories.add(c);
        }
        // Keep the remembered category if it still exists; otherwise open the favourites (if any) or the first one.
        boolean found = false;
        for (Xtream.Category c : shownCategories) if (c.id.equals(selectedCategory)) found = true;
        if (!found) {
            selectedCategory = hasFavouriteItems() ? FAV_CATEGORY
                    : shownCategories.size() > 2 ? shownCategories.get(2).id : ALL_CATEGORY;
        }
        categoryAdapter.notifyDataSetChanged();
        showItems();
    }

    private boolean hasFavouriteItems() {
        for (String f : favs) if (f.startsWith("ch:")) return true;
        return false;
    }

    private void selectCategory(String id) {
        selectedCategory = id;
        ui.edit().putString("cat_" + profile.id + "_" + kind, id).apply();
        categoryAdapter.notifyDataSetChanged();
        showItems();
        itemsView.scrollToPosition(0);
    }

    /** The number shown beside a category. */
    private int countFor(Xtream.Category c) {
        if (catalog == null) return 0;
        if (c.id.equals(ALL_CATEGORY)) return catalog.items.size();
        if (c.id.equals(FAV_CATEGORY)) {
            int n = 0;
            for (String f : favs) if (f.startsWith("ch:")) n++;
            return n;
        }
        List<Xtream.Item> l = catalog.byCategory.get(c.id);
        return l == null ? 0 : l.size();
    }

    /** Adds or removes a favourite key (see Store.favourites) and saves the set. */
    private void toggleFavourite(String key) {
        if (!favs.remove(key)) favs.add(key);
        store.saveFavourites(profile, kind, favs);
    }

    // ======================================================================== items

    /** Fills the right column from the open category, or from the whole section while searching. */
    private void showItems() {
        shownItems.clear();
        if (catalog != null && selectedCategory != null) {
            List<Xtream.Item> source;
            if (!query.isEmpty() || ALL_CATEGORY.equals(selectedCategory)) {
                source = catalog.items;
            } else if (FAV_CATEGORY.equals(selectedCategory)) {
                source = new ArrayList<>();
                for (Xtream.Item i : catalog.items) if (favs.contains("ch:" + i.id)) source.add(i);
            } else {
                List<Xtream.Item> l = catalog.byCategory.get(selectedCategory);
                source = l == null ? new ArrayList<>() : l;
            }
            if (query.isEmpty()) {
                shownItems.addAll(source);
            } else {
                for (Xtream.Item i : source) if (i.name.toLowerCase(Locale.ROOT).contains(query)) shownItems.add(i);
            }
        }
        itemAdapter.notifyDataSetChanged();
        boolean none = catalog != null && shownItems.isEmpty();
        empty.setText(FAV_CATEGORY.equals(selectedCategory) && query.isEmpty() ? R.string.fav_hint : R.string.empty);
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
    }

    /**
     * A tap on an item. A series opens its seasons. A channel plays with the whole visible list as the queue, so a
     * swipe in the player changes channel within it; each channel carries the other live format as a fallback.
     * A film plays alone.
     */
    private void open(int position) {
        Xtream.Item item = shownItems.get(position);
        if (kind == Xtream.SERIES) {
            startActivity(new Intent(this, SeriesActivity.class)
                    .putExtra(SeriesActivity.EXTRA_ID, item.id).putExtra(SeriesActivity.EXTRA_NAME, item.name));
            return;
        }
        List<PlayerActivity.Entry> queue = new ArrayList<>();
        int start = 0;
        if (kind == Xtream.LIVE) {
            String fmt = store.liveFormat(), other = fmt.equals("ts") ? "m3u8" : "ts";
            for (Xtream.Item it : shownItems) {
                queue.add(new PlayerActivity.Entry(it.name,
                        Xtream.streamUrl(profile.server, profile.user, profile.pass, Xtream.LIVE, it.id, fmt),
                        Xtream.streamUrl(profile.server, profile.user, profile.pass, Xtream.LIVE, it.id, other), true));
            }
            start = position;
        } else {
            queue.add(new PlayerActivity.Entry(item.name,
                    Xtream.streamUrl(profile.server, profile.user, profile.pass, Xtream.MOVIES, item.id, item.ext), null, false));
        }
        PlayerActivity.start(this, queue, start, store.userAgent(), PlayerActivity.mirrors(store, profile));
    }

    // ======================================================================== adapters

    /** The middle column: name, item count, and a star (hidden on the two built-in categories). */
    private final class CategoryAdapter extends RecyclerView.Adapter<CategoryAdapter.Holder> {
        final class Holder extends RecyclerView.ViewHolder {
            final TextView name, count;
            final ImageView star;
            Holder(View v) {
                super(v);
                name = v.findViewById(R.id.name);
                count = v.findViewById(R.id.count);
                star = v.findViewById(R.id.star);
            }
        }

        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_category, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Xtream.Category c = shownCategories.get(position);
            boolean builtIn = c.id.startsWith("\u0000");
            h.name.setText(c.name);
            h.count.setText(String.valueOf(countFor(c)));
            h.itemView.setSelected(c.id.equals(selectedCategory));
            h.itemView.setOnClickListener(v -> selectCategory(c.id));
            h.star.setVisibility(builtIn ? View.INVISIBLE : View.VISIBLE);
            h.star.setImageResource(favs.contains("cat:" + c.id) ? R.drawable.ic_star : R.drawable.ic_star_outline);
            h.star.setOnClickListener(v -> {
                toggleFavourite("cat:" + c.id);
                showCategories();   // a favourite category moves up
            });
        }

        @Override public int getItemCount() { return shownCategories.size(); }
    }

    /**
     * The right column. Live: a row with logo, number, name and star (item_channel). Movies and series: a poster
     * (item_poster), made a favourite with a long press. The view type is the section, so the two never mix.
     */
    private final class ItemAdapter extends RecyclerView.Adapter<ItemAdapter.Holder> {
        final class Holder extends RecyclerView.ViewHolder {
            final TextView name, num;    // num: live rows only
            final ImageView image, star; // star: live rows only
            Holder(View v) {
                super(v);
                name = v.findViewById(R.id.name);
                num = v.findViewById(R.id.num);
                ImageView logo = v.findViewById(R.id.logo);
                image = logo != null ? logo : v.findViewById(R.id.poster);
                star = v.findViewById(R.id.star);
            }
        }

        @Override public int getItemViewType(int position) { return kind; }

        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            int layout = type == Xtream.LIVE ? R.layout.item_channel : R.layout.item_poster;
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(layout, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Xtream.Item it = shownItems.get(position);
            h.name.setText(it.name);
            if (h.num != null) h.num.setText(it.num > 0 ? String.valueOf(it.num) : "");

            // Logos and posters through Glide (memory + disk cache), decoded at the size they are shown.
            if (it.icon.isEmpty()) {
                Glide.with(h.image).clear(h.image);
                h.image.setImageDrawable(null);
            } else {
                Glide.with(h.image).load(it.icon).override(kind == Xtream.LIVE ? 200 : 300).fitCenter().into(h.image);
            }

            h.itemView.setOnClickListener(v -> {
                int p = h.getBindingAdapterPosition();
                if (p != RecyclerView.NO_POSITION) open(p);
            });
            if (h.star != null) {
                h.star.setImageResource(favs.contains("ch:" + it.id) ? R.drawable.ic_star : R.drawable.ic_star_outline);
                h.star.setOnClickListener(v -> {
                    toggleFavourite("ch:" + it.id);
                    if (FAV_CATEGORY.equals(selectedCategory)) showItems(); else notifyItemChanged(h.getBindingAdapterPosition());
                    categoryAdapter.notifyItemChanged(0);   // the ★ Favourites count
                });
            } else {
                h.itemView.setOnLongClickListener(v -> {
                    toggleFavourite("ch:" + it.id);
                    Toast.makeText(MainActivity.this, favs.contains("ch:" + it.id)
                            ? R.string.added_favourite : R.string.removed_favourite, Toast.LENGTH_SHORT).show();
                    if (FAV_CATEGORY.equals(selectedCategory)) showItems();
                    categoryAdapter.notifyItemChanged(0);
                    return true;
                });
            }
        }

        @Override public int getItemCount() { return shownItems.size(); }
    }
}
