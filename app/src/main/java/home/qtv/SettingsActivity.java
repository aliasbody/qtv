package home.qtv;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings, in three sections:
 * <ul>
 *   <li>Profiles: an account each (name, a server from the list, username, password); tap one to use it.</li>
 *   <li>Servers: the addresses the profiles pick from, each with a speed test. The other servers also serve as
 *       fallbacks in the player.</li>
 *   <li>Options: live format, User-Agent, clearing the cached lists.</li>
 * </ul>
 * The screen is built in code (one scrolling column, rebuilt by build() after each change) rather than from XML,
 * because its rows depend on the saved lists. On a first start the "new server" form opens by itself.
 */
public class SettingsActivity extends Activity {
    private Store store;
    private LinearLayout root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> pings = new HashMap<>();   // server url → last speed test result
    private float dp;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new Store(this);
        dp = getResources().getDisplayMetrics().density;
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = px(28);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);
        setContentView(scroll);
        SystemBars.pad(scroll);
        build();
        if (store.servers().isEmpty()) editServer(-1);
    }

    private int px(float dps) { return Math.round(dps * dp); }

    // ======================================================================== the screen

    /** Rebuilds the whole column from the saved data. */
    private void build() {
        root.removeAllViews();

        // ---- Profiles: the active one is ticked and highlighted.
        title(R.string.profiles);
        List<Store.Profile> profiles = store.profiles();
        Store.Profile active = store.active();
        for (int i = 0; i < profiles.size(); i++) {
            Store.Profile p = profiles.get(i);
            int idx = i;
            boolean on = active != null && active.id.equals(p.id);
            LinearLayout row = row((on ? "✓  " : "") + p.name, serverName(p.server) + " · " + p.user);
            row.setSelected(on);
            row.setOnClickListener(v -> { store.setActive(p.id); build(); });
            button(row, R.string.edit, v -> editProfile(idx));
            button(row, R.string.delete, v -> confirm(getString(R.string.delete_profile_q, p.name), () -> {
                List<Store.Profile> l = store.profiles();
                l.remove(idx);
                store.saveProfiles(l);
                deleteRecursive(store.cacheDir(p));
                Catalog.forget(p);
                build();
            }));
        }
        action(R.string.new_profile_action, v -> editProfile(-1));

        // ---- Servers: tap one to edit it; Test shows its response time beside the address.
        title(R.string.servers);
        List<Store.Server> servers = store.servers();
        for (int i = 0; i < servers.size(); i++) {
            Store.Server s = servers.get(i);
            int idx = i;
            String ping = pings.get(s.url);
            LinearLayout row = row(s.name, s.url + (ping == null ? "" : "   ·   " + ping));
            row.setOnClickListener(v -> editServer(idx));
            button(row, R.string.test, v -> test(s));
            button(row, R.string.delete, v -> confirm(getString(R.string.delete_server_q, s.name), () -> {
                List<Store.Server> l = store.servers();
                l.remove(idx);
                store.saveServers(l);
                build();
            }));
        }
        action(R.string.add_server_action, v -> editServer(-1));
        if (servers.size() > 1) action(R.string.test_all, v -> { for (Store.Server s : servers) test(s); });

        // ---- Options.
        title(R.string.options);
        boolean ts = store.liveFormat().equals("ts");
        LinearLayout fmt = row(getString(R.string.live_format), getString(ts ? R.string.live_format_ts : R.string.live_format_hls));
        fmt.setOnClickListener(v -> { store.setLiveFormat(ts ? "m3u8" : "ts"); build(); });
        LinearLayout ua = row(getString(R.string.user_agent), store.userAgent());
        ua.setOnClickListener(v -> {
            EditText e = field(R.string.user_agent, store.userAgent(), false);
            new AlertDialog.Builder(this).setTitle(R.string.user_agent).setView(wrap(e))
                    .setPositiveButton(R.string.save, (d, w) -> { store.setUserAgent(e.getText().toString()); build(); })
                    .setNegativeButton(R.string.cancel, null).show();
        });
        LinearLayout clear = row(getString(R.string.clear_lists), getString(R.string.clear_lists_sub));
        clear.setOnClickListener(v -> {
            for (Store.Profile p : store.profiles()) { deleteRecursive(store.cacheDir(p)); Catalog.forget(p); }
            Toast.makeText(this, R.string.lists_cleared, Toast.LENGTH_SHORT).show();
        });
    }

    /** A server's name for a profile row (its address if it is not in the list any more). */
    private String serverName(String url) {
        for (Store.Server s : store.servers()) if (Xtream.base(s.url).equals(Xtream.base(url))) return s.name;
        return Xtream.base(url);
    }

    /** Speed test in the background; the result appears in the server's row. */
    private void test(Store.Server s) {
        pings.put(s.url, getString(R.string.testing));
        build();
        String ua = store.userAgent();
        Catalog.IO.execute(() -> {
            long ms = Xtream.ping(s.url, ua);
            main.post(() -> {
                pings.put(s.url, ms < 0 ? getString(R.string.no_answer) : getString(R.string.ms, (int) ms));
                build();
            });
        });
    }

    // ======================================================================== dialogs

    /**
     * New server (index -1) or edit one. The address is cleaned by Xtream.base(), so a pasted API or M3U link works.
     * Profiles that used the old address follow the server to its new one. A first server leads to a first profile.
     */
    private void editServer(int index) {
        List<Store.Server> list = store.servers();
        Store.Server s = index >= 0 ? list.get(index) : new Store.Server("", "");
        EditText name = field(R.string.server_name_hint, s.name, false);
        EditText url = field(R.string.server_url_hint, s.url, false);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(index >= 0 ? R.string.edit_server : R.string.new_server)
                .setView(column(name, url)).setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).show();
        // Our own Save listener, so the dialog stays open when the address is missing.
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String u = Xtream.base(url.getText().toString());
            if (u.isEmpty()) { url.setError(getString(R.string.missing_url)); return; }
            String n = name.getText().toString().trim();
            String old = s.url;
            s.name = n.isEmpty() ? u.replaceFirst("^https?://", "") : n;
            s.url = u;
            if (index < 0) list.add(s);
            store.saveServers(list);
            if (index >= 0 && !Xtream.base(old).equals(u)) {
                List<Store.Profile> ps = store.profiles();
                for (Store.Profile p : ps) if (Xtream.base(p.server).equals(Xtream.base(old))) p.server = u;
                store.saveProfiles(ps);
            }
            d.dismiss();
            build();
            if (store.profiles().isEmpty()) editProfile(-1);
        });
    }

    /**
     * New profile (index -1) or edit one: name, server (dropdown of the saved servers), username, password, and a
     * connection test that shows the account's status, expiry and connections. A User-Agent the panel accepted in
     * that test is kept. A new profile becomes the active one.
     */
    private void editProfile(int index) {
        List<Store.Server> servers = store.servers();
        if (servers.isEmpty()) { editServer(-1); return; }
        List<Store.Profile> list = store.profiles();
        Store.Profile p = index >= 0 ? list.get(index) : new Store.Profile(Store.newId(), "", servers.get(0).url, "", "");

        EditText name = field(R.string.profile_name_hint, p.name, false);
        Spinner server = new Spinner(this);
        List<String> labels = new ArrayList<>();
        int selected = 0;
        for (int i = 0; i < servers.size(); i++) {
            labels.add(servers.get(i).name);
            if (Xtream.base(servers.get(i).url).equals(Xtream.base(p.server))) selected = i;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        server.setAdapter(adapter);
        server.setSelection(selected);
        server.setMinimumHeight(px(56));
        EditText user = field(R.string.username, p.user, false);
        user.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        user.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        EditText pass = field(R.string.password, p.pass, true);
        pass.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        pass.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        CheckBox show = new CheckBox(this);
        show.setText(R.string.show_password);
        show.setTextSize(17);
        show.setOnCheckedChangeListener((b, on) -> pass.setInputType(InputType.TYPE_CLASS_TEXT
                | (on ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD)));
        TextView result = new TextView(this);
        result.setTextSize(17);
        result.setPadding(0, px(8), 0, 0);
        Button test = new Button(this);
        test.setText(R.string.test_connection);
        test.setOnClickListener(v -> testLogin(servers.get(server.getSelectedItemPosition()).url,
                user.getText().toString().trim(), pass.getText().toString(), result));

        AlertDialog d = new AlertDialog.Builder(this).setTitle(index >= 0 ? R.string.edit_profile : R.string.new_profile)
                .setView(wrap(column(name, label(R.string.server), server, user, pass, show, test, result)))
                .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String u = user.getText().toString().trim();
            if (u.isEmpty()) { user.setError(getString(R.string.missing_user)); return; }
            String n = name.getText().toString().trim();
            p.name = n.isEmpty() ? u : n;
            p.server = servers.get(server.getSelectedItemPosition()).url;
            p.user = u;
            p.pass = pass.getText().toString();
            if (index < 0) list.add(p); else Catalog.forget(p);
            store.saveProfiles(list);
            if (index < 0 || store.active() == null || list.size() == 1) store.setActive(p.id);
            d.dismiss();
            build();
        });
    }

    /** "Test connection": logs in in the background and writes the account's state into result. */
    private void testLogin(String url, String user, String pass, TextView result) {
        result.setText(R.string.testing);
        String ua = store.userAgent();
        Catalog.IO.execute(() -> {
            String text;
            try {
                Xtream.Account a = Xtream.login(url, user, pass, ua);
                if (!a.agent.equals(ua)) store.setUserAgent(a.agent);
                StringBuilder sb = new StringBuilder();
                if (!a.agent.equals(ua)) sb.append(getString(R.string.ua_adjusted, a.agent)).append('\n');
                if (!a.auth) {
                    sb.append(getString(R.string.login_refused));
                } else {
                    sb.append(getString(R.string.login_ok, a.status.isEmpty() ? getString(R.string.status_active) : a.status));
                    if (a.expires > 0) {
                        sb.append(getString(R.string.valid_until, DateFormat.getDateInstance().format(new Date(a.expires * 1000))));
                    }
                    if (a.maxConnections > 0) sb.append(getString(R.string.connections, a.activeConnections, a.maxConnections));
                }
                text = sb.toString();
            } catch (Exception e) {
                text = getString(R.string.error_prefix, Errors.text(this, e));
            }
            String t = text;
            main.post(() -> result.setText(t));
        });
    }

    private void confirm(String question, Runnable yes) {
        new AlertDialog.Builder(this).setMessage(question)
                .setPositiveButton(R.string.yes, (d, w) -> yes.run()).setNegativeButton(R.string.no, null).show();
    }

    // ======================================================================== building blocks

    private void title(int text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(26);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setPaddingRelative(px(8), px(24), px(8), px(10));
        root.addView(t);
    }

    /** A tappable row with a title and a dimmer line under it; buttons can be added to its end. */
    private LinearLayout row(String text, String sub) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.row_bg);
        row.setMinimumHeight(px(72));
        row.setPaddingRelative(px(16), px(8), px(8), px(8));
        row.setClickable(true);
        row.setFocusable(true);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView a = new TextView(this);
        a.setText(text);
        a.setTextSize(21);
        TextView b = new TextView(this);
        b.setText(sub);
        b.setTextSize(15);
        b.setTextColor(getColor(R.color.dim));
        texts.addView(a);
        texts.addView(b);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void button(LinearLayout row, int text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setOnClickListener(l);
        row.addView(b);
    }

    /** A blue "+ …" line under a section. */
    private void action(int text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(20);
        t.setTextColor(getColor(R.color.accent));
        t.setBackgroundResource(R.drawable.row_bg);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(px(60));
        t.setPaddingRelative(px(16), 0, px(16), 0);
        t.setOnClickListener(l);
        root.addView(t);
    }

    private TextView label(int text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(getColor(R.color.dim));
        t.setPadding(0, px(10), 0, 0);
        return t;
    }

    /** A one-line text field, kept out of autofill (editProfile() turns it back on for username and password). */
    private EditText field(int hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextSize(19);
        e.setSingleLine(true);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
        return e;
    }

    /** A padded vertical column for a dialog. */
    private LinearLayout column(View... views) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = px(22);
        l.setPaddingRelative(pad, px(8), pad, 0);
        for (View v : views) l.addView(v);
        return l;
    }

    /** A dialog body that scrolls when the keyboard leaves it too little room; a single view gets a column first. */
    private View wrap(View v) {
        ScrollView s = new ScrollView(this);
        s.addView(v instanceof LinearLayout ? v : column(v));
        return s;
    }

    private static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
