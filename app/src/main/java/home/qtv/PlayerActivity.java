package home.qtv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen playback with Media3 (ExoPlayer), for live channels, films and episodes.
 *
 * <p>What it adds to a plain ExoPlayer:
 * <ul>
 *   <li>a queue: live channels play with the list they were picked from, so a vertical swipe (or the channel and
 *       arrow keys) changes channel; episodes play one after the other;</li>
 *   <li>fallbacks when a stream fails: the other live format (TS ⇄ HLS), then each other saved server, then for live
 *       a few reconnects; only then an error, which names the HTTP code and host but never the full address,
 *       because the address holds the login;</li>
 *   <li>decoders: the device's hardware first, FFmpeg for audio it lacks (AC3, E-AC3, DTS), and {@link FourCcFix}
 *       for old MKV rips; a video nothing can decode is reported instead of playing as sound over black;</li>
 *   <li>a back arrow shown and hidden with the controls (one tap on the video shows both).</li>
 * </ul>
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends Activity {
    private static final String TAG = "QTV";

    /** One thing to play. altUrl: the same channel in the other live format, or null. */
    static final class Entry {
        final String title, url, altUrl;
        final boolean live;
        Entry(String title, String url, String altUrl, boolean live) {
            this.title = title; this.url = url; this.altUrl = altUrl; this.live = live;
        }
    }

    // ======================================================================== starting

    // A queue can hold tens of thousands of channels, too much for an Intent: it is handed over in memory.
    private static List<Entry> pendingQueue = new ArrayList<>();
    private static int pendingIndex;
    private static String pendingUserAgent;
    private static List<String> pendingMirrors = new ArrayList<>();

    /**
     * Opens the player on queue[index]. mirrors: base addresses to try in turn when a stream fails, the profile's
     * own server first (see {@link #mirrors}).
     */
    static void start(Activity from, List<Entry> queue, int index, String userAgent, List<String> mirrors) {
        pendingQueue = queue;
        pendingIndex = index;
        pendingUserAgent = userAgent;
        pendingMirrors = mirrors;
        from.startActivity(new Intent(from, PlayerActivity.class));
    }

    /** The profile's server, then every other saved server (each once): the mirrors for start(). */
    static List<String> mirrors(Store store, Store.Profile p) {
        List<String> out = new ArrayList<>();
        out.add(Xtream.base(p.server));
        for (Store.Server s : store.servers()) {
            String b = Xtream.base(s.url);
            if (!b.isEmpty() && !out.contains(b)) out.add(b);
        }
        return out;
    }

    // ======================================================================== state

    private final Handler handler = new Handler(Looper.getMainLooper());
    private List<Entry> queue;
    private int index;                      // the entry playing
    private String userAgent;
    private List<String> mirrors;
    private ExoPlayer player;
    private PlayerView view;
    private TextView osd, error;            // osd: the channel name for a moment after each change

    // Fallback progress for the entry playing; reset when the entry changes.
    private boolean usingAlt;               // trying the other live format
    private int mirror;                     // index in mirrors
    private int retries;                    // live reconnects so far
    private String lastProblem = "";        // each failure, for the error screen

    private final Runnable hideOsd = () -> osd.setVisibility(View.GONE);

    // ======================================================================== lifecycle

    @SuppressLint("ClickableViewAccessibility")   // taps are handled by the GestureDetector below
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_player);
        queue = pendingQueue;
        index = state != null ? state.getInt("index", pendingIndex) : pendingIndex;
        userAgent = pendingUserAgent;
        mirrors = pendingMirrors;
        if (queue == null || queue.isEmpty()) { finish(); return; }

        view = findViewById(R.id.player);
        osd = findViewById(R.id.osd);
        error = findViewById(R.id.error);
        error.setOnClickListener(v -> play(index));   // "tap to try again"
        view.setKeepScreenOn(true);
        view.setControllerShowTimeoutMs(3000);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // The back arrow follows the controls: shown, hidden and faded together.
        View back = findViewById(R.id.back);
        back.setOnClickListener(v -> finish());
        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) back::setVisibility);

        // One tap shows or hides the controls; a vertical swipe on a live channel changes channel (up = next).
        GestureDetector gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(@NonNull MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(@NonNull MotionEvent e) {
                if (view.isControllerFullyVisible()) view.hideController(); else view.showController();
                return true;
            }
            @Override public boolean onFling(MotionEvent a, @NonNull MotionEvent b, float vx, float vy) {
                if (!current().live || Math.abs(vy) < Math.abs(vx) * 1.5f || Math.abs(vy) < 800) return false;
                zap(vy < 0 ? 1 : -1);
                return true;
            }
        });
        // The controls' own buttons still get their touches: only touches on the video itself arrive here.
        view.setOnTouchListener((v, e) -> gestures.onTouchEvent(e));
    }

    /** The player is created here and released in onStop, so nothing plays or downloads in the background. */
    @Override
    protected void onStart() {
        super.onStart();
        if (queue == null) return;
        hideSystemBars();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(userAgent)
                .setAllowCrossProtocolRedirects(true)   // panels redirect films to a streaming host, http or https
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(20_000);
        player = new ExoPlayer.Builder(this)
                // Hardware decoders first; the FFmpeg extension only for what the device cannot decode itself.
                .setRenderersFactory(new DefaultRenderersFactory(this)
                        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                        .setEnableDecoderFallback(true))
                // FourCcFix: old XviD/DivX MKV rips would otherwise play as sound over a black screen.
                .setMediaSourceFactory(new DefaultMediaSourceFactory(http, new FourCcFix()))
                // Start after 1.5 s of video instead of 2.5 s, so changing channel feels quick.
                .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 1_500, 3_000).build())
                .build();
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) { retries = 0; error.setVisibility(View.GONE); }
                // The next episode after this one ends.
                if (state == Player.STATE_ENDED && !current().live && index + 1 < queue.size()) play(index + 1);
            }
            @Override public void onPlayerError(@NonNull PlaybackException e) { failed(e); }
            @Override public void onTracksChanged(@NonNull Tracks tracks) { checkVideo(tracks); }
        });
        view.setPlayer(player);
        play(index);
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            view.setPlayer(null);
            player.release();
            player = null;
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("index", index);
    }

    // ======================================================================== playing

    private Entry current() { return queue.get(index); }

    /** Plays queue[i]; on the same entry (a retry) the fallback progress is kept, on another it starts over. */
    private void play(int i) {
        if (player == null) return;
        handler.removeCallbacksAndMessages(null);
        if (i != index) { usingAlt = false; retries = 0; mirror = 0; lastProblem = ""; }
        index = i;
        error.setVisibility(View.GONE);
        Entry e = current();
        player.setMediaItem(MediaItem.fromUri(onMirror(usingAlt && e.altUrl != null ? e.altUrl : e.url)));
        player.prepare();
        player.setPlayWhenReady(true);
        showOsd();
    }

    /** The next (+1) or previous (-1) channel, wrapping around the list. */
    private void zap(int step) {
        int n = queue.size();
        play(((index + step) % n + n) % n);
    }

    /** url moved from the profile's server to mirrors[mirror]; the path, with the login, stays the same. */
    private String onMirror(String url) {
        if (mirror == 0 || mirrors.size() <= mirror) return url;
        String home = mirrors.get(0);
        return url.startsWith(home) ? mirrors.get(mirror) + url.substring(home.length()) : url;
    }

    // ======================================================================== failures

    /**
     * A stream failed. In order: the other live format once; for a network or HTTP error, the next saved server;
     * for live, up to three reconnects (1.5 s, 3 s, 4.5 s apart); then the error screen, with every failure listed.
     */
    private void failed(PlaybackException e) {
        Entry cur = current();
        lastProblem += (lastProblem.isEmpty() ? "" : "\n") + describe(e);
        if (cur.live && !usingAlt && cur.altUrl != null && retries == 0) {
            usingAlt = true;   // a channel the panel only serves as HLS, or only as TS
            play(index);
            return;
        }
        boolean network = e.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT;
        if (network && mirror + 1 < mirrors.size()) {
            mirror++;
            usingAlt = false;
            retries = 0;
            play(index);
            return;
        }
        if (cur.live && retries < 3) {
            retries++;
            handler.postDelayed(() -> play(index), 1500L * retries);
            return;
        }
        error.setText(getString(R.string.play_failed, lastProblem));
        mirror = 0;
        usingAlt = false;
        lastProblem = "";
        error.setVisibility(View.VISIBLE);
    }

    /** One failure in a line: "HTTP 523 on line.example.com", never the full address. */
    private String describe(PlaybackException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof HttpDataSource.InvalidResponseCodeException) {
                HttpDataSource.InvalidResponseCodeException h = (HttpDataSource.InvalidResponseCodeException) t;
                return getString(R.string.http_on, h.responseCode, h.dataSpec.uri.getHost());
            }
            if (t instanceof HttpDataSource.HttpDataSourceException) {
                return getString(R.string.no_connection_to, ((HttpDataSource.HttpDataSourceException) t).dataSpec.uri.getHost());
            }
        }
        return e.getErrorCodeName();
    }

    /**
     * A video track nothing on this device can decode would play as sound over a black screen: say so, with the
     * format, for 8 seconds. Every video track's format also goes to the log (no address, which holds the login).
     */
    private void checkVideo(Tracks tracks) {
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < g.length; i++) {
                Log.i(TAG, "video track " + i + ": " + formatText(g.getTrackFormat(i))
                        + " support=" + C.getFormatSupportString(g.getTrackSupport(i)));
            }
            if (g.isSupported()) return;
            error.setText(getString(R.string.video_unsupported, formatText(g.getTrackFormat(0))));
            error.setVisibility(View.VISIBLE);
            handler.postDelayed(() -> error.setVisibility(View.GONE), 8000);
            return;
        }
    }

    private static String formatText(Format f) {
        return f.sampleMimeType + (f.codecs == null ? "" : ", " + f.codecs) + ", " + f.width + "x" + f.height;
    }

    // ======================================================================== screen and keys

    /** The channel number and name (or the title) at the top for 3.5 s. */
    private void showOsd() {
        Entry e = current();
        osd.setText(e.live ? (index + 1) + "  " + e.title : e.title);
        osd.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOsd);
        handler.postDelayed(hideOsd, 3500);
    }

    /** Channel up/down and the arrow keys change channel (a keyboard or a remote paired with the device). */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (current().live) {
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_DPAD_UP) { zap(1); return true; }
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { zap(-1); return true; }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();   // a dialog or the notification shade can bring them back
    }

    /** Full screen: status and navigation bars hidden; a swipe from the edge shows them for a moment. */
    @SuppressWarnings("deprecation")   // the flags still work everywhere; WindowInsetsController needs API 30
    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }
}
