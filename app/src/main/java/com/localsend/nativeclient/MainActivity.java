package com.localsend.nativeclient;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Home (Send / Receive), History (conversations) and Settings, with a bottom navigation bar. */
public final class MainActivity extends BaseActivity {

    private static final int TAB_HOME = 0;
    private static final int TAB_HISTORY = 1;
    private static final int TAB_SETTINGS = 2;
    private static final int REQ_STORAGE = 2;
    private static final int REQ_SAVE_TREE = 10;

    /** Share intents can create extra instances in other tasks: only the last one shuts down. */
    private static int liveInstances;

    private FrameLayout content;
    private ScrollView historyScroll;
    private int tab = TAB_HOME;
    private final View[] navPills = new View[3];
    private final ImageView[] navIcons = new ImageView[3];
    private final TextView[] navLabels = new TextView[3];
    private TextView historyBadge;

    // Home widgets refreshed on events
    private LinearLayout homeDevices;
    private TextView homeStatus;
    private View homeStatusDot;
    private TextView homeFooter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Palette.invalidate(); // pick up wallpaper colour changes
        super.onCreate(savedInstanceState);
        liveInstances++;
        setBarColors(p.bg, p.surfaceContainer);

        LinearLayout root = root();
        content = new FrameLayout(this);
        root.addView(content, Ui.lp(Ui.MATCH, 0, 1f));
        root.addView(buildNav(), Ui.lp(Ui.MATCH, Ui.WRAP));
        setContentView(root);

