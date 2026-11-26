package home.qtv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One series: its seasons on the left and the open season's episodes on the right (get_series_info, cached on disk
 * by {@link Catalog#episodes}). An episode plays with the rest of its season queued after it.
 */
@SuppressLint("NotifyDataSetChanged")   // a season switch replaces the whole episode list
public class SeriesActivity extends Activity {
    static final String EXTRA_ID = "id", EXTRA_NAME = "name";

    private Store store;
    private Store.Profile profile;
    private final List<Integer> seasons = new ArrayList<>();
    private Map<Integer, List<Xtream.Episode>> episodes;   // season number → episodes; null until loaded
    private int season;                                    // the open season
    private RecyclerView seasonsView, episodesView;
    private View progress;
    private TextView empty;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_series);
        SystemBars.pad(((android.view.ViewGroup) findViewById(android.R.id.content)).getChildAt(0));
        store = new Store(this);
        profile = store.active();
        if (profile == null) { finish(); return; }
        ((TextView) findViewById(R.id.title)).setText(getIntent().getStringExtra(EXTRA_NAME));
        seasonsView = findViewById(R.id.seasons);
        episodesView = findViewById(R.id.episodes);
        progress = findViewById(R.id.progress);
        empty = findViewById(R.id.empty);
        seasonsView.setLayoutManager(new LinearLayoutManager(this));
        episodesView.setLayoutManager(new LinearLayoutManager(this));
        seasonsView.setAdapter(new SeasonAdapter());
        episodesView.setAdapter(new EpisodeAdapter());
        load(false);
    }

    /** Loads the seasons (force: download again). On failure with nothing cached, a tap on the message retries. */
    private void load(boolean force) {
        progress.setVisibility(View.VISIBLE);
        Catalog.episodes(store, profile, getIntent().getStringExtra(EXTRA_ID), force, (map, error) -> {
            if (isFinishing()) return;
            progress.setVisibility(View.GONE);
            episodes = map;
            seasons.clear();
            if (map != null) seasons.addAll(map.keySet());
            if (!seasons.isEmpty()) season = seasons.get(0);
            if (error != null && map == null) {
                empty.setText(getString(R.string.tap_retry, getString(R.string.error_prefix, Errors.text(this, error))));
                empty.setOnClickListener(v -> { empty.setVisibility(View.GONE); load(true); });
            } else {
                empty.setText(R.string.no_episodes);
                empty.setOnClickListener(null);
            }
            empty.setVisibility(seasons.isEmpty() ? View.VISIBLE : View.GONE);
            refresh();
        });
    }

    /** The open season's episodes (empty while loading). */
    private List<Xtream.Episode> current() {
        List<Xtream.Episode> l = episodes == null ? null : episodes.get(season);
        return l == null ? new ArrayList<>() : l;
    }

    private void refresh() {
        //noinspection ConstantConditions
        seasonsView.getAdapter().notifyDataSetChanged();
        //noinspection ConstantConditions
        episodesView.getAdapter().notifyDataSetChanged();
    }

    /** Plays an episode, with the season's other episodes as the queue ("Series · S1 E3 · Title"). */
    private void play(int position) {
        List<PlayerActivity.Entry> queue = new ArrayList<>();
        String series = getIntent().getStringExtra(EXTRA_NAME);
        for (Xtream.Episode e : current()) {
            String title = getString(R.string.episode_title, series, e.season, e.number) + (e.title.isEmpty() ? "" : " · " + e.title);
            queue.add(new PlayerActivity.Entry(title,
                    Xtream.streamUrl(profile.server, profile.user, profile.pass, Xtream.SERIES, e.id, e.ext), null, false));
        }
        PlayerActivity.start(this, queue, position, store.userAgent(), PlayerActivity.mirrors(store, profile));
    }

    // ======================================================================== lists

    /** A large single-line row in the app's style, for both lists. */
    private static TextView row(ViewGroup parent, float sp) {
        TextView t = (TextView) LayoutInflater.from(parent.getContext()).inflate(android.R.layout.simple_list_item_1, parent, false);
        t.setTextSize(sp);
        t.setMinHeight((int) (64 * parent.getResources().getDisplayMetrics().density));
        t.setBackgroundResource(R.drawable.row_bg);
        t.setTextColor(parent.getResources().getColor(R.color.text, null));
        return t;
    }

    private final class SeasonAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup p, int t) {
            return new RecyclerView.ViewHolder(row(p, 21)) { };
        }
        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
            int s = seasons.get(pos);
            TextView t = (TextView) h.itemView;
            t.setText(getString(R.string.season, s));
            t.setSelected(s == season);
            t.setOnClickListener(v -> { season = s; refresh(); episodesView.scrollToPosition(0); });
        }
        @Override public int getItemCount() { return seasons.size(); }
    }

    private final class EpisodeAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup p, int t) {
            return new RecyclerView.ViewHolder(row(p, 20)) { };
        }
        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
            Xtream.Episode e = current().get(pos);
            TextView t = (TextView) h.itemView;
            t.setText(getString(R.string.episode_row, e.number, e.title.isEmpty() ? getString(R.string.episode, e.number) : e.title));
            t.setOnClickListener(v -> play(h.getBindingAdapterPosition()));
        }
        @Override public int getItemCount() { return current().size(); }
    }
}
