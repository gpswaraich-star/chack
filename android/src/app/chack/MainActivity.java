package app.chack;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity {
    private App app;
    private FrameLayout root;
    private boolean showingHistory;
    private String query = "";
    private final List<Object> rows = new ArrayList<>();  // Sections and Clips
    private final java.util.Set<String> openDays = new java.util.HashSet<>();
    private final Adapter adapter = new Adapter();
    private TextView status, empty, battery;
    private Switch shots;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        app = App.get(this);
        root = new FrameLayout(this);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, in) -> {
                Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        } else root.setFitsSystemWindows(true);
        getWindow().setStatusBarColor(getColor(R.color.bg));
        getWindow().setNavigationBarColor(getColor(R.color.bg));
        setContentView(root);
        boolean light = getResources().getBoolean(R.bool.light);
        if (Build.VERSION.SDK_INT >= 30) {
            int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            root.getWindowInsetsController().setSystemBarsAppearance(light ? bars : 0, bars);
        } else if (light) root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        show();
    }

    /** A heading that opens and closes the clips under it. */
    private static final class Section {
        final String id, title;
        final List<Clip> clips = new ArrayList<>();
        boolean open;
        Section(String id, String title) { this.id = id; this.title = title; }
    }

    private android.content.SharedPreferences look() { return getSharedPreferences("look", MODE_PRIVATE); }
    private static java.time.LocalDate day(double ms) {
        return java.time.Instant.ofEpochMilli((long) ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
    }

    private static String title(java.time.LocalDate d) {
        java.time.LocalDate now = java.time.LocalDate.now();
        if (d.equals(now)) return "Today";
        if (d.equals(now.minusDays(1))) return "Yesterday";
        return d.format(java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM")));
    }

    @Override protected void onStart() {
        super.onStart();
        openDays.clear();  // earlier days start closed; Pinned stays as it was left
        openDays.add(java.time.LocalDate.now().toString());
        app.onChange = this::update;
        if (shots != null) shots.setChecked(Screenshots.on(this));
        if (app.engine != null) { SyncService.start(this); if (app.nearby != null) app.nearby.nudge(); }
        update();
    }

    @Override protected void onStop() { super.onStop(); app.onChange = null; }

    @Override public void onWindowFocusChanged(boolean focus) {
        if (focus) app.sendClipboard(false, ok -> { if (ok) toast("Clipboard sent to your devices"); });
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (code == 1 && app.nearby != null) app.nearby.nudge();
        if (code != 2) return;
        boolean ok = Screenshots.allowed(this);
        Screenshots.set(this, ok);
        if (shots != null) shots.setChecked(ok);
        if (!ok) new AlertDialog.Builder(this)
                .setMessage("To send new screenshots by itself, Chack needs photo access set to “Allow all”. It only sends pictures from your Screenshots folder.")
                .setPositiveButton("Open settings", (d, w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))))
                .setNegativeButton("Not now", null).show();
    }

    private void update() {
        if ((app.engine != null) != showingHistory) show();
        if (showingHistory) refresh();
    }

    private void show() {
        root.removeAllViews();
        showingHistory = app.engine != null;
        root.addView(showingHistory ? history() : linkForm());
        if (showingHistory) {
            refresh();
            List<String> ask = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= 33) ask.add(Manifest.permission.POST_NOTIFICATIONS);
            if (Radio.supported(this)) ask.addAll(java.util.Arrays.asList(Radio.PERMISSIONS));
            if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 1);
        }
    }

    // --- Linking

    private View linkForm() {
        LinearLayout l = column(24);
        l.addView(text("Link this phone", 24, R.color.ink, true));
        l.addView(gap(text("Enter the same email and password as in Chack on your Mac or PC. For the first connection, keep them close together, on the same Wi-Fi if you can.", 16, R.color.dim, false), 6));
        EditText email = field("Email", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, View.AUTOFILL_HINT_EMAIL_ADDRESS);
        EditText pw = field("Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, View.AUTOFILL_HINT_PASSWORD);
        l.addView(gap(email, 20));
        l.addView(gap(pw, 8));
        TextView error = text("", 14, R.color.error, false);
        l.addView(gap(error, 8));
        Button go = new Button(this);
        go.setText("Link");
        go.setAllCaps(false);
        go.setTextColor(getColor(R.color.on_accent));
        go.setBackgroundTintList(ColorStateList.valueOf(getColor(R.color.accent)));
        l.addView(gap(go, 8));
        go.setOnClickListener(v -> {
            String e = email.getText().toString(), p = pw.getText().toString();
            String problem = !e.contains("@") ? "Enter your email address." : p.length() < 10 ? "The password has at least 10 characters." : null;
            error.setText(problem);
            if (problem != null) return;
            go.setEnabled(false);
            go.setText("Linking…");
            new Thread(() -> {
                try {
                    Vault keys = Vault.derive(e, p);
                    app.main.post(() -> { if (app.engine == null) app.link(e, keys); });
                } catch (java.security.GeneralSecurityException x) {
                    app.main.post(() -> { error.setText("This phone can't do the encryption needed: " + x.getMessage()); go.setEnabled(true); go.setText("Link"); });
                }
            }).start();
        });
        android.widget.ScrollView s = new android.widget.ScrollView(this);
        s.addView(l);
        return s;
    }

    // --- History

    private View history() {
        LinearLayout l = column(0);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(8), dp(4), 0);
        EditText search = field("Search clips", InputType.TYPE_CLASS_TEXT, null);
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { query = s.toString(); refresh(); }
        });
        top.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        TextView more = icon("⋮", "More options");
        more.setOnClickListener(this::menu);
        top.addView(more);
        l.addView(top);
        status = text("", 13, R.color.dim, false);
        status.setPadding(dp(20), dp(4), dp(20), dp(4));
        l.addView(status);
        shots = new Switch(this);
        shots.setText("Send new screenshots automatically");
        shots.setTextSize(16);
        shots.setTextColor(getColor(R.color.ink));
        shots.setMinHeight(dp(48));
        shots.setPadding(dp(20), 0, dp(20), 0);
        shots.setChecked(Screenshots.on(this));
        shots.setOnClickListener(v -> {
            if (shots.isChecked() && !Screenshots.allowed(this)) {
                shots.setChecked(false);
                requestPermissions(Build.VERSION.SDK_INT >= 34
                        ? new String[] {Screenshots.PERMISSION, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED}
                        : new String[] {Screenshots.PERMISSION}, 2);
            } else Screenshots.set(this, shots.isChecked());
        });
        l.addView(shots);
        battery = text("Android may pause syncing to save battery. Tap to allow it in the background.", 14, R.color.accent, false);
        battery.setPadding(dp(20), dp(10), dp(20), dp(10));
        battery.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))));
        l.addView(battery);
        FrameLayout body = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(dp(12), 0, dp(12), dp(16));
        list.setAdapter(adapter);
        empty = text("", 16, R.color.dim, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(32), 0, dp(32), 0);
        body.addView(list);
        body.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        l.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        return l;
    }

    private void refresh() {
        if (app.engine == null) return;
        rows.clear();
        String q = query.toLowerCase(Locale.getDefault());
        java.util.Map<String, Section> sections = new java.util.LinkedHashMap<>();
        Section pinned = new Section("pinned", "Pinned");
        for (Clip c : app.engine.clips()) {
            if (!c.text.toLowerCase(Locale.getDefault()).contains(q)) continue;
            java.time.LocalDate d = day(c.time);
            (c.pinned ? pinned : sections.computeIfAbsent(d.toString(), k -> new Section(k, title(d)))).clips.add(c);
        }
        List<Section> all = new ArrayList<>(sections.values());
        if (!pinned.clips.isEmpty()) all.add(0, pinned);
        for (Section s : all) {
            // While searching, everything that matches is shown.
            s.open = !q.isEmpty() || (s == pinned ? look().getBoolean("pinnedOpen", true) : openDays.contains(s.id));
            rows.add(s);
            if (s.open) rows.addAll(s.clips);
        }
        adapter.notifyDataSetChanged();
        boolean mismatch = app.nearby != null && app.nearby.other;
        status.setText(app.engine.connected() ? (app.engine.viaBluetooth() ? "Connected to your computer over Bluetooth" : "Connected to your computer over Wi-Fi")
                : mismatch ? "Found a computer, but its Chack email or password is different. If you changed it there, tap ⋮ and Change password." : "Looking for your computer…");
        empty.setText(query.isEmpty() ? "Nothing copied yet. Copy some text on your computer and it shows up here." : "No clips match “" + query + "”");
        battery.setVisibility(getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()) ? View.GONE : View.VISIBLE);
    }

    private void menu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        m.getMenu().add(app.email()).setEnabled(false);
        m.getMenu().add("Clear recent clips").setOnMenuItemClickListener(i -> {
            new AlertDialog.Builder(this).setMessage("Clear recent clips on all your devices? Pinned clips stay.")
                    .setPositiveButton("Clear", (d, w) -> { if (app.engine != null) app.engine.clearRecent(); })
                    .setNegativeButton("Cancel", null).show();
            return true;
        });
        m.getMenu().add("Change password").setOnMenuItemClickListener(i -> {
            @SuppressWarnings("deprecation")
            Intent owner = getSystemService(android.app.KeyguardManager.class).createConfirmDeviceCredentialIntent("Change the Chack password", null);
            if (owner == null) changePassword(); else startActivityForResult(owner, 3);  // null: this phone has no screen lock
            return true;
        });
        m.getMenu().add("Unlink this phone").setOnMenuItemClickListener(i -> {
            new AlertDialog.Builder(this).setMessage("Unlink this phone and erase its clip history? Your other devices keep theirs.")
                    .setPositiveButton("Unlink", (d, w) -> app.unlink()).setNegativeButton("Cancel", null).show();
            return true;
        });
        m.show();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) { if (code == 3 && result == RESULT_OK) changePassword(); }

    private void changePassword() {
        LinearLayout l = column(20);
        l.addView(text("Enter the same new password as on your computer. Your clips and pins stay.", 16, R.color.dim, false));
        EditText pw = field("New password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, View.AUTOFILL_HINT_PASSWORD);
        l.addView(gap(pw, 8));
        new AlertDialog.Builder(this).setTitle("Change password").setView(l).setNegativeButton("Cancel", null).setPositiveButton("Change", (d, w) -> {
            String p = pw.getText().toString();
            if (p.length() < 10) { toast("The password has at least 10 characters."); return; }
            toast("Changing…");
            app.changePassword(p, ok -> toast(ok ? "Password changed" : "That didn't work. The old password still applies."));
        }).show();
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i) instanceof Clip ? 1 : 0; }
        @Override public boolean isEnabled(int i) { return false; }

        @Override public View getView(int pos, View old, ViewGroup parent) {
            if (!(rows.get(pos) instanceof Clip)) {
                Section s = (Section) rows.get(pos);
                TextView h = old != null ? (TextView) old : text("", 15, R.color.dim, true);
                h.setPadding(dp(8), dp(12), dp(8), dp(12));
                h.setMinHeight(dp(48));
                h.setGravity(Gravity.CENTER_VERTICAL);
                h.setText((s.open ? "▾  " : "▸  ") + s.title + "  (" + s.clips.size() + ")");
                h.setContentDescription(s.title + ", " + s.clips.size() + " clips, " + (s.open ? "open" : "closed"));
                h.setOnClickListener(v -> {
                    if (!query.isEmpty()) return;
                    if (s.id.equals("pinned")) look().edit().putBoolean("pinnedOpen", !s.open).apply();
                    else if (!openDays.remove(s.id)) openDays.add(s.id);
                    refresh();
                });
                return h;
            }
            Clip c = (Clip) rows.get(pos);
            LinearLayout wrap = old != null ? (LinearLayout) old : row();
            LinearLayout card = (LinearLayout) wrap.getChildAt(0);
            ImageView pic = (ImageView) card.getChildAt(0);
            pic.setVisibility(c.isImage() ? View.VISIBLE : View.GONE);
            pic.setImageBitmap(null);
            if (c.isImage() && c.thumb != null) try {
                byte[] t = java.util.Base64.getDecoder().decode(c.thumb);
                pic.setImageBitmap(BitmapFactory.decodeByteArray(t, 0, t.length));
            } catch (IllegalArgumentException ignored) { }
            LinearLayout words = (LinearLayout) card.getChildAt(1);
            ((TextView) words.getChildAt(0)).setText(c.text.substring(0, Math.min(300, c.text.length())).trim());
            CharSequence when = DateUtils.getRelativeTimeSpanString((long) c.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            ((TextView) words.getChildAt(1)).setText((c.deviceId.equals(app.engine.deviceId) ? "This phone" : c.device) + " · " + when);
            String link = c.link();
            View open = card.getChildAt(2);
            open.setVisibility(link == null ? View.GONE : View.VISIBLE);
            open.setOnClickListener(v -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link))); }
                catch (android.content.ActivityNotFoundException e) { toast("No app here can open that link."); }
            });
            TextView pin = (TextView) card.getChildAt(3);
            pin.setText(c.pinned ? "★" : "☆");
            pin.setTextColor(getColor(c.pinned ? R.color.accent : R.color.dim));
            pin.setContentDescription(c.pinned ? "Unpin" : "Pin");
            pin.setOnClickListener(v -> { if (app.engine != null) app.engine.setPinned(c, !c.pinned); });
            card.setOnClickListener(v -> {
                if (!app.copy(c)) toast("Couldn't copy that.");
                else if (Build.VERSION.SDK_INT < 33) toast("Copied");  // newer Android shows its own
            });
            card.setOnLongClickListener(v -> {
                PopupMenu m = new PopupMenu(MainActivity.this, v);
                m.getMenu().add("Delete on all devices").setOnMenuItemClickListener(i -> { if (app.engine != null) app.engine.delete(c); return true; });
                m.show();
                return true;
            });
            return wrap;
        }

        private LinearLayout row() {
            LinearLayout wrap = new LinearLayout(MainActivity.this);
            wrap.setPadding(0, dp(4), 0, dp(4));
            LinearLayout card = new LinearLayout(MainActivity.this);
            card.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(getColor(R.color.card));
            shape.setCornerRadius(dp(12));
            card.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 128, 128, 128)), shape, null));
            ImageView pic = new ImageView(MainActivity.this);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(56), dp(72));
            size.setMargins(dp(12), dp(10), 0, dp(10));
            card.addView(pic, size);
            LinearLayout words = new LinearLayout(MainActivity.this);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(dp(14), dp(12), 0, dp(12));
            TextView body = text("", 16, R.color.ink, false);
            body.setMaxLines(3);
            body.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(body);
            words.addView(gap(text("", 13, R.color.dim, false), 4));
            card.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            TextView open = icon("↗", "Open link");
            open.setTextColor(getColor(R.color.accent));
            card.addView(open);
            card.addView(icon("☆", "Pin"));
            wrap.addView(card, new LinearLayout.LayoutParams(-1, -2));
            return wrap;
        }
    }

    // --- Small view helpers

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private LinearLayout column(int pad) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(pad), dp(pad), dp(pad), dp(pad));
        return l;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(getColor(color));
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView icon(String s, String label) {
        TextView t = text(s, 22, R.color.dim, false);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(48));
        t.setMinHeight(dp(48));
        t.setContentDescription(label);
        return t;
    }

    private EditText field(String hint, int type, String autofill) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        if (autofill != null) e.setAutofillHints(autofill);
        return e;
    }

    private View gap(View v, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        v.setLayoutParams(p);
        return v;
    }
}