        if (savedInstanceState != null) tab = savedInstanceState.getInt("tab", TAB_HOME);
        showTab(tab);
        requestStorageIfNeeded();
        handleShareIntent(getIntent());
        if (getIntent() != null && getIntent().getBooleanExtra("selftest_tls", false)) {
            SelfTest.runAsync(getApplicationContext());
        }
        if (savedInstanceState == null && getIntent() != null && getIntent().getBooleanExtra("smoke_ui", false)) {
            smokeUi();
        }
    }

    /**
     * CI only (adb: --ez smoke_ui true): opens every screen and tab once so the emulator job
     * catches crashes and verify errors on old Android versions. Logs "LSmoke: UI OK" at the end.
     */
    private void smokeUi() {
        final android.os.Handler h = new android.os.Handler();
        MessageStore.Conversation c = Hub.get().store.forPeer("smoke-test", "Smoke Test", "desktop", "CI",
                "127.0.0.1", Constants.PORT, "https");
        if (c.messages.isEmpty()) {
            MessageStore.Message t = new MessageStore.Message();
            t.id = "smoke1";
            t.time = System.currentTimeMillis();
            t.text = "Hello https://localsend.org";
            Hub.get().store.add(c, t);
            MessageStore.Message f = new MessageStore.Message();
            f.id = "smoke2";
            f.outgoing = true;
            f.time = System.currentTimeMillis();
            f.status = MessageStore.ST_ACTIVE;
            f.totalSize = 2048;
            f.bytesDone = 512;
            MessageStore.FileRef r = new MessageStore.FileRef();
            r.name = "base.apk";
            r.size = 2048;
            r.kind = FileKinds.APK;
            f.files.add(r);
            f.fileCount = 1;
            Hub.get().store.add(c, f);
        }
        final Runnable[] steps = {
            () -> showTab(TAB_HISTORY),
            () -> showTab(TAB_SETTINGS),
            () -> showTab(TAB_HOME),
            () -> startActivity(new Intent(this, SendActivity.class).putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_APPS)),
            () -> startActivity(new Intent(this, SendActivity.class).putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_MEDIA)),
            () -> startActivity(new Intent(this, SendActivity.class).putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_FILES)),
            () -> startActivity(new Intent(this, SendActivity.class).putExtra(SendActivity.EXTRA_TEXT, "smoke")),
            () -> startActivity(new Intent(this, ReceiveActivity.class)),
            () -> startActivity(new Intent(this, ReceivedFilesActivity.class)),
            () -> startActivity(new Intent(this, ChatActivity.class).putExtra(ChatActivity.EXTRA_KEY, "smoke-test")),
            () -> startActivity(new Intent(this, ScanActivity.class)),
            // Same screens in Persian (right-to-left) to catch missing translations / RTL crashes.
            () -> {
                L.setLang("fa");
                startActivity(new Intent(this, SendActivity.class).putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_APPS));
            },
            () -> startActivity(new Intent(this, SendActivity.class).putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_FILES)),
            () -> startActivity(new Intent(this, ReceiveActivity.class)),
            () -> startActivity(new Intent(this, ReceivedFilesActivity.class)),
            () -> startActivity(new Intent(this, ChatActivity.class).putExtra(ChatActivity.EXTRA_KEY, "smoke-test")),
            () -> {
                android.util.Log.i("LSmoke", "fa alias: " + AliasGenerator.generate() + " / " + L.s(R.string.send));
                L.setLang("");
                Hub.get().deleteConversation("smoke-test");
                android.util.Log.i("LSmoke", "UI OK");
            },
        };
        for (int i = 0; i < steps.length; i++) h.postDelayed(steps[i], 2500L * (i + 1));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        liveInstances--;
        // Back-pressed out of the app (not a rotation): stop the server, free the ports.
        if (isFinishing() && liveInstances <= 0) LocalSendApp.shutdown();
    }

    @Override
    public void onBackPressed() {
        if (tab != TAB_HOME) {
            showTab(TAB_HOME);
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ share into the app

    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(action)) {
            Object o = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (o instanceof Uri) uris.add((Uri) o);
        } else {
            ArrayList<android.os.Parcelable> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                for (android.os.Parcelable o : list) if (o instanceof Uri) uris.add((Uri) o);
            }
        }
        Intent send = new Intent(this, SendActivity.class);
        if (uris.isEmpty()) {
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text == null || text.length() == 0) return;
            send.putExtra(SendActivity.EXTRA_TEXT, text.toString());
        } else {
            int added = 0;
            for (Uri u : uris) {
                Models.OutboxItem it = SendActivity.itemForUri(this, u);
                if (it != null) {
                    Hub.Selection.add(it);
                    added++;
                }
            }
            if (added == 0) return;
            send.putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_FILES);
        }
        intent.setAction(null); // don't re-add on rotation
        startActivity(send);
    }

    // ------------------------------------------------------------------ navigation

    private View buildNav() {
        LinearLayout nav = Ui.hbox(this);
        nav.setBackgroundColor(p.surfaceContainer);
        Ui.pad(nav, 0, 10, 0, 14);
        String[] labels = {L.s(R.string.nav_home), L.s(R.string.nav_history), L.s(R.string.settings)};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout item = Ui.vbox(this);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout pillBox = new FrameLayout(this);
            FrameLayout pill = new FrameLayout(this);
            navIcons[i] = Ui.icon(this, R.drawable.ic_home, p.onSurfaceVariant, 24);
            pill.addView(navIcons[i], new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24), Gravity.CENTER));
            pillBox.addView(pill, new FrameLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 32), Gravity.CENTER));
            navPills[i] = pill;
            if (i == TAB_HISTORY) {
                historyBadge = Ui.bold(this, "", 10, p.onPrimary);
                historyBadge.setGravity(Gravity.CENTER);
                historyBadge.setMinWidth(Ui.dp(this, 16));
                Ui.pad(historyBadge, 4, 0, 4, 0);
                Ui.setBg(historyBadge, Ui.rounded(this, p.primary, 8));
                FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(Ui.WRAP, Ui.dp(this, 16), Gravity.TOP | Gravity.END);
                Ui.marginEnd(bl, Ui.dp(this, 12));
                pillBox.addView(historyBadge, bl);
                historyBadge.setVisibility(View.GONE);
            }
            item.addView(pillBox, Ui.lp(Ui.dp(this, 64), Ui.dp(this, 32)));
            navLabels[i] = Ui.oneLine(Ui.text(this, labels[i], 12, p.onSurfaceVariant));
            navLabels[i].setGravity(Gravity.CENTER);
            Ui.pad(navLabels[i], 2, 4, 2, 0);
            item.addView(navLabels[i], Ui.lp(Ui.MATCH, Ui.WRAP));
            Ui.clickable(item, Color.TRANSPARENT, 16, v -> showTab(idx));
            nav.addView(item, Ui.lp(0, Ui.WRAP, 1f));
        }
        return nav;
    }

    private void showTab(int t) {
        tab = t;
        int[] icons = {R.drawable.ic_home, R.drawable.ic_history, R.drawable.ic_settings};
        int[] active = {R.drawable.ic_home_fill, R.drawable.ic_history, R.drawable.ic_settings_fill};
        for (int i = 0; i < 3; i++) {
            boolean on = i == t;
            navIcons[i].setImageResource(on ? active[i] : icons[i]);
            navIcons[i].setColorFilter(on ? p.onSecondaryContainer : p.onSurfaceVariant);
            Ui.setBg(navPills[i], on ? Ui.rounded(this, p.secondaryContainer, 16) : null);
            navLabels[i].setTextColor(on ? p.onSurface : p.onSurfaceVariant);
        }
        content.removeAllViews();
        homeDevices = null;
        historyScroll = null;
        statusSubtitle = null;
        if (t == TAB_HOME) content.addView(buildHome());
        else if (t == TAB_HISTORY) content.addView(buildHistory());
        else content.addView(buildSettings());
        updateBadge();
        refreshHome();
    }

    private void updateBadge() {
        int unread = Hub.get().store.totalUnread();
        if (historyBadge != null) {
            historyBadge.setVisibility(unread > 0 ? View.VISIBLE : View.GONE);
            historyBadge.setText(unread > 99 ? "99+" : String.valueOf(unread));
        }
    }

    /** Rebuilds the History list, keeping the scroll position. */
    private void rebuildHistory() {
        int y = historyScroll != null ? historyScroll.getScrollY() : 0;
        content.removeAllViews();
        content.addView(buildHistory());
        if (historyScroll != null && y > 0) {
            final int fy = y;
            historyScroll.post(() -> {
                if (historyScroll != null) historyScroll.scrollTo(0, fy);
            });
        }
    }

    @Override
    protected void onEvents(int events) {
        if (content == null) return;
        updateBadge();
        if (tab == TAB_HOME) {
            if ((events & (Hub.EV_DEVICES | Hub.EV_STATUS)) != 0) refreshHome();
        } else if (tab == TAB_HISTORY) {
            if ((events & Hub.EV_MESSAGES) != 0) rebuildHistory();
        } else if (tab == TAB_SETTINGS && (events & Hub.EV_STATUS) != 0) {
            refreshSettingsStatus();
        }
    }

    // ------------------------------------------------------------------ Home

    private View buildHome() {
        LinearLayout col = Ui.vbox(this);
        Ui.pad(col, 20, 16, 20, 24);

        LinearLayout head = Ui.hbox(this);
        head.addView(Ui.bold(this, "LocalSend", 26, p.primary), Ui.lp(0, Ui.WRAP, 1f));
        LinearLayout chip = Ui.hbox(this);
        Ui.pad(chip, 10, 6, 12, 6);
        Ui.setBg(chip, Ui.rounded(this, p.surfaceContainer, 16));
        homeStatusDot = new View(this);
        chip.addView(homeStatusDot, Ui.lp(Ui.dp(this, 8), Ui.dp(this, 8)));
        homeStatus = Ui.text(this, "", 13, p.onSurfaceVariant);
        Ui.pad(homeStatus, 8, 0, 0, 0);
        chip.addView(homeStatus);
        chip.setOnClickListener(v -> {
            String err = LocalSendApp.getLastError();
            if (err != null) Ui.message(this, L.s(R.string.could_not_start), err);
            else showTab(TAB_SETTINGS);
        });
        head.addView(chip);
        col.addView(head);

        col.addView(Ui.space(this, 20));
        col.addView(Ui.oneLine(Ui.text(this, L.s(R.string.hi_name, LocalSendApp.getAlias()), 24, p.onSurface)));
                col.addView(Ui.body(this, L.s(R.string.home_tagline)));
        View warn = oldTlsWarning();
        if (warn != null) {
            col.addView(Ui.space(this, 16));
            col.addView(warn);
        }
        col.addView(Ui.space(this, 28));

        LinearLayout big = Ui.hbox(this);
        big.setGravity(Gravity.CENTER);
        big.addView(bigAction(R.drawable.ic_up, L.s(R.string.send), L.s(R.string.send_sub),
                p.primary, p.onPrimary, v -> startActivity(new Intent(this, SendActivity.class))), Ui.lp(0, Ui.WRAP, 1f));
        big.addView(bigAction(R.drawable.ic_down, L.s(R.string.receive), L.s(R.string.receive_sub),
                p.tertiaryContainer, p.onTertiaryContainer,
                v -> startActivity(new Intent(this, ReceiveActivity.class))), Ui.lp(0, Ui.WRAP, 1f));
        col.addView(big);

        col.addView(Ui.space(this, 28));
        col.addView(section(L.s(R.string.quick_actions)));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout quick = Ui.hbox(this);
        quick.addView(quickCard(R.drawable.ic_qr, L.s(R.string.my_qr), L.s(R.string.my_qr_sub),
                v -> startActivity(new Intent(this, ReceiveActivity.class))));
        quick.addView(quickCard(R.drawable.ic_text, L.s(R.string.send_text), L.s(R.string.send_text_sub), v -> {
            Intent i = new Intent(this, SendActivity.class);
            i.putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_TEXT);
            startActivity(i);
        }));
        quick.addView(quickCard(R.drawable.ic_folder, L.s(R.string.send_folder), L.s(R.string.send_folder_sub), v -> {
            Intent i = new Intent(this, SendActivity.class);
            i.putExtra(SendActivity.EXTRA_TAB, SendActivity.TAB_FILES);
            i.putExtra(SendActivity.EXTRA_PICK_FOLDER, true);
            startActivity(i);
        }));
        quick.addView(quickCard(R.drawable.ic_inbox, L.s(R.string.received), L.s(R.string.grouped_by_type),
                v -> startActivity(new Intent(this, ReceivedFilesActivity.class))));
        quick.addView(quickCard(R.drawable.ic_link, L.s(R.string.send_to_address), L.s(R.string.connect_by_ip),
                v -> askAddress(d -> openChat(Hub.get().store.forDevice(d).key))));
        quick.addView(quickCard(R.drawable.ic_scan, L.s(R.string.scan_qr), L.s(R.string.scan_qr_sub),
                v -> scanQr(d -> openChat(Hub.get().store.forDevice(d).key))));
        hs.addView(quick);
        col.addView(hs, Ui.lp(Ui.MATCH, Ui.WRAP));

        col.addView(Ui.space(this, 24));
        LinearLayout devHead = Ui.hbox(this);
        devHead.addView(section(L.s(R.string.nearby_devices)), Ui.lp(0, Ui.WRAP, 1f));
        devHead.addView(actionIcon(R.drawable.ic_refresh, v -> {
            Engine e = engine();
            if (e != null) {
                e.discover(3000);
                Ui.toast(this, L.s(R.string.scanning_network));
            }
        }));
        col.addView(devHead);
        homeDevices = Ui.vbox(this);
        Ui.setBg(homeDevices, Ui.rounded(this, p.surfaceContainer, 24));
        col.addView(homeDevices, Ui.lp(Ui.MATCH, Ui.WRAP));

        col.addView(Ui.space(this, 24));
        homeFooter = Ui.text(this, "", 12, p.onSurfaceVariant);
        homeFooter.setGravity(Gravity.CENTER);
        col.addView(homeFooter, Ui.lp(Ui.MATCH, Ui.WRAP));
        return Ui.scroll(this, col);
    }

    private TextView section(String s) {
        TextView t = Ui.bold(this, s, 14, p.primary);
        Ui.pad(t, 4, 8, 4, 8);
        return t;
    }

    /** Android 4.x + encryption on: tell the user why transfers fail and offer the fix. */
    private View oldTlsWarning() {
        if (!TlsManager.oldTls() || !LocalSendApp.getEncryption()) return null;
        LinearLayout card = Ui.vbox(this);
        Ui.pad(card, 16, 14, 16, 10);
        Ui.setBg(card, Ui.rounded(this, Palette.alpha(p.error, 28), 16));
        LinearLayout head = Ui.hbox(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.icon(this, R.drawable.ic_lock, p.error, 20));
        TextView t = Ui.bold(this, L.s(R.string.encryption), 15, p.error);
        Ui.pad(t, 10, 0, 0, 0);
        head.addView(t, Ui.lp(0, Ui.WRAP, 1f));
        card.addView(head);
        TextView msg = Ui.text(this, L.s(R.string.old_tls_warning), 13, p.onSurface);
        Ui.pad(msg, 0, 6, 0, 4);
        card.addView(msg);
        LinearLayout row = Ui.hbox(this);
        row.setGravity(Gravity.END);
        row.addView(Ui.button(this, L.s(R.string.turn_off_encryption), Ui.BTN_TEXT, v -> {
            LocalSendApp.setEncryption(false);
            Ui.toast(this, L.s(R.string.restarting));
            showTab(TAB_HOME);
        }));
        card.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP));
        return card;
    }

    private View bigAction(int icon, String label, String sub, int bg, int fg, View.OnClickListener l) {
        LinearLayout box = Ui.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.pad(box, 4, 8, 4, 8);
        int size = Math.min(132, Math.max(96, getResources().getConfiguration().screenWidthDp / 3));
        FrameLayout circle = Ui.circleIcon(this, icon, bg, fg, size, size * 4 / 10);
        Ui.clickable(circle, bg, -1, l);
        box.addView(circle);
        // Vertical LinearLayouts give children full width by default: centre the text itself.
        TextView t = Ui.oneLine(Ui.bold(this, label, 18, p.onSurface));
        t.setGravity(Gravity.CENTER);
        Ui.pad(t, 0, 12, 0, 0);
        box.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP));
        TextView s = Ui.text(this, sub, 12, p.onSurfaceVariant);
        s.setGravity(Gravity.CENTER);
        box.addView(s);
        return box;
    }

    private View quickCard(int icon, String title, String sub, View.OnClickListener l) {
        LinearLayout card = Ui.vbox(this);
        Ui.pad(card, 16, 16, 16, 16);
        card.addView(Ui.circleIcon(this, icon, p.secondaryContainer, p.onSecondaryContainer, 40, 22));
        TextView t = Ui.oneLine(Ui.bold(this, title, 14, p.onSurface));
        Ui.pad(t, 0, 12, 0, 0);
        card.addView(t);
        card.addView(Ui.oneLine(Ui.text(this, sub, 12, p.onSurfaceVariant)));
        Ui.clickable(card, p.surfaceContainer, 20, l);
        LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(this, 136), Ui.WRAP);
        Ui.marginEnd(lp, Ui.dp(this, 10));
        card.setLayoutParams(lp);
        return card;
    }

    private void refreshHome() {
        if (homeDevices == null) return;
        Engine e = engine();
        boolean running = e != null && e.isRunning();
        int dot;
        if (running) {
            homeStatus.setText(L.s(R.string.ready));
            dot = p.success;
        } else if (LocalSendApp.getLastError() != null) {
            homeStatus.setText(L.s(R.string.error));
            dot = p.error;
        } else {
            homeStatus.setText(L.s(R.string.starting));
            dot = p.outline;
        }
        Ui.setBg(homeStatusDot, Ui.oval(dot));
        homeFooter.setText((running ? L.s(R.string.visible_as, LocalSendApp.getAlias(),
                "\u200E" + e.getLocalIp() + ":" + e.getListenPort() + "\u200E") + "\n" : "")
                + L.s(LocalSendApp.getEncryption() ? R.string.works_offline : R.string.works_offline_http));

        homeDevices.removeAllViews();
        List<Models.DiscoveredDevice> devs = Hub.get().devices();
        if (devs.isEmpty()) {
            TextView t = Ui.body(this, running
                    ? L.s(R.string.no_devices_yet)
                    : L.s(R.string.starting_localsend));
            Ui.pad(t, 20, 18, 20, 18);
            homeDevices.addView(t);
            return;
        }
        for (final Models.DiscoveredDevice d : devs) {
            homeDevices.addView(deviceRow(d, true, v -> openChat(Hub.get().store.forDevice(d).key)));
        }
    }

    // ------------------------------------------------------------------ History

    private View buildHistory() {
        LinearLayout col = Ui.vbox(this);
        col.addView(topBar(L.s(R.string.nav_history), false,
                actionIcon(R.drawable.ic_inbox, v -> startActivity(new Intent(this, ReceivedFilesActivity.class)))));

        LinearLayout list = Ui.vbox(this);
        Ui.pad(list, 12, 0, 12, 12);

        int received = Hub.get().store.receivedFiles().size();
        LinearLayout filesRow = Ui.hbox(this);
        Ui.pad(filesRow, 16, 14, 16, 14);
        filesRow.addView(Ui.circleIcon(this, R.drawable.ic_inbox, p.secondaryContainer, p.onSecondaryContainer, 48, 24));
        LinearLayout ft = Ui.vbox(this);
        Ui.pad(ft, 16, 0, 0, 0);
        ft.addView(Ui.bold(this, L.s(R.string.received_files), 16, p.onSurface));
        ft.addView(Ui.body(this, L.n(R.plurals.n_files, received) + " · " + L.s(R.string.grouped_by_type)));
        filesRow.addView(ft, Ui.lp(0, Ui.WRAP, 1f));
        filesRow.addView(Ui.icon(this, R.drawable.ic_chevron_right, p.onSurfaceVariant, 20));
        Ui.clickable(filesRow, p.surfaceContainer, 20, v -> startActivity(new Intent(this, ReceivedFilesActivity.class)));
        list.addView(filesRow, Ui.lpm(this, Ui.MATCH, Ui.WRAP, 0, 0, 0, 8));

        List<MessageStore.Conversation> convs = Hub.get().store.list();
        if (convs.isEmpty()) {
            list.addView(emptyState(R.drawable.ic_text, L.s(R.string.no_conversations),
                    L.s(R.string.no_conversations_text)));
        }
        for (final MessageStore.Conversation c : convs) list.addView(conversationRow(c));

        historyScroll = Ui.scroll(this, list);
        col.addView(historyScroll, Ui.lp(Ui.MATCH, 0, 1f));
        TextView start = Ui.button(this, L.s(R.string.start_transfer), Ui.BTN_FILLED,
                v -> startActivity(new Intent(this, SendActivity.class)));
        col.addView(start, Ui.lpm(this, Ui.MATCH, Ui.WRAP, 16, 4, 16, 12));
        return col;
    }

    private View conversationRow(final MessageStore.Conversation c) {
        LinearLayout row = Ui.hbox(this);
        Ui.pad(row, 12, 10, 12, 10);
        FrameLayout av = new FrameLayout(this);
        av.addView(Ui.avatar(this, c.alias, c.key, 48));
        if (Hub.get().isOnline(c)) {
            View dot = new View(this);
            Ui.setBg(dot, Ui.oval(p.success));
            FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(Ui.dp(this, 12), Ui.dp(this, 12), Gravity.BOTTOM | Gravity.END);
            av.addView(dot, dl);
        }
        row.addView(av, Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));

        LinearLayout txt = Ui.vbox(this);
        Ui.pad(txt, 16, 0, 0, 0);
        LinearLayout top = Ui.hbox(this);
        top.addView(Ui.oneLine(Ui.bold(this, c.alias, 16, p.onSurface)), Ui.lp(0, Ui.WRAP, 1f));
        top.addView(Ui.text(this, Ui.time(this, c.lastTime()), 12, c.unread > 0 ? p.primary : p.onSurfaceVariant));
        txt.addView(top);
        LinearLayout bottom = Ui.hbox(this);
        MessageStore.Message last = c.last();
        TextView preview = Ui.oneLine(Ui.text(this, previewOf(last), 14,
                last != null && (last.status == MessageStore.ST_FAILED || last.status == MessageStore.ST_DECLINED)
                        ? p.error : p.onSurfaceVariant));
        bottom.addView(preview, Ui.lp(0, Ui.WRAP, 1f));
        if (c.unread > 0) {
            TextView badge = Ui.bold(this, String.valueOf(c.unread), 11, p.onPrimary);
            badge.setGravity(Gravity.CENTER);
            badge.setMinWidth(Ui.dp(this, 20));
            Ui.pad(badge, 6, 1, 6, 1);
            Ui.setBg(badge, Ui.rounded(this, p.primary, 10));
            bottom.addView(badge);
        }
        txt.addView(bottom);
        row.addView(txt, Ui.lp(0, Ui.WRAP, 1f));
        Ui.clickable(row, Color.TRANSPARENT, 20, v -> openChat(c.key));
        row.setOnLongClickListener(v -> {
            Ui.confirm(this, L.s(R.string.delete_conversation), L.s(R.string.delete_conversation_text, c.alias),
                L.s(R.string.delete),
                    () -> Hub.get().deleteConversation(c.key));
            return true;
        });
        return row;
    }

    static String previewOf(MessageStore.Message m) {
        if (m == null) return "";
        String prefix = m.outgoing ? L.s(R.string.you_prefix) + " " : "";
        String body;
        if (m.text != null) {
            body = m.text.replace('\n', ' ');
        } else if (m.files.size() == 1) {
            body = m.files.get(0).name;
        } else {
            int n = Math.max(m.files.size(), m.fileCount);
            body = L.n(R.plurals.n_files, n);
        }
        switch (m.status) {
            case MessageStore.ST_FAILED: return prefix + body + " · " + L.s(R.string.st_failed);
            case MessageStore.ST_DECLINED: return prefix + body + " · " + L.s(R.string.st_declined);
            case MessageStore.ST_CANCELLED: return prefix + body + " · " + L.s(R.string.st_cancelled);
            case MessageStore.ST_ACTIVE: return prefix + body + " · " + L.s(R.string.st_active);
            case MessageStore.ST_WAITING: return prefix + body + " · " + L.s(R.string.st_waiting);
            default: return prefix + body;
        }
    }

    // ------------------------------------------------------------------ Settings

    private TextView statusSubtitle;
    private TextView fingerprintSubtitle;

    private View buildSettings() {
        LinearLayout col = Ui.vbox(this);
        col.addView(topBar(L.s(R.string.settings), false));
        LinearLayout list = Ui.vbox(this);
        Ui.pad(list, 16, 0, 16, 24);

        // Profile
        LinearLayout profile = Ui.hbox(this);
        Ui.pad(profile, 20, 20, 12, 20);
        Engine e = engine();
        String fp = e != null && e.getFingerprint() != null ? e.getFingerprint() : null;
        profile.addView(Ui.avatar(this, LocalSendApp.getAlias(), fp != null ? fp : LocalSendApp.getAlias(), 64));
        LinearLayout pt = Ui.vbox(this);
        Ui.pad(pt, 16, 0, 0, 0);
        pt.addView(Ui.oneLine(Ui.bold(this, LocalSendApp.getAlias(), 20, p.onSurface)));
        pt.addView(Ui.text(this, Build.MANUFACTURER + " " + Build.MODEL
                + (fp != null ? " · #" + fp.substring(0, Math.min(6, fp.length())).toUpperCase(java.util.Locale.US) : ""),
                13, p.onSurfaceVariant));
        profile.addView(pt, Ui.lp(0, Ui.WRAP, 1f));
        profile.addView(Ui.icon(this, R.drawable.ic_edit, p.onSurfaceVariant, 22));
        Ui.clickable(profile, p.surfaceContainer, 28, v -> renameDevice());
        list.addView(profile, Ui.lpm(this, Ui.MATCH, Ui.WRAP, 0, 0, 0, 8));

        // Receive
        list.addView(section(L.s(R.string.receive)));
        LinearLayout recv = group();
        recv.addView(settingsRow(R.drawable.ic_folder_open, L.s(R.string.save_folder), LocalSendApp.describeSaveLocation(),
                null, v -> chooseSaveFolder()));
        final Ui.Toggle group = new Ui.Toggle(this, LocalSendApp.getGroupByType());
        group.setOnChange(() -> LocalSendApp.setGroupByType(group.isChecked()));
        recv.addView(settingsRow(R.drawable.ic_category, L.s(R.string.group_by_type),
                L.s(R.string.group_by_type_sub), group, v -> group.performClick()));
        final Ui.Toggle auto = new Ui.Toggle(this, LocalSendApp.getAutoAccept());
        auto.setOnChange(() -> LocalSendApp.setAutoAccept(auto.isChecked()));
        recv.addView(settingsRow(R.drawable.ic_download, L.s(R.string.auto_accept),
                L.s(R.string.auto_accept_sub), auto, v -> auto.performClick()));
        if (Build.VERSION.SDK_INT >= 26) {
            recv.addView(settingsRow(R.drawable.ic_install, L.s(R.string.allow_installs),
                ApkUtils.canInstallPackages(this) ? L.s(R.string.allowed) : L.s(R.string.allow_installs_sub),
                    null, v -> ApkUtils.openInstallSettings(this)));
        }
        list.addView(recv);

        // Appearance
        list.addView(section(L.s(R.string.appearance)));
        LinearLayout look = group();
        final String[] langs = new String[L.CODES.length];
        int curLang = 0;
        for (int i = 0; i < langs.length; i++) {
            langs[i] = L.NATIVE_NAMES[i] != null ? L.NATIVE_NAMES[i] : L.s(R.string.system_default);
            if (L.CODES[i].equals(L.lang())) curLang = i;
        }
        final int selLang = curLang;
        look.addView(settingsRow(R.drawable.ic_language, L.s(R.string.language), langs[selLang], null,
                v -> Ui.choose(this, L.s(R.string.language), langs, selLang, i -> {
                    if (i == selLang) return;
                    L.setLang(L.CODES[i]);
                    recreate();
                })));
        final String[] modes = {L.s(R.string.system_default), L.s(R.string.theme_light), L.s(R.string.theme_dark)};
        look.addView(settingsRow(R.drawable.ic_dark, L.s(R.string.theme), modes[LocalSendApp.getThemeMode()], null,
                v -> Ui.choose(this, L.s(R.string.theme), modes, LocalSendApp.getThemeMode(), i -> {
                    LocalSendApp.setThemeMode(i);
                    recreate();
                })));
        if (Palette.dynamicSupported()) {
            final Ui.Toggle dyn = new Ui.Toggle(this, LocalSendApp.getDynamicColor());
            dyn.setOnChange(() -> {
                LocalSendApp.setDynamicColor(dyn.isChecked());
                recreate();
            });
            look.addView(settingsRow(R.drawable.ic_palette, L.s(R.string.dynamic_colors),
                L.s(R.string.dynamic_colors_sub), dyn, v -> dyn.performClick()));
        } else {
            View row = settingsRow(R.drawable.ic_palette, L.s(R.string.dynamic_colors), L.s(R.string.needs_android_12), null, null);
            row.setAlpha(0.5f);
            look.addView(row);
        }
        list.addView(look);

        // Network
        list.addView(section(L.s(R.string.network)));
        LinearLayout net = group();
        View status = settingsRow(R.drawable.ic_wifi, L.s(R.string.status), "", null, v -> {
            String err = LocalSendApp.getLastError();
            Engine en = engine();
            Ui.message(this, L.s(R.string.status), err != null ? L.s(R.string.could_not_start) + "\n" + err
                    : en != null && en.isRunning()
                    ? L.s(R.string.status_details, en.getLocalIp() + ":" + en.getListenPort(),
                                                        "LocalSend v" + Constants.PROTOCOL_VERSION + (en.isHttps() ? " (HTTPS)" : " (HTTP)"),
                            en.getFingerprint(),
                            LocalSendApp.describeSaveLocation())
                    : L.s(R.string.starting));
        });
        statusSubtitle = (TextView) status.getTag();
        net.addView(status);
                final Ui.Toggle encT = new Ui.Toggle(this, LocalSendApp.getEncryption());
        encT.setOnChange(() -> {
            LocalSendApp.setEncryption(encT.isChecked());
            Ui.toast(this, L.s(R.string.restarting));
            showTab(TAB_SETTINGS);
        });
        net.addView(settingsRow(R.drawable.ic_lock, L.s(R.string.encryption),
                L.s(LocalSendApp.getEncryption() ? R.string.encryption_sub : R.string.encryption_off_sub),
                encT, v -> encT.performClick()));
        if (TlsManager.oldTls() && LocalSendApp.getEncryption()) {
            TextView w = Ui.text(this, L.s(R.string.old_tls_warning), 13, p.error);
            Ui.pad(w, 60, 0, 16, 12);
            net.addView(w);
        }
        View fpRow = settingsRow(R.drawable.ic_info, L.s(R.string.fingerprint), "", null, v -> {
            Engine en = engine();
            if (en != null && en.getFingerprint() != null) Ui.copy(this, en.getFingerprint());
        });
        fingerprintSubtitle = (TextView) fpRow.getTag();
        net.addView(fpRow);
        net.addView(settingsRow(R.drawable.ic_refresh, L.s(R.string.restart_server), L.s(R.string.restart_server_sub), null, v -> {
            LocalSendApp.stopEngine();
            LocalSendApp.ensureEngine();
            Ui.toast(this, L.s(R.string.restarting));
        }));
        list.addView(net);

        // About
        list.addView(section(L.s(R.string.about)));
        LinearLayout about = group();
        about.addView(settingsRow(R.drawable.ic_info, "LocalSend Native " + versionName(),
                L.s(R.string.compatible_with, Constants.PROTOCOL_VERSION), null,
                v -> openUrl("https://github.com/aa30d/localsend-android-native")));
        about.addView(settingsRow(R.drawable.ic_link, L.s(R.string.localsend_protocol), "github.com/localsend/protocol", null,
                v -> openUrl("https://github.com/localsend/protocol")));
        list.addView(about);

        TextView foot = Ui.text(this, L.s(R.string.about_footer), 12, p.onSurfaceVariant);
        foot.setGravity(Gravity.CENTER);
        Ui.pad(foot, 0, 20, 0, 0);
        list.addView(foot, Ui.lp(Ui.MATCH, Ui.WRAP));

        col.addView(Ui.scroll(this, list), Ui.lp(Ui.MATCH, 0, 1f));
        refreshSettingsStatus();
        return col;
    }

    private LinearLayout group() {
        LinearLayout g = Ui.vbox(this);
        Ui.setBg(g, Ui.rounded(this, p.surfaceContainer, 24));
        Ui.pad(g, 0, 6, 0, 6);
        LinearLayout.LayoutParams lp = Ui.lp(Ui.MATCH, Ui.WRAP);
        lp.bottomMargin = Ui.dp(this, 8);
        g.setLayoutParams(lp);
        return g;
    }

    /** Settings row; the subtitle TextView is stored as the row's tag for later updates. */
    private View settingsRow(int icon, String title, String subtitle, View trailing, View.OnClickListener l) {
        LinearLayout row = Ui.hbox(this);
        Ui.pad(row, 20, 12, 16, 12);
        row.setMinimumHeight(Ui.dp(this, 56));
        row.addView(Ui.icon(this, icon, p.onSurfaceVariant, 24));
        LinearLayout txt = Ui.vbox(this);
        Ui.pad(txt, 20, 0, 12, 0);
        txt.addView(Ui.text(this, title, 16, p.onSurface));
        TextView sub = Ui.text(this, subtitle, 13, p.onSurfaceVariant);
        if (subtitle == null || subtitle.isEmpty()) sub.setVisibility(View.GONE);
        txt.addView(sub);
        row.addView(txt, Ui.lp(0, Ui.WRAP, 1f));
        if (trailing != null) row.addView(trailing);
        if (l != null) Ui.clickable(row, Color.TRANSPARENT, 0, l);
        row.setTag(sub);
        return row;
    }

    private void refreshSettingsStatus() {
        if (statusSubtitle == null) return;
        Engine e = engine();
        String s;
        if (e != null && e.isRunning()) s = L.s(R.string.running_on, "\u200E" + e.getLocalIp() + ":" + e.getListenPort() + "\u200E");
        else if (LocalSendApp.getLastError() != null) s = L.s(R.string.error_tap);
        else s = L.s(R.string.starting);
        statusSubtitle.setText(s);
        statusSubtitle.setVisibility(View.VISIBLE);
        if (fingerprintSubtitle != null && e != null && e.getFingerprint() != null) {
            String fp = e.getFingerprint();
            fingerprintSubtitle.setText(L.s(R.string.fingerprint_tap, fp.substring(0, Math.min(16, fp.length())) + "…"));
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Ui.copy(this, url);
        }
    }

    private void renameDevice() {
        Ui.prompt(this, L.s(R.string.device_name), LocalSendApp.getAlias(), L.s(R.string.device_name_hint),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, L.s(R.string.random),
                field -> {
                    field.setText(AliasGenerator.generate());
                    field.setSelection(field.getText().length());
                },
                text -> {
                    if (text.trim().isEmpty()) return;
                    LocalSendApp.setAlias(text.trim());
                    showTab(TAB_SETTINGS);
                });
    }

    private void chooseSaveFolder() {
        List<String> labels = new ArrayList<>();
        labels.add(L.s(R.string.save_default));
        final boolean saf = Build.VERSION.SDK_INT >= 21;
        if (saf) labels.add(L.s(R.string.choose_folder));
        labels.add(L.s(R.string.enter_folder_path));
        int selected = LocalSendApp.getSaveTreeUri() != null ? 1
                : LocalSendApp.getCustomSavePath() != null ? (saf ? 2 : 1) : 0;
        Ui.choose(this, L.s(R.string.save_to), labels.toArray(new String[0]), selected, i -> {
            if (i == 0) {
                LocalSendApp.resetSaveLocation();
                showTab(TAB_SETTINGS);
            } else if (saf && i == 1) {
                pickSaveTree();
            } else {
                Ui.prompt(this, L.s(R.string.folder_path), LocalSendApp.getSaveDir() != null
                                ? LocalSendApp.getSaveDir().getAbsolutePath() : "", "/storage/emulated/0/LocalSend",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, null, null, path -> {
                            if (path.trim().isEmpty()) return;
                            if (LocalSendApp.setCustomSavePath(path)) {
                                showTab(TAB_SETTINGS);
                            } else {
                                Ui.message(this, L.s(R.string.cannot_use_folder), L.s(R.string.not_writable, path.trim())
                            + (saf ? "\n" + L.s(R.string.try_choose_folder) : ""));
                            }
                        });
            }
        });
    }

    @android.annotation.TargetApi(21)
    private void pickSaveTree() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_SAVE_TREE);
        } catch (Exception e) {
            Ui.message(this, L.s(R.string.no_folder_picker), L.s(R.string.no_folder_picker_text));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SAVE_TREE && resultCode == RESULT_OK && data != null && data.getData() != null
                && Build.VERSION.SDK_INT >= 21) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception e) {
                Ui.message(this, L.s(R.string.cannot_use_folder), Engine.describeError(e));
                return;
            }
            LocalSendApp.setSaveTreeUri(tree.toString());
            showTab(TAB_SETTINGS);
        }
    }

    // ------------------------------------------------------------------ permissions

    /** Android 6-10 need WRITE_EXTERNAL_STORAGE for Download/LocalSend (11+ does not). */
    private void requestStorageIfNeeded() {
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 29
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            LocalSendApp.refreshSaveDir();
            if (!LocalSendApp.isUsingPublicSaveDir() && LocalSendApp.getCustomSavePath() == null
                    && LocalSendApp.getSaveTreeUri() == null) {
                Ui.toast(this, L.s(R.string.storage_denied));
            }
            if (tab == TAB_SETTINGS) showTab(TAB_SETTINGS);
        }
    }
}
