package com.localsend.nativeclient;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Select files": apps, media, files / folders and text, with a search button, a
 * "Selected (N)" sheet and Send (device picker, or straight to the chat's device).
 */
public final class SendActivity extends BaseActivity {

    public static final String EXTRA_TAB = "tab";
    public static final String EXTRA_TARGET = "target";
    public static final String EXTRA_TEXT = "text";
    public static final String EXTRA_PICK_FOLDER = "pickFolder";

    public static final int TAB_APPS = 0;
    public static final int TAB_MEDIA = 1;
    public static final int TAB_FILES = 2;
    public static final int TAB_TEXT = 3;

    private static final int REQ_PICK_FILES = 1;
    private static final int REQ_PICK_FOLDER = 3;
    

    private String targetKey;
    private int tab = TAB_APPS;
    private String query = "";

    private LinearLayout barHolder;
    private final TextView[] tabLabels = new TextView[4];
    private final View[] tabLines = new View[4];
    private FrameLayout body;
    private LinearLayout bottomBar;
    private TextView selectedBtn;
    private TextView sendBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        targetKey = in.getStringExtra(EXTRA_TARGET);
        tab = in.getIntExtra(EXTRA_TAB, TAB_APPS);
        if (savedInstanceState != null) tab = savedInstanceState.getInt("tab", tab);

        LinearLayout root = root();
        barHolder = Ui.vbox(this);
        root.addView(barHolder);
        showTitleBar();
        root.addView(buildTabs());
        body = new FrameLayout(this);
        root.addView(body, Ui.lp(Ui.MATCH, 0, 1f));
        root.addView(buildBottomBar());
        setContentView(root);

        String text = in.getStringExtra(EXTRA_TEXT);
        if (text != null) tab = TAB_TEXT;
        showTab(tab);
        if (text != null && textField != null) textField.setText(text);
        if (savedInstanceState == null && in.getBooleanExtra(EXTRA_PICK_FOLDER, false)) pickFolder();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        thumbs.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (searching) {
            closeSearch();
            return;
        }
        if (tab == TAB_FILES && cwd != null && storageRoot != null && !cwd.equals(storageRoot)) {
            File up = cwd.getParentFile();
            if (up != null) {
                openDir(up);
                return;
            }
        }
        super.onBackPressed();
    }

    private String targetName() {
        MessageStore.Conversation c = Hub.get().store.get(targetKey);
        return c != null ? c.alias : null;
    }

    // ------------------------------------------------------------------ top bar + search

    private boolean searching;
    private EditText searchField;

    private void showTitleBar() {
        searching = false;
        barHolder.removeAllViews();
        String name = targetName();
        barHolder.addView(topBar(name != null ? L.s(R.string.send_to_name, name) : L.s(R.string.select_files), true,
                actionIcon(R.drawable.ic_search, v -> openSearch())));
    }

    private void openSearch() {
        searching = true;
        barHolder.removeAllViews();
        LinearLayout bar = Ui.hbox(this);
        Ui.pad(bar, 4, 8, 8, 8);
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, p.onSurface, v -> closeSearch()));
        searchField = Ui.field(this, L.s(tab == TAB_APPS ? R.string.search_apps : tab == TAB_MEDIA ? R.string.search_media
                : R.string.search_folder));
        searchField.setText(query);
        searchField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.getDefault());
                applyFilter();
            }
        });
        bar.addView(searchField, Ui.lp(0, Ui.WRAP, 1f));
        barHolder.addView(bar);
        searchField.requestFocus();
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(searchField, 0);
    }

    private void closeSearch() {
        if (searchField != null) {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(searchField.getWindowToken(), 0);
        }
        query = "";
        showTitleBar();
        applyFilter();
    }

    private boolean matches(String s) {
        return query.isEmpty() || (s != null && s.toLowerCase(Locale.getDefault()).contains(query));
    }

    private void applyFilter() {
        if (tab == TAB_APPS) filterApps();
        else if (tab == TAB_MEDIA) filterMedia();
        else if (tab == TAB_FILES) filterFiles();
    }

    // ------------------------------------------------------------------ tabs

    private View buildTabs() {
        LinearLayout tabs = Ui.hbox(this);
        String[] labels = {L.s(R.string.tab_apps), L.s(R.string.tab_media), L.s(R.string.tab_files),
                L.s(R.string.tab_text)};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout t = Ui.vbox(this);
            t.setGravity(Gravity.CENTER_HORIZONTAL);
            tabLabels[i] = Ui.oneLine(Ui.bold(this, labels[i], 14, p.onSurfaceVariant));
            tabLabels[i].setGravity(Gravity.CENTER);
            Ui.pad(tabLabels[i], 4, 12, 4, 10);
            t.addView(tabLabels[i], Ui.lp(Ui.MATCH, Ui.WRAP));
            tabLines[i] = new View(this);
            t.addView(tabLines[i], Ui.lp(Ui.dp(this, 40), Ui.dp(this, 3)));
            Ui.clickable(t, Color.TRANSPARENT, 0, v -> showTab(idx));
            tabs.addView(t, Ui.lp(0, Ui.WRAP, 1f));
        }
        LinearLayout wrap = Ui.vbox(this);
        wrap.addView(tabs);
        View div = new View(this);
        div.setBackgroundColor(p.outlineVariant);
        wrap.addView(div, Ui.lp(Ui.MATCH, Math.max(1, Ui.dp(this, 1) / 2)));
        return wrap;
    }

    private void showTab(int t) {
        tab = t;
        for (int i = 0; i < 4; i++) {
            boolean on = i == t;
            tabLabels[i].setTextColor(on ? p.primary : p.onSurfaceVariant);
            Ui.setBg(tabLines[i], on ? Ui.rounded(this, p.primary, 2) : null);
        }
        if (searching) closeSearch();
        body.removeAllViews();
        switch (t) {
            case TAB_APPS: body.addView(buildApps()); break;
            case TAB_MEDIA: body.addView(buildMedia()); break;
            case TAB_FILES: body.addView(buildFiles()); break;
            default: body.addView(buildText()); break;
        }
        updateBottomBar();
    }

    // ------------------------------------------------------------------ bottom bar / selection

    private View buildBottomBar() {
        bottomBar = Ui.hbox(this);
        bottomBar.setBackgroundColor(p.surfaceContainer);
        Ui.pad(bottomBar, 16, 10, 16, 12);
        // Send is the main action: it gets the larger share of the row.
        selectedBtn = Ui.oneLine(Ui.button(this, "", Ui.BTN_TONAL, v -> showSelection()));
        bottomBar.addView(selectedBtn, Ui.lp(0, Ui.WRAP, 1f));
        bottomBar.addView(new View(this), Ui.lp(Ui.dp(this, 12), 1));
        sendBtn = Ui.oneLine(Ui.button(this, L.s(R.string.send), Ui.BTN_FILLED, v -> sendSelection()));
        sendBtn.setCompoundDrawablePadding(Ui.dp(this, 8));
        bottomBar.addView(sendBtn, Ui.lp(0, Ui.WRAP, 1.6f));
        return bottomBar;
    }

    private void updateBottomBar() {
        int n = Hub.Selection.count();
        long size = Hub.Selection.knownSize();
        selectedBtn.setText(L.s(R.string.selected_n, n) + (size > 0 ? " · " + Ui.size(size) : ""));
        Ui.setEnabled(sendBtn, n > 0);
        Ui.setEnabled(selectedBtn, n > 0);
        bottomBar.setVisibility(tab == TAB_TEXT ? View.GONE : View.VISIBLE);
    }

    private void selectionChanged() {
        updateBottomBar();
        if (appAdapter != null) appAdapter.notifyDataSetChanged();
        if (mediaAdapter != null) mediaAdapter.notifyDataSetChanged();
        if (fileAdapter != null) fileAdapter.notifyDataSetChanged();
    }

    static int kindOf(Models.OutboxItem it) {
        switch (it.type) {
            case Models.OutboxItem.TYPE_APP: return FileKinds.APK;
            case Models.OutboxItem.TYPE_FOLDER: return FileKinds.FOLDER;
            case Models.OutboxItem.TYPE_TEXT: return FileKinds.DOCUMENT;
            default: return FileKinds.of(it.displayName(), it.mime);
        }
    }

    private void showSelection() {
        final LinearLayout list = Ui.vbox(this);
        final Dialog[] d = new Dialog[1];
        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            for (final Models.OutboxItem it : Hub.Selection.list()) {
                LinearLayout row = Ui.hbox(this);
                Ui.pad(row, 24, 6, 12, 6);
                int kind = kindOf(it);
                android.graphics.drawable.Drawable appIcon = it.type == Models.OutboxItem.TYPE_APP
                        ? appIcon(it.packageName) : null;
                if (appIcon != null) {
                    ImageView iv = new ImageView(this);
                    iv.setImageDrawable(appIcon);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    row.addView(iv, Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
                } else {
                    row.addView(Ui.circleIcon(this, FileKinds.icon(kind), Palette.alpha(FileKinds.tint(kind), 40),
                            FileKinds.tint(kind), 40, 22));
                }
                LinearLayout txt = Ui.vbox(this);
                Ui.pad(txt, 16, 0, 8, 0);
                txt.addView(Ui.oneLine(Ui.text(this, it.displayName(), 15, p.onSurface)));
                String sub = it.type == Models.OutboxItem.TYPE_FOLDER ? L.s(R.string.kind_folder)
                        : it.type == Models.OutboxItem.TYPE_APP ? L.s(R.string.kind_app)
                                + (it.size > 0 ? " · " + Ui.size(it.size) : "")
                                + (it.obbSize > 0 ? " · " + L.s(R.string.with_obb) : "")
                        : it.size >= 0 ? Ui.size(it.size) : "";
                if (!sub.isEmpty()) txt.addView(Ui.text(this, sub, 12, p.onSurfaceVariant));
                row.addView(txt, Ui.lp(0, Ui.WRAP, 1f));
                row.addView(Ui.iconButton(this, R.drawable.ic_close, p.onSurfaceVariant, v -> {
                    Hub.Selection.remove(it.key());
                    selectionChanged();
                    if (Hub.Selection.count() == 0) d[0].dismiss();
                    else render[0].run();
                }));
                list.addView(row);
            }
        };
        render[0].run();
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        LinearLayout box = Ui.vbox(this);
        int max = getResources().getDisplayMetrics().heightPixels / 2;
        box.addView(sv, Ui.lp(Ui.MATCH, Math.min(max, Ui.dp(this, 64) * Math.max(1, Hub.Selection.count()))));
        box.addView(Ui.buttonRow(this,
                Ui.button(this, L.s(R.string.clear_all), Ui.BTN_TEXT, v -> {
                    Hub.Selection.clear();
                    selectionChanged();
                    d[0].dismiss();
                }),
                Ui.button(this, L.s(R.string.done), Ui.BTN_FILLED, v -> d[0].dismiss())));
        d[0] = Ui.sheet(this, L.s(R.string.selected), box);
        d[0].show();
    }

    /** Icon of an installed app (from the loaded list when possible), or null. */
    private android.graphics.drawable.Drawable appIcon(String pkg) {
        for (Models.AppEntry e : apps) if (e.packageName.equals(pkg)) return e.icon;
        try {
            return getPackageManager().getApplicationIcon(pkg);
        } catch (Exception e) {
            return null;
        }
    }

    private void sendSelection() {
        final List<Models.OutboxItem> items = Hub.Selection.list();
        if (items.isEmpty()) {
            Ui.toast(this, L.s(R.string.select_first));
            return;
        }
        deliver(items);
    }

    /** Sends to the chat's device, or asks for one; then shows the conversation. */
    private void deliver(final List<Models.OutboxItem> items) {
        MessageStore.Conversation target = Hub.get().store.get(targetKey);
        if (target != null) {
            Models.DiscoveredDevice d = Hub.get().deviceFor(target);
            if (d != null) {
                Hub.get().send(d, items);
                Hub.Selection.clear();
                finish();
                return;
            }
        }
        pickDevice(dev -> {
            MessageStore.Conversation c = Hub.get().send(dev, items);
            Hub.Selection.clear();
            openChat(c.key);
            finish();
        });
    }

    // ------------------------------------------------------------------ common bits

    private HorizontalScrollView chips(View... chips) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = Ui.hbox(this);
        Ui.pad(row, 12, 8, 12, 8);
        for (View c : chips) {
            LinearLayout.LayoutParams lp = Ui.lp(Ui.WRAP, Ui.dp(this, 34));
            Ui.marginEnd(lp, Ui.dp(this, 8));
            row.addView(c, lp);
        }
        hs.addView(row);
        return hs;
    }

    private TextView chip(String label, boolean on, int icon, View.OnClickListener l) {
        TextView t = Ui.text(this, label, 13, on ? p.onSecondaryContainer : p.onSurfaceVariant);
        t.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(t, 14, 0, 14, 0);
        if (icon != 0) {
            android.graphics.drawable.Drawable d = getResources().getDrawable(icon);
            d = d.mutate();
            d.setColorFilter(on ? p.onSecondaryContainer : p.primary, android.graphics.PorterDuff.Mode.SRC_IN);
            int s = Ui.dp(this, 18);
            d.setBounds(0, 0, s, s);
            t.setCompoundDrawables(d, null, null, null);
            t.setCompoundDrawablePadding(Ui.dp(this, 6));
        }
        Ui.clickable(t, on ? p.secondaryContainer : Color.TRANSPARENT, 10, l);
        if (!on) {
            android.graphics.drawable.GradientDrawable b = Ui.outlined(this, Color.TRANSPARENT, p.outlineVariant, 10);
            if (Build.VERSION.SDK_INT < 21) Ui.setBg(t, b);
            else t.setBackground(new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[]{b, t.getBackground()}));
        }
        return t;
    }

    private static void plainList(AbsListView l) {
        l.setSelector(new ColorDrawable(Color.TRANSPARENT));
        l.setCacheColorHint(Color.TRANSPARENT);
        l.setClipToPadding(false);
    }

    /** Check badge drawn on selected tiles. */
    private View checkBadge(boolean on) {
        FrameLayout f = Ui.circleIcon(this, R.drawable.ic_check, on ? p.primary : Palette.alpha(Color.BLACK, 60),
                on ? p.onPrimary : Color.TRANSPARENT, 24, 16);
        if (!on) {
            android.graphics.drawable.GradientDrawable g = Ui.oval(Palette.alpha(Color.BLACK, 50));
            g.setStroke(Ui.dp(this, 2), Color.WHITE);
            Ui.setBg(f, g);
        }
        return f;
    }

        /** Re-renders Media / Files when access changed while we were away (system dialog or Settings). */
    private String accessState;

    private String accessState() {
        return mediaAllowed() + "/" + allFilesAccess();
    }

    @Override
    protected void onResume() {
        super.onResume();
        String now = accessState();
        if (accessState != null && !now.equals(accessState) && (tab == TAB_MEDIA || tab == TAB_FILES)) showTab(tab);
        accessState = now;
    }

    /** Android 11+: "All files access" lets the Files tab list every file (and app OBB folders). */
    @android.annotation.TargetApi(30)
    private boolean allFilesAccess() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    @android.annotation.TargetApi(30)
    private void requestAllFiles() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception e2) {
                openAppSettings();
            }
        }
    }

    private boolean hasPermission(String perm) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO",
                    "android.permission.READ_MEDIA_AUDIO"};
        }
        return new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean mediaAllowed() {
        for (String perm : mediaPermissions()) if (hasPermission(perm)) return true;
        return false;
    }

        /** Media tab: runtime permission (opens Settings when Android won't ask again). */
    private void requestMedia() {
        requestPerms(() -> {
            accessState = accessState();
            showTab(tab);
        }, mediaPermissions());
    }

    /** Files tab: all-files access on Android 11+, the storage permission before. */
    private void requestFiles() {
        if (Build.VERSION.SDK_INT >= 30) requestAllFiles();
        else requestMedia();
    }

    // ------------------------------------------------------------------ Apps

    private final List<Models.AppEntry> apps = new ArrayList<>();
    private final List<Models.AppEntry> shownApps = new ArrayList<>();
    private boolean showSystem;
    private boolean appsLoaded;
    private int appsGen;
    private AppAdapter appAdapter;
    private GridView appsGrid;
    private TextView appsEmpty;
    private int appIconPx;

    private View buildApps() {
        LinearLayout col = Ui.vbox(this);
        col.addView(chips(chip(L.s(R.string.system_apps), showSystem, showSystem ? R.drawable.ic_check : 0, v -> {
            showSystem = !showSystem;
            apps.clear();
            appsLoaded = false;
            showTab(TAB_APPS);
        })));
        FrameLayout frame = new FrameLayout(this);
        appsGrid = new GridView(this);
        plainList(appsGrid);
        Ui.pad(appsGrid, 8, 0, 8, 8);
        appsGrid.setVerticalSpacing(Ui.dp(this, 4));
        appAdapter = new AppAdapter();
        appsGrid.setAdapter(appAdapter);
        appsGrid.setOnItemClickListener((parent, view, position, id) -> {
            Models.AppEntry e = shownApps.get(position);
            Models.OutboxItem it = new Models.OutboxItem(Models.OutboxItem.TYPE_APP, null, e.packageName, e.label);
            it.size = e.size + e.obbSize;
            it.obbSize = e.obbSize;
            it.mime = "application/vnd.android.package-archive";
            Hub.Selection.toggle(it);
            selectionChanged();
        });
        frame.addView(appsGrid);
        appsEmpty = Ui.body(this, L.s(R.string.loading_apps));
        appsEmpty.setGravity(Gravity.CENTER);
        frame.addView(appsEmpty, new FrameLayout.LayoutParams(Ui.MATCH, Ui.dp(this, 120), Gravity.TOP));
        col.addView(frame, Ui.lp(Ui.MATCH, 0, 1f));
        appsGrid.getViewTreeObserver().addOnGlobalLayoutListener(() -> fitColumns(appsGrid, 4, 100));
        if (!appsLoaded) loadApps();
        else filterApps();
        return col;
    }

    /** At least {@code min} columns, ~1 per {@code cellDp}; cells always span the full width. */
    private void fitColumns(GridView g, int min, int cellDp) {
        int width = g.getWidth() - g.getPaddingLeft() - g.getPaddingRight();
        if (width <= 0 || (g.getTag() != null && (Integer) g.getTag() == width)) return;
        g.setTag(width);
        float d = getResources().getDisplayMetrics().density;
        int cols = Math.max(min, (int) (width / d / cellDp));
        int spacing = Math.round(4 * d);
        int colWidth = Math.max(1, (width - spacing * (cols - 1)) / cols);
        g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        g.setHorizontalSpacing(spacing);
        g.setColumnWidth(colWidth);
        g.setNumColumns(cols);
        if (g == appsGrid) {
            appIconPx = (int) Math.max(44 * d, Math.min(64 * d, colWidth * 0.5f));
            if (appAdapter != null) appAdapter.notifyDataSetChanged();
        }
    }

    private void loadApps() {
        final boolean sys = showSystem;
        final int gen = ++appsGen;
        new Thread(() -> {
            final List<Models.AppEntry> list = ApkUtils.getInstalledApps(SendActivity.this, sys);
            runOnUiThread(() -> {
                if (gen != appsGen || isFinishing()) return;
                apps.clear();
                apps.addAll(list);
                appsLoaded = true;
                filterApps();
            });
        }, "load-apps").start();
    }

    private void filterApps() {
        if (appAdapter == null) return;
        shownApps.clear();
        for (Models.AppEntry e : apps) if (matches(e.label) || matches(e.packageName)) shownApps.add(e);
        appAdapter.notifyDataSetChanged();
        if (appsEmpty != null) {
            appsEmpty.setVisibility(shownApps.isEmpty() ? View.VISIBLE : View.GONE);
            appsEmpty.setText(!appsLoaded ? L.s(R.string.loading_apps) : apps.isEmpty() ? L.s(R.string.no_apps)
                : L.s(R.string.no_match, query));
        }
    }

    private final class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return shownApps.size(); }
        @Override public Object getItem(int i) { return shownApps.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Models.AppEntry e = shownApps.get(position);
            boolean on = Hub.Selection.has("app:" + e.packageName);
            LinearLayout cell = Ui.vbox(SendActivity.this);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            Ui.pad(cell, 4, 10, 4, 8);
            Ui.setBg(cell, on ? Ui.rounded(SendActivity.this, p.secondaryContainer, 18) : null);
            FrameLayout iconBox = new FrameLayout(SendActivity.this);
            int px = appIconPx > 0 ? appIconPx : Ui.dp(SendActivity.this, 52);
            ImageView iv = new ImageView(SendActivity.this);
            iv.setImageDrawable(e.icon);
            iconBox.addView(iv, new FrameLayout.LayoutParams(px, px, Gravity.CENTER));
            if (on) {
                iconBox.addView(checkBadge(true), new FrameLayout.LayoutParams(Ui.dp(SendActivity.this, 22),
                        Ui.dp(SendActivity.this, 22), Gravity.TOP | Gravity.END));
            }
            cell.addView(iconBox, Ui.lp(px + Ui.dp(SendActivity.this, 12), px + Ui.dp(SendActivity.this, 6)));
            TextView label = Ui.oneLine(Ui.text(SendActivity.this, e.label, 12, p.onSurface));
            label.setGravity(Gravity.CENTER);
            Ui.pad(label, 0, 4, 0, 0);
            cell.addView(label, Ui.lp(Ui.MATCH, Ui.WRAP));
            String info = Ui.size(e.size + e.obbSize) + (e.split ? " · " + L.s(R.string.split) : "");
            TextView size = Ui.oneLine(Ui.text(SendActivity.this, info, 10, p.onSurfaceVariant));
            size.setGravity(Gravity.CENTER);
            if (e.obbCount > 0) {
                // Expansion files go along automatically: say so with a small "OBB" chip.
                LinearLayout line = Ui.hbox(SendActivity.this);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.addView(size, Ui.lp(Ui.WRAP, Ui.WRAP));
                TextView obb = Ui.bold(SendActivity.this, L.s(R.string.obb), 9, p.onTertiaryContainer);
                Ui.setBg(obb, Ui.rounded(SendActivity.this, p.tertiaryContainer, 6));
                Ui.pad(obb, 4, 0, 4, 0);
                LinearLayout.LayoutParams ol = Ui.lp(Ui.WRAP, Ui.WRAP);
                Ui.marginStart(ol, Ui.dp(SendActivity.this, 4));
                line.addView(obb, ol);
                cell.addView(line, Ui.lp(Ui.WRAP, Ui.WRAP));
                return cell;
            }
            cell.addView(size, Ui.lp(Ui.MATCH, Ui.WRAP));
            return cell;
        }
    }

    // ------------------------------------------------------------------ Media

    private static final class MediaItem {
        long id;
        int type; // MediaStore.Files.FileColumns.MEDIA_TYPE_*
        String name;
        long size;
        String mime;
        Uri uri;
    }

    private final List<MediaItem> media = new ArrayList<>();
    private final List<MediaItem> shownMedia = new ArrayList<>();
    private int mediaFilter; // 0 all, 1 photos, 2 videos, 3 audio
    private boolean mediaLoaded;
    private MediaAdapter mediaAdapter;
    private GridView mediaGrid;
    private final ExecutorService thumbs = Executors.newFixedThreadPool(3);
    private final LruCache<Long, Bitmap> thumbCache = new LruCache<Long, Bitmap>(
            (int) Math.min(32L << 20, Runtime.getRuntime().maxMemory() / 8)) {
        @Override
        protected int sizeOf(Long key, Bitmap value) {
            return value.getRowBytes() * value.getHeight();
        }
    };

    private View buildMedia() {
        LinearLayout col = Ui.vbox(this);
        String[] names = {L.s(R.string.filter_all), L.s(R.string.filter_photos), L.s(R.string.filter_videos),
                L.s(R.string.filter_audio)};
        View[] cs = new View[5];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            cs[i] = chip(names[i], mediaFilter == i, 0, v -> {
                mediaFilter = idx;
                showTab(TAB_MEDIA);
            });
        }
        cs[4] = chip(L.s(R.string.system_picker), false, R.drawable.ic_image, v -> pickContent(
                mediaFilter == 3 ? "audio/*" : mediaFilter == 2 ? "video/*" : mediaFilter == 1 ? "image/*" : "*/*"));
        col.addView(chips(cs));
        mediaAdapter = null;
        if (!mediaAllowed()) {
            LinearLayout e = Ui.vbox(this);
            e.setGravity(Gravity.CENTER_HORIZONTAL);
            e.addView(emptyState(R.drawable.ic_image, L.s(R.string.see_media),
                    L.s(R.string.see_media_text)));
            e.addView(Ui.button(this, L.s(R.string.allow_access), Ui.BTN_FILLED, v -> requestMedia()));
            col.addView(Ui.scroll(this, e), Ui.lp(Ui.MATCH, 0, 1f));
            return col;
        }
        mediaGrid = new GridView(this);
        plainList(mediaGrid);
        Ui.pad(mediaGrid, 4, 0, 4, 4);
        mediaGrid.setVerticalSpacing(Ui.dp(this, 4));
        mediaAdapter = new MediaAdapter();
        mediaGrid.setAdapter(mediaAdapter);
        mediaGrid.setOnItemClickListener((parent, view, position, id) -> {
            MediaItem m = shownMedia.get(position);
            Hub.Selection.toggle(Models.OutboxItem.forUri(m.uri.toString(), m.name, m.size, m.mime));
            selectionChanged();
        });
        mediaGrid.getViewTreeObserver().addOnGlobalLayoutListener(() -> fitColumns(mediaGrid, 3, 110));
        col.addView(mediaGrid, Ui.lp(Ui.MATCH, 0, 1f));
        if (!mediaLoaded) loadMedia();
        else filterMedia();
        return col;
    }

    private void loadMedia() {
        mediaLoaded = true;
        new Thread(() -> {
            final List<MediaItem> list = new ArrayList<>();
            Cursor c = null;
            try {
                Uri files = MediaStore.Files.getContentUri("external");
                String[] proj = {MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE,
                        MediaStore.Files.FileColumns.MEDIA_TYPE};
                String sel = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN ("
                        + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE + ","
                        + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ","
                        + MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO + ")";
                c = getContentResolver().query(files, proj, sel, null,
                        MediaStore.MediaColumns.DATE_ADDED + " DESC");
                while (c != null && c.moveToNext() && list.size() < 5000) {
                    MediaItem m = new MediaItem();
                    m.id = c.getLong(0);
                    m.name = c.getString(1);
                    m.size = c.isNull(2) ? -1 : c.getLong(2);
                    m.mime = c.getString(3);
                    m.type = c.getInt(4);
                    if (m.name == null) m.name = "media-" + m.id;
                    Uri base = m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                            ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                            : m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO
                            ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                            : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                    m.uri = ContentUris.withAppendedId(base, m.id);
                    list.add(m);
                }
            } catch (Exception e) {
                android.util.Log.w("SendActivity", "media query: " + e);
            } finally {
                if (c != null) c.close();
            }
            runOnUiThread(() -> {
                if (isFinishing()) return;
                media.clear();
                media.addAll(list);
                filterMedia();
            });
        }, "load-media").start();
    }

    private void filterMedia() {
        if (mediaAdapter == null) return;
        shownMedia.clear();
        for (MediaItem m : media) {
            boolean typeOk = mediaFilter == 0
                    || (mediaFilter == 1 && m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE)
                    || (mediaFilter == 2 && m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
                    || (mediaFilter == 3 && m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO);
            if (typeOk && matches(m.name)) shownMedia.add(m);
        }
        mediaAdapter.notifyDataSetChanged();
    }

    @SuppressWarnings("deprecation")
    private Bitmap loadThumb(MediaItem m) {
        try {
            if (Build.VERSION.SDK_INT >= 29) return loadThumb29(m);
            if (m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) {
                return MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(), m.id,
                        MediaStore.Video.Thumbnails.MINI_KIND, null);
            }
            if (m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE) {
                return MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), m.id,
                        MediaStore.Images.Thumbnails.MINI_KIND, null);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    @android.annotation.TargetApi(29)
    private Bitmap loadThumb29(MediaItem m) throws java.io.IOException {
        int px = Ui.dp(this, 160);
        return getContentResolver().loadThumbnail(m.uri, new android.util.Size(px, px), null);
    }

    /** Square cell. */
    private static final class SquareFrame extends FrameLayout {
        SquareFrame(Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec);
        }
    }

    private final class MediaAdapter extends BaseAdapter {
        @Override public int getCount() { return shownMedia.size(); }
        @Override public Object getItem(int i) { return shownMedia.get(i); }
        @Override public long getItemId(int i) { return shownMedia.get(i).id; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final MediaItem m = shownMedia.get(position);
            boolean on = Hub.Selection.has("uri:" + m.uri);
            final SquareFrame cell = new SquareFrame(SendActivity.this);
            cell.setBackgroundColor(p.surfaceContainerHigh);
            final ImageView iv = new ImageView(SendActivity.this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cell.addView(iv, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
            if (m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO) {
                LinearLayout a = Ui.vbox(SendActivity.this);
                a.setGravity(Gravity.CENTER);
                Ui.pad(a, 6, 6, 6, 6);
                a.addView(Ui.icon(SendActivity.this, R.drawable.ic_music, FileKinds.tint(FileKinds.AUDIO), 32));
                TextView t = Ui.text(SendActivity.this, m.name, 11, p.onSurface);
                t.setMaxLines(2);
                t.setGravity(Gravity.CENTER);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                a.addView(t);
                cell.addView(a, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
            } else {
                iv.setTag(m.id);
                Bitmap b = thumbCache.get(m.id);
                if (b != null) {
                    iv.setImageBitmap(b);
                } else {
                    final java.util.concurrent.atomic.AtomicBoolean gone = new java.util.concurrent.atomic.AtomicBoolean();
                    cell.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(View v) { }

                        @Override
                        public void onViewDetachedFromWindow(View v) {
                            gone.set(true); // scrolled away before the thumbnail was loaded
                        }
                    });
                    thumbs.execute(() -> {
                        if (gone.get()) return;
                        final Bitmap bm = loadThumb(m);
                        if (bm == null) return;
                        thumbCache.put(m.id, bm);
                        iv.post(() -> {
                            if (Long.valueOf(m.id).equals(iv.getTag())) iv.setImageBitmap(bm);
                        });
                    });
                }
                if (m.type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) {
                    FrameLayout play = Ui.circleIcon(SendActivity.this, R.drawable.ic_movie,
                            Palette.alpha(Color.BLACK, 120), Color.WHITE, 26, 16);
                    FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(Ui.dp(SendActivity.this, 26),
                            Ui.dp(SendActivity.this, 26), Gravity.BOTTOM | Gravity.START);
                    pl.setMargins(Ui.dp(SendActivity.this, 6), 0, 0, Ui.dp(SendActivity.this, 6));
                    cell.addView(play, pl);
                }
            }
            if (on) {
                View shade = new View(SendActivity.this);
                shade.setBackgroundColor(Palette.alpha(p.primary, 70));
                cell.addView(shade, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
            }
            FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(Ui.dp(SendActivity.this, 24),
                    Ui.dp(SendActivity.this, 24), Gravity.TOP | Gravity.END);
            cl.setMargins(0, Ui.dp(SendActivity.this, 6), Ui.dp(SendActivity.this, 6), 0);
            cell.addView(checkBadge(on), cl);
            return cell;
        }
    }

    // ------------------------------------------------------------------ Files

    private File storageRoot;
    private File cwd;
    private final List<File> entries = new ArrayList<>();
    private final List<File> shownEntries = new ArrayList<>();
    private FileAdapter fileAdapter;
    private TextView crumb;

    private View buildFiles() {
        LinearLayout col = Ui.vbox(this);
        List<View> cs = new ArrayList<>();
        cs.add(chip(L.s(R.string.system_picker), false, R.drawable.ic_file, v -> pickContent("*/*")));
        if (Build.VERSION.SDK_INT >= 21) cs.add(chip(L.s(R.string.pick_folder), false, R.drawable.ic_folder, v -> pickFolder()));
        col.addView(chips(cs.toArray(new View[0])));
        fileAdapter = null;

        storageRoot = Environment.getExternalStorageDirectory();
        if (cwd == null) cwd = storageRoot;
        boolean readable = (Build.VERSION.SDK_INT < 23 || mediaAllowed() || allFilesAccess())
                && storageRoot != null && storageRoot.canRead();
        if (!readable) {
            LinearLayout e = Ui.vbox(this);
            e.setGravity(Gravity.CENTER_HORIZONTAL);
            e.addView(emptyState(R.drawable.ic_folder_open, L.s(R.string.browse_files),
                    L.s(Build.VERSION.SDK_INT >= 21 ? R.string.browse_files_text_folder : R.string.browse_files_text)));
            if (Build.VERSION.SDK_INT >= 23) {
                e.addView(Ui.button(this, L.s(R.string.allow_access), Ui.BTN_FILLED, v -> requestFiles()));
            }
            col.addView(Ui.scroll(this, e), Ui.lp(Ui.MATCH, 0, 1f));
            return col;
        }

        LinearLayout crumbRow = Ui.hbox(this);
        Ui.pad(crumbRow, 4, 0, 16, 0);
        crumbRow.addView(Ui.iconButton(this, R.drawable.ic_back, p.onSurfaceVariant, v -> {
            if (cwd != null && !cwd.equals(storageRoot) && cwd.getParentFile() != null) openDir(cwd.getParentFile());
        }));
        crumb = Ui.oneLine(Ui.bold(this, "", 14, p.onSurface));
        crumb.setEllipsize(android.text.TextUtils.TruncateAt.START);
        crumbRow.addView(crumb, Ui.lp(0, Ui.WRAP, 1f));
        col.addView(crumbRow);

        ListView lv = new ListView(this);
        plainList(lv);
        lv.setDivider(null);
        Ui.pad(lv, 0, 0, 0, 8);
        fileAdapter = new FileAdapter();
        lv.setAdapter(fileAdapter);
        lv.setOnItemClickListener((parent, view, position, id) -> {
            File f = shownEntries.get(position);
            if (f.isDirectory()) {
                openDir(f);
            } else {
                Models.OutboxItem it = new Models.OutboxItem(Models.OutboxItem.TYPE_FILE, f.getAbsolutePath(), null, f.getName());
                it.size = f.length();
                it.mime = Engine.guessMime(f.getName());
                Hub.Selection.toggle(it);
                selectionChanged();
            }
        });
        col.addView(lv, Ui.lp(Ui.MATCH, 0, 1f));
                if (!allFilesAccess()) {
            // Android 11+ without "All files access": only media files are listed.
            LinearLayout noteRow = Ui.hbox(this);
            noteRow.setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(noteRow, 20, 4, 8, 4);
            TextView note = Ui.text(this, L.s(R.string.only_media_listed), 12, p.onSurfaceVariant);
            noteRow.addView(note, Ui.lp(0, Ui.WRAP, 1f));
            noteRow.addView(Ui.button(this, L.s(R.string.allow_all_files), Ui.BTN_TEXT, v -> requestFiles()));
            col.addView(noteRow);
        }
        openDir(cwd);
        return col;
    }

    private void openDir(File dir) {
        cwd = dir;
        entries.clear();
        File[] list = dir.listFiles();
        if (list != null) {
            for (File f : list) if (!f.getName().startsWith(".")) entries.add(f);
        }
        java.util.Collections.sort(entries, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        if (crumb != null) {
            String rootPath = storageRoot.getAbsolutePath();
            String rel = dir.getAbsolutePath().startsWith(rootPath) ? dir.getAbsolutePath().substring(rootPath.length()) : dir.getAbsolutePath();
            crumb.setText(L.s(R.string.storage) + rel);
        }
        filterFiles();
    }

    private void filterFiles() {
        if (fileAdapter == null) return;
        shownEntries.clear();
        for (File f : entries) if (matches(f.getName())) shownEntries.add(f);
        fileAdapter.notifyDataSetChanged();
    }

    private final class FileAdapter extends BaseAdapter {
        @Override public int getCount() { return shownEntries.size(); }
        @Override public Object getItem(int i) { return shownEntries.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final File f = shownEntries.get(position);
            final boolean dir = f.isDirectory();
            final String key = dir ? "dir:" + f.getAbsolutePath() : "file:" + f.getAbsolutePath();
            boolean on = Hub.Selection.has(key);
            LinearLayout row = Ui.hbox(SendActivity.this);
            Ui.pad(row, 16, 6, 8, 6);
            if (on) Ui.setBg(row, new ColorDrawable(Palette.alpha(p.primary, 28)));
            int kind = dir ? FileKinds.FOLDER : FileKinds.of(f.getName(), null);
            row.addView(Ui.circleIcon(SendActivity.this, FileKinds.icon(kind), Palette.alpha(FileKinds.tint(kind), 40),
                    FileKinds.tint(kind), 40, 22));
            LinearLayout txt = Ui.vbox(SendActivity.this);
            Ui.pad(txt, 16, 0, 8, 0);
            txt.addView(Ui.oneLine(Ui.text(SendActivity.this, f.getName(), 15, p.onSurface)));
            String sub = (dir ? L.s(R.string.kind_folder) : Ui.size(f.length())) + " · " + Ui.time(SendActivity.this, f.lastModified());
            txt.addView(Ui.oneLine(Ui.text(SendActivity.this, sub, 12, p.onSurfaceVariant)));
            row.addView(txt, Ui.lp(0, Ui.WRAP, 1f));
            // Separate tap target: select a whole folder without opening it.
            FrameLayout check = new FrameLayout(SendActivity.this);
            Ui.pad(check, 12, 12, 12, 12);
            View circle = on ? Ui.circleIcon(SendActivity.this, R.drawable.ic_check, p.primary, p.onPrimary, 24, 16)
                    : new View(SendActivity.this);
            if (!on) {
                android.graphics.drawable.GradientDrawable g = Ui.oval(Color.TRANSPARENT);
                g.setStroke(Ui.dp(SendActivity.this, 2), p.outline);
                Ui.setBg(circle, g);
            }
            check.addView(circle, new FrameLayout.LayoutParams(Ui.dp(SendActivity.this, 24), Ui.dp(SendActivity.this, 24)));
            Ui.clickable(check, Color.TRANSPARENT, -1, v -> {
                Models.OutboxItem it;
                if (dir) {
                    it = Models.OutboxItem.forFolder(f);
                } else {
                    it = new Models.OutboxItem(Models.OutboxItem.TYPE_FILE, f.getAbsolutePath(), null, f.getName());
                    it.size = f.length();
                    it.mime = Engine.guessMime(f.getName());
                }
                Hub.Selection.toggle(it);
                selectionChanged();
            });
            row.addView(check);
            return row;
        }
    }

    // ------------------------------------------------------------------ Text

    private EditText textField;

    private View buildText() {
        LinearLayout col = Ui.vbox(this);
        Ui.pad(col, 16, 16, 16, 16);
        String name = targetName();
        col.addView(Ui.body(this, name != null ? L.s(R.string.send_message_to, name)
                : L.s(R.string.send_message_text)));
        col.addView(Ui.space(this, 12));
        String old = textField != null ? textField.getText().toString() : "";
        textField = Ui.field(this, L.s(R.string.type_message));
        textField.setSingleLine(false);
        textField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        textField.setMinLines(6);
        textField.setGravity(Gravity.TOP | Gravity.START);
        textField.setText(old);
        col.addView(textField, Ui.lp(Ui.MATCH, Ui.WRAP));
        LinearLayout row = Ui.hbox(this);
        Ui.pad(row, 0, 12, 0, 0);
        row.addView(Ui.button(this, L.s(R.string.paste), Ui.BTN_TONAL, v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (t != null) textField.getText().insert(textField.getSelectionStart() < 0 ? 0
                        : textField.getSelectionStart(), t);
            }
        }));
        row.addView(Ui.flex(this));
        TextView send = Ui.button(this, L.s(R.string.send_text), Ui.BTN_FILLED, v -> {
            String t = textField.getText().toString();
            if (t.trim().isEmpty()) {
                Ui.toast(this, L.s(R.string.type_first));
                return;
            }
            List<Models.OutboxItem> items = new ArrayList<>();
            items.add(Models.OutboxItem.forText(t));
            deliverText(items);
        });
        row.addView(send);
        col.addView(row);
        return Ui.scroll(this, col);
    }

    private void deliverText(final List<Models.OutboxItem> items) {
        MessageStore.Conversation target = Hub.get().store.get(targetKey);
        if (target != null && Hub.get().deviceFor(target) != null) {
            Hub.get().send(Hub.get().deviceFor(target), items);
            finish();
            return;
        }
        pickDevice(dev -> {
            MessageStore.Conversation c = Hub.get().send(dev, items);
            openChat(c.key);
            finish();
        });
    }

    // ------------------------------------------------------------------ system pickers

    private void pickContent(String mime) {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType(mime);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (Build.VERSION.SDK_INT >= 18) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, REQ_PICK_FILES);
        } catch (Exception e) {
            Ui.message(this, L.s(R.string.no_file_picker), Engine.describeError(e));
        }
    }

    private void pickFolder() {
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_PICK_FOLDER);
                return;
            } catch (Exception ignored) { }
        }
        if (tab != TAB_FILES) showTab(TAB_FILES);
        Ui.toast(this, L.s(R.string.tap_circle_folder));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK_FILES) {
            int added = 0;
            if (Build.VERSION.SDK_INT >= 16 && data.getClipData() != null) {
                android.content.ClipData cd = data.getClipData();
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Models.OutboxItem it = itemForUri(this, cd.getItemAt(i).getUri());
                    if (it != null) {
                        Hub.Selection.add(it);
                        added++;
                    }
                }
            } else if (data.getData() != null) {
                Models.OutboxItem it = itemForUri(this, data.getData());
                if (it != null) {
                    Hub.Selection.add(it);
                    added++;
                }
            }
            if (added > 0) Ui.toast(this, L.n(R.plurals.added_files, added));
            selectionChanged();
        } else if (requestCode == REQ_PICK_FOLDER && data.getData() != null && Build.VERSION.SDK_INT >= 21) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { }
            String name = SafStorage.treeName(this, tree.toString());
            Hub.Selection.add(Models.OutboxItem.forFolderTree(tree.toString(), name));
            Ui.toast(this, L.s(R.string.added_folder, name));
            selectionChanged();
        }
    }

    /**
     * Builds an item for a picked / shared URI. The content is streamed from the provider when
     * sending (no copy). Shows a copyable error and returns null when it cannot be read.
     */
    static Models.OutboxItem itemForUri(Activity a, Uri uri) {
        if (uri == null) return null;
        String name = null;
        long size = -1;
        String err = null;
        try {
            if (Build.VERSION.SDK_INT >= 19) {
                try {
                    a.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) { }
            }
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                File f = new File(uri.getPath());
                name = f.getName();
                if (f.isFile()) size = f.length();
            } else {
                Cursor c = null;
                try {
                    c = a.getContentResolver().query(uri, null, null, null, null);
                    if (c != null && c.moveToFirst()) {
                        int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni);
                        int si = c.getColumnIndex(OpenableColumns.SIZE);
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
                    }
                } catch (Exception e) {
                    // Some providers don't support query(); fall back to the URI itself.
                } finally {
                    if (c != null) c.close();
                }
            }
            if (name == null || name.trim().isEmpty()) name = uri.getLastPathSegment();
            if (name == null || name.trim().isEmpty()) name = "file";
            name = name.replace('/', '_').replace('\\', '_');
            InputStream is = a.getContentResolver().openInputStream(uri);
            if (is == null) throw new java.io.IOException("Provider returned no data stream");
            is.close();
        } catch (Exception e) {
            err = Engine.describeError(e);
        }
        if (err != null) {
            Ui.message(a, L.s(R.string.cannot_read_file), L.s(R.string.cannot_read_name,
                name != null ? name : String.valueOf(uri)) + "\n" + err + "\n\nURI: " + uri);
            return null;
        }
        String mime = null;
        try {
            mime = a.getContentResolver().getType(uri);
        } catch (Exception ignored) { }
        return Models.OutboxItem.forUri(uri.toString(), name, size, mime);
    }
}
