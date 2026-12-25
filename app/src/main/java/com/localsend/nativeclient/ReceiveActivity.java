package com.localsend.nativeclient;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** "Ready to receive": this device's address as text and QR code, live status, offline help. */
public final class ReceiveActivity extends BaseActivity {

    private LinearLayout content;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String renderedKey;
    private LinearLayout statusBox;
    private long openedAt;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            render(false);
            handler.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        openedAt = System.currentTimeMillis();
        LinearLayout root = root();
        root.addView(topBar("Receive", true));
        content = Ui.vbox(this);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.pad(content, 20, 4, 20, 24);
        root.addView(Ui.scroll(this, content), Ui.lp(Ui.MATCH, 0, 1f));

        LinearLayout autoRow = Ui.hbox(this);
        autoRow.setBackgroundColor(p.surfaceContainer);
        Ui.pad(autoRow, 20, 10, 16, 12);
        LinearLayout at = Ui.vbox(this);
        at.addView(Ui.text(this, "Accept automatically", 15, p.onSurface));
        at.addView(Ui.text(this, "Off: you're asked before each transfer", 12, p.onSurfaceVariant));
        autoRow.addView(at, Ui.lp(0, Ui.WRAP, 1f));
        final Ui.Toggle auto = new Ui.Toggle(this, LocalSendApp.getAutoAccept());
        auto.setOnChange(() -> LocalSendApp.setAutoAccept(auto.isChecked()));
        autoRow.addView(auto);
        root.addView(autoRow);
        setBarColors(p.bg, p.surfaceContainer);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(poll);
    }

    @Override
    protected void onEvents(int events) {
        if (content == null) return;
        if ((events & (Hub.EV_STATUS | Hub.EV_DEVICES)) != 0) render(false);
        if ((events & (Hub.EV_PROGRESS | Hub.EV_MESSAGES)) != 0) renderStatus();
    }

    // ------------------------------------------------------------------ network

    static final class Addr {
        final String ip;
        final String label;

        Addr(String ip, String label) {
            this.ip = ip;
            this.label = label;
        }
    }

    /** IPv4 addresses on local networks (Wi-Fi, hotspot, Ethernet, USB), mobile data excluded. */
    static List<Addr> lanAddresses() {
        List<Addr> out = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String n = nif.getName().toLowerCase(Locale.US);
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("pdp") || n.startsWith("v4-")
                        || n.startsWith("dummy") || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("clat")) {
                    continue;
                }
                for (InetAddress a : Collections.list(nif.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String label = n.startsWith("wlan0") ? "Wi-Fi"
                            : n.startsWith("swlan") || n.startsWith("ap") || n.startsWith("wlan") ? "Hotspot"
                            : n.startsWith("eth") ? "Ethernet"
                            : n.startsWith("rndis") || n.startsWith("usb") ? "USB tethering" : n;
                    if (n.startsWith("wlan0")) out.add(0, new Addr(a.getHostAddress(), label));
                    else out.add(new Addr(a.getHostAddress(), label));
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    // ------------------------------------------------------------------ rendering

    private void render(boolean force) {
        Engine e = engine();
        boolean running = e != null && e.isRunning();
        List<Addr> addrs = lanAddresses();
        StringBuilder k = new StringBuilder(running + "|" + LocalSendApp.getAlias());
        for (Addr a : addrs) k.append('|').append(a.ip);
        String key = k.toString();
        if (!force && key.equals(renderedKey)) return;
        renderedKey = key;
        content.removeAllViews();

        if (addrs.isEmpty()) {
            content.addView(emptyState(R.drawable.ic_wifi_off, "You're offline",
                    "Connect both devices to the same Wi-Fi, or turn on a hotspot here and connect the other device to it. No internet needed."));
            content.addView(Ui.button(this, "Connect to Wi-Fi", Ui.BTN_FILLED, v -> openSettings(Settings.ACTION_WIFI_SETTINGS)),
                    Ui.lpm(this, Ui.MATCH, Ui.WRAP, 24, 0, 24, 8));
            content.addView(Ui.button(this, "Turn on hotspot", Ui.BTN_OUTLINED, v -> openHotspot()),
                    Ui.lpm(this, Ui.MATCH, Ui.WRAP, 24, 0, 24, 8));
            TextView note = Ui.text(this, "This page updates by itself when a network is available.", 12, p.onSurfaceVariant);
            note.setGravity(Gravity.CENTER);
            Ui.pad(note, 24, 12, 24, 0);
            content.addView(note);
            statusBox = null;
            return;
        }

        String ip = addrs.get(0).ip;
        if (running) {
            String engineIp = e.getLocalIp();
            for (Addr a : addrs) if (a.ip.equals(engineIp)) ip = engineIp;
        }
        int port = running ? e.getListenPort() : Constants.PORT;
        final String address = ip + ":" + port;
        String label = addrs.get(0).label;
        for (Addr a : addrs) if (a.ip.equals(ip)) label = a.label;

        LinearLayout card = Ui.vbox(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.pad(card, 24, 24, 24, 20);
        Ui.setBg(card, Ui.rounded(this, p.surfaceContainer, 28));
        int qr = Math.min(Ui.dp(this, 240), getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 120));
        card.addView(new QrView(this, address), Ui.lp(qr, qr));
        TextView hint = Ui.body(this, "Scan this code, or enter this address on the sending device (\"Send to address\")");
        hint.setGravity(Gravity.CENTER);
        Ui.pad(hint, 0, 16, 0, 8);
        card.addView(hint);
        TextView addr = Ui.bold(this, address, 24, p.primary);
        addr.setGravity(Gravity.CENTER);
        Ui.clickable(addr, Color.TRANSPARENT, 12, v -> Ui.copy(this, address));
        Ui.pad(addr, 12, 4, 12, 4);
        card.addView(addr);
        TextView who = Ui.text(this, "Visible as " + LocalSendApp.getAlias() + " · " + label, 13, p.onSurfaceVariant);
        who.setGravity(Gravity.CENTER);
        card.addView(who);
        LinearLayout.LayoutParams clp = Ui.lp(Ui.MATCH, Ui.WRAP);
        content.addView(card, clp);

        if (addrs.size() > 1) {
            StringBuilder sb = new StringBuilder("Also reachable at ");
            boolean first = true;
            for (Addr a : addrs) {
                if (a.ip.equals(ip)) continue;
                if (!first) sb.append(", ");
                sb.append(a.ip).append(" (").append(a.label).append(')');
                first = false;
            }
            TextView also = Ui.text(this, sb, 12, p.onSurfaceVariant);
            also.setGravity(Gravity.CENTER);
            Ui.pad(also, 8, 8, 8, 0);
            content.addView(also);
        }

        statusBox = Ui.vbox(this);
        statusBox.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.pad(statusBox, 0, 16, 0, 0);
        content.addView(statusBox, Ui.lp(Ui.MATCH, Ui.WRAP));
        renderStatus();
    }

    private void renderStatus() {
        if (statusBox == null) return;
        statusBox.removeAllViews();
        Engine e = engine();
        Models.Progress pr = Hub.get().receiveProgress;
        if (pr != null) {
            LinearLayout card = Ui.vbox(this);
            Ui.pad(card, 20, 16, 20, 16);
            Ui.setBg(card, Ui.rounded(this, p.secondaryContainer, 24));
            card.addView(Ui.oneLine(Ui.bold(this, "Receiving from " + pr.peer, 16, p.onSecondaryContainer)));
            card.addView(Ui.oneLine(Ui.text(this, pr.currentFile != null ? pr.currentFile : "…", 13, p.onSecondaryContainer)));
            Ui.Bar bar = new Ui.Bar(this);
            bar.setProgress(RateMeter.percent(pr));
            LinearLayout.LayoutParams bl = Ui.lp(Ui.MATCH, Ui.dp(this, 6));
            bl.topMargin = Ui.dp(this, 10);
            card.addView(bar, bl);
            TextView sp = Ui.text(this, RateMeter.describe(pr), 12, p.onSecondaryContainer);
            Ui.pad(sp, 0, 6, 0, 0);
            card.addView(sp);
            statusBox.addView(card, Ui.lp(Ui.MATCH, Ui.WRAP));
            return;
        }
        final String last = Hub.get().lastIncomingKey;
        final MessageStore.Conversation c = last != null ? Hub.get().store.get(last) : null;
        MessageStore.Message lm = c != null ? c.last() : null;
        if (c != null && lm != null && !lm.outgoing && lm.time >= openedAt - 1000) {
            LinearLayout card = Ui.hbox(this);
            Ui.pad(card, 16, 12, 12, 12);
            Ui.setBg(card, Ui.rounded(this, p.secondaryContainer, 24));
            card.addView(Ui.circleIcon(this, R.drawable.ic_check, p.primary, p.onPrimary, 36, 20));
            LinearLayout t = Ui.vbox(this);
            Ui.pad(t, 12, 0, 8, 0);
            t.addView(Ui.oneLine(Ui.bold(this, "From " + c.alias, 15, p.onSecondaryContainer)));
            t.addView(Ui.oneLine(Ui.text(this, MainActivity.previewOf(lm), 13, p.onSecondaryContainer)));
            card.addView(t, Ui.lp(0, Ui.WRAP, 1f));
            card.addView(Ui.button(this, "Open", Ui.BTN_FILLED, v -> openChat(c.key)));
            statusBox.addView(card, Ui.lp(Ui.MATCH, Ui.WRAP));
            statusBox.addView(Ui.space(this, 12));
        }
        LinearLayout pill = Ui.hbox(this);
        Ui.pad(pill, 14, 8, 16, 8);
        Ui.setBg(pill, Ui.rounded(this, p.surfaceContainerHigh, 20));
        boolean running = e != null && e.isRunning();
        View dot = new View(this);
        Ui.setBg(dot, Ui.oval(running ? p.success : p.outline));
        pill.addView(dot, Ui.lp(Ui.dp(this, 8), Ui.dp(this, 8)));
        TextView pt = Ui.text(this, running ? "Waiting for sender…"
                : LocalSendApp.getLastError() != null ? "Could not start — see Settings" : "Starting…", 14, p.onSurface);
        Ui.pad(pt, 10, 0, 0, 0);
        pill.addView(pt);
        LinearLayout.LayoutParams pl = Ui.lp(Ui.WRAP, Ui.WRAP);
        pl.gravity = Gravity.CENTER_HORIZONTAL;
        statusBox.addView(pill, pl);
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception ignored) { }
        }
    }

    /** Opens the tethering screen (not a public intent; falls back to wireless settings). */
    private void openHotspot() {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.setClassName("com.android.settings", "com.android.settings.TetherSettings");
        try {
            startActivity(i);
        } catch (Exception e) {
            openSettings(Settings.ACTION_WIRELESS_SETTINGS);
        }
    }

    /** Black-on-white QR code (always light, for scanners), drawn from {@link QrCode}. */
    static final class QrView extends View {
        private final QrCode qr;
        private final Paint paint = new Paint();
        private final RectF rect = new RectF();

        QrView(Context c, String text) {
            super(c);
            qr = QrCode.encode(text);
            paint.setColor(Color.BLACK);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = Math.min(getWidth(), getHeight());
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(Color.WHITE);
            rect.set(0, 0, w, w);
            float radius = w / 16f;
            canvas.drawRoundRect(rect, radius, radius, bg);
            int quiet = 3;
            int n = qr.size + quiet * 2;
            float cell = w / n;
            for (int y = 0; y < qr.size; y++) {
                for (int x = 0; x < qr.size; x++) {
                    if (!qr.get(x, y)) continue;
                    float l = (x + quiet) * cell;
                    float t = (y + quiet) * cell;
                    canvas.drawRect(l, t, l + cell + 0.5f, t + cell + 0.5f, paint);
                }
            }
        }
    }
}
