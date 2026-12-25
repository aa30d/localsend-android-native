package com.localsend.nativeclient;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Theme, window colours, engine lifecycle and shared dialogs for every screen. */
public abstract class BaseActivity extends Activity implements Hub.Observer, LocalSendApp.EngineStateListener {

    protected Palette p;
    private String paletteKey;
    private boolean resumed;
    private static final Set<String> shownRequests = new HashSet<>();
    /** Request sheets open on this screen (request id -> dialog), handed over on pause. */
    private final java.util.Map<String, Dialog> requestDialogs = new java.util.HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        p = Palette.get(this);
        paletteKey = p.dark + "/" + p.dynamic;
        setTheme(p.dark ? (p.dynamic ? R.style.AppTheme_Dark_Dynamic : R.style.AppTheme_Dark)
                : (p.dynamic ? R.style.AppTheme_Light_Dynamic : R.style.AppTheme_Light));
        super.onCreate(savedInstanceState);
        getWindow().setBackgroundDrawable(new ColorDrawable(p.bg));
        setBarColors(p.bg, p.bg);
    }

    protected void setBarColors(int status, int nav) {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 21) {
            w.setStatusBarColor(status);
            w.setNavigationBarColor(nav);
        }
        int flags = 0;
        if (!p.dark && Build.VERSION.SDK_INT >= 23) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (!p.dark && Build.VERSION.SDK_INT >= 27) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        w.getDecorView().setSystemUiVisibility(flags);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Palette now = Palette.get(this);
        if (!paletteKey.equals(now.dark + "/" + now.dynamic)) {
            recreate();
            return;
        }
        resumed = true;
        LocalSendApp.addEngineStateListener(this);
        Hub.get().addObserver(this);
        startEngineService();
        LocalSendApp.ensureEngine();
        onHub(Hub.EV_DEVICES | Hub.EV_STATUS | Hub.EV_MESSAGES | Hub.EV_PROGRESS | Hub.EV_INCOMING);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        LocalSendApp.removeEngineStateListener(this);
        Hub.get().removeObserver(this);
        // Undecided requests move to whichever screen comes next.
        for (java.util.Map.Entry<String, Dialog> e : new ArrayList<>(requestDialogs.entrySet())) {
            shownRequests.remove(e.getKey());
            if (e.getValue().isShowing()) e.getValue().dismiss();
        }
        requestDialogs.clear();
    }

    private void startEngineService() {
        Intent s = new Intent(this, LocalSendService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(s);
            } else {
                startService(s);
            }
        } catch (Exception e) {
            // Background start restrictions: the engine still runs while we're visible.
        }
    }

    @Override
    public void onEngineStateChanged() {
        onHub(Hub.EV_DEVICES | Hub.EV_STATUS);
    }

    @Override
    public final void onHub(int events) {
        if ((events & Hub.EV_INCOMING) != 0) showPendingRequests();
        onEvents(events);
    }

    /** Screen refresh hook (main thread). */
    protected void onEvents(int events) { }

    protected Engine engine() {
        return LocalSendApp.getEngine();
    }

    // ------------------------------------------------------------------ chrome

    /** Screen root: vertical layout on the background colour. */
    protected LinearLayout root() {
        LinearLayout r = Ui.vbox(this);
        r.setBackgroundColor(p.bg);
        return r;
    }

    /** 64dp top app bar with optional back arrow, a title and trailing actions. */
    protected LinearLayout topBar(CharSequence title, boolean back, View... actions) {
        LinearLayout bar = Ui.hbox(this);
        Ui.pad(bar, back ? 4 : 20, 4, 4, 4);
        bar.setMinimumHeight(Ui.dp(this, 64));
        if (back) {
            bar.addView(Ui.iconButton(this, R.drawable.ic_back, p.onSurface, v -> onBackPressed()));
            bar.addView(new View(this), Ui.lp(Ui.dp(this, 4), 1));
        }
        TextView t = Ui.oneLine(Ui.text(this, title, 22, p.onSurface));
        bar.addView(t, Ui.lp(0, Ui.WRAP, 1f));
        for (View a : actions) bar.addView(a);
        return bar;
    }

    // ------------------------------------------------------------------ incoming requests

    private void showPendingRequests() {
        if (!resumed || isFinishing()) return;
        for (final Models.PendingRequest r : new ArrayList<>(Hub.get().pending)) {
            if (shownRequests.contains(r.id)) continue;
            shownRequests.add(r.id);
            LinearLayout box = Ui.vbox(this);
            Ui.pad(box, 24, 0, 24, 0);
            LinearLayout head = Ui.hbox(this);
            head.addView(Ui.avatar(this, r.senderName, r.senderFingerprint, 48));
            LinearLayout txt = Ui.vbox(this);
            Ui.pad(txt, 16, 0, 0, 0);
            txt.addView(Ui.oneLine(Ui.bold(this, r.senderName, 18, p.onSurface)));
            int n = r.files != null ? r.files.length() : 0;
            txt.addView(Ui.body(this, "wants to send you " + n + (n == 1 ? " file" : " files")
                    + (r.totalSize > 0 ? " · " + Ui.size(r.totalSize) : "")));
            head.addView(txt, Ui.lp(0, Ui.WRAP, 1f));
            box.addView(head);
            if (r.files != null) {
                java.util.Iterator<String> it = r.files.keys();
                int shown = 0;
                LinearLayout list = Ui.vbox(this);
                Ui.pad(list, 0, 12, 0, 0);
                while (it.hasNext() && shown < 5) {
                    org.json.JSONObject f = r.files.optJSONObject(it.next());
                    if (f == null) continue;
                    String name = f.optString("fileName", "file");
                    int kind = FileKinds.of(name, f.optString("fileType", null));
                    LinearLayout row = Ui.hbox(this);
                    Ui.pad(row, 0, 4, 0, 4);
                    row.addView(Ui.icon(this, FileKinds.icon(kind), FileKinds.tint(kind), 20));
                    TextView tv = Ui.oneLine(Ui.text(this, name, 14, p.onSurface));
                    Ui.pad(tv, 12, 0, 0, 0);
                    row.addView(tv, Ui.lp(0, Ui.WRAP, 1f));
                    list.addView(row);
                    shown++;
                }
                if (n > shown) list.addView(Ui.body(this, "+ " + (n - shown) + " more"));
                box.addView(list);
            }
            final Dialog[] d = new Dialog[1];
            LinearLayout outer = Ui.vbox(this);
            outer.addView(box);
            outer.addView(Ui.buttonRow(this,
                    Ui.button(this, "Decline", Ui.BTN_TEXT, v -> {
                        requestDialogs.remove(r.id);
                        d[0].dismiss();
                        Hub.get().decline(r);
                    }),
                    Ui.button(this, "Accept", Ui.BTN_FILLED, v -> {
                        requestDialogs.remove(r.id);
                        d[0].dismiss();
                        Hub.get().accept(r);
                    })));
            d[0] = Ui.sheet(this, "Incoming transfer", outer);
            d[0].setCanceledOnTouchOutside(false);
            d[0].setCancelable(false);
            d[0].show();
            requestDialogs.put(r.id, d[0]);
            // Close the dialog if the request expires or is handled elsewhere.
            final Hub.Observer watcher = new Hub.Observer() {
                @Override
                public void onHub(int events) {
                    if (!Hub.get().pending.contains(r) && d[0].isShowing()) {
                        requestDialogs.remove(r.id);
                        d[0].dismiss();
                    }
                }
            };
            Hub.get().addObserver(watcher);
            d[0].setOnDismissListener(di -> Hub.get().removeObserver(watcher));
        }
    }

    // ------------------------------------------------------------------ device picker

    public interface DeviceCallback {
        void onDevice(Models.DiscoveredDevice d);
    }

    /** Bottom sheet listing nearby (and recent) devices, plus "enter address". */
    protected void pickDevice(final DeviceCallback cb) {
        final LinearLayout box = Ui.vbox(this);
        final LinearLayout list = Ui.vbox(this);
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        LinearLayout.LayoutParams slp = Ui.lp(Ui.MATCH, Ui.WRAP);
        box.addView(sv, slp);
        final Dialog[] d = new Dialog[1];
        final Runnable render = new Runnable() {
            @Override
            public void run() {
                list.removeAllViews();
                List<Models.DiscoveredDevice> devs = Hub.get().devices();
                Set<String> seen = new HashSet<>();
                if (devs.isEmpty()) {
                    LinearLayout row = Ui.hbox(BaseActivity.this);
                    Ui.pad(row, 24, 8, 24, 16);
                    android.widget.ProgressBar pb = new android.widget.ProgressBar(BaseActivity.this);
                    row.addView(pb, Ui.lp(Ui.dp(BaseActivity.this, 24), Ui.dp(BaseActivity.this, 24)));
                    TextView t = Ui.body(BaseActivity.this,
                            "Looking for devices… Open LocalSend on the other device and connect both to the same network.");
                    Ui.pad(t, 16, 0, 0, 0);
                    row.addView(t, Ui.lp(0, Ui.WRAP, 1f));
                    list.addView(row);
                }
                for (final Models.DiscoveredDevice dev : devs) {
                    seen.add(MessageStore.keyFor(dev.fingerprint, dev.ip));
                    list.addView(deviceRow(dev, true, v -> {
                        d[0].dismiss();
                        cb.onDevice(dev);
                    }));
                }
                boolean header = false;
                for (MessageStore.Conversation c : Hub.get().store.list()) {
                    if (seen.contains(c.key) || c.ip == null) continue;
                    if (!header) {
                        TextView h = Ui.bold(BaseActivity.this, "Recent", 14, p.primary);
                        Ui.pad(h, 24, 12, 24, 4);
                        list.addView(h);
                        header = true;
                    }
                    final Models.DiscoveredDevice dev = c.asDevice();
                    list.addView(deviceRow(dev, false, v -> {
                        d[0].dismiss();
                        cb.onDevice(dev);
                    }));
                }
            }
        };
        render.run();
        box.addView(Ui.buttonRow(this,
                Ui.button(this, "Enter address", Ui.BTN_TEXT, v -> {
                    d[0].dismiss();
                    askAddress(cb);
                }),
                Ui.button(this, "Scan again", Ui.BTN_TONAL, v -> {
                    Engine e = engine();
                    if (e != null) e.discover(3000);
                    Ui.toast(this, "Scanning the network…");
                })));
        d[0] = Ui.sheet(this, "Send to", box);
        final Hub.Observer o = events -> {
            if ((events & Hub.EV_DEVICES) != 0 && d[0].isShowing()) render.run();
        };
        Hub.get().addObserver(o);
        d[0].setOnDismissListener(di -> Hub.get().removeObserver(o));
        d[0].show();
        Engine e = engine();
        if (e != null && e.getDevices().isEmpty()) e.discover(2500);
    }

    protected View deviceRow(Models.DiscoveredDevice dev, boolean online, View.OnClickListener l) {
        LinearLayout row = Ui.hbox(this);
        Ui.pad(row, 24, 10, 24, 10);
        row.addView(Ui.circleIcon(this, Ui.deviceIcon(dev.deviceType),
                online ? p.primaryContainer : p.surfaceContainerHigh,
                online ? p.onPrimaryContainer : p.onSurfaceVariant, 44, 24));
        LinearLayout txt = Ui.vbox(this);
        Ui.pad(txt, 16, 0, 0, 0);
        txt.addView(Ui.oneLine(Ui.text(this, dev.alias, 16, p.onSurface)));
        String sub = (dev.deviceModel != null && !dev.deviceModel.isEmpty() ? dev.deviceModel + " · " : "")
                + dev.ip + (online ? "" : " · offline?");
        txt.addView(Ui.oneLine(Ui.text(this, sub, 13, p.onSurfaceVariant)));
        row.addView(txt, Ui.lp(0, Ui.WRAP, 1f));
        row.addView(Ui.icon(this, R.drawable.ic_chevron_right, p.onSurfaceVariant, 20));
        Ui.clickable(row, Color.TRANSPARENT, 0, l);
        return row;
    }

    /** "Send to address" like the official app: IP (and optional port). */
    protected void askAddress(final DeviceCallback cb) {
        Ui.prompt(this, "Enter address", null, "192.168.1.20 or 192.168.1.20:53317",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, null, null, text -> {
                    String s = text.trim();
                    if (s.isEmpty()) return;
                    int port = Constants.PORT;
                    int colon = s.lastIndexOf(':');
                    if (colon > 0) {
                        try {
                            port = Integer.parseInt(s.substring(colon + 1));
                        } catch (NumberFormatException ignored) { }
                        s = s.substring(0, colon);
                    }
                    final Engine e = engine();
                    if (e == null) {
                        Ui.toast(this, "Not running yet");
                        return;
                    }
                    Ui.toast(this, "Connecting to " + s + "…");
                    final String ip = s;
                    e.addDeviceByIp(ip, port, (device, error) -> runOnUiThread(() -> {
                        if (isFinishing()) return;
                        if (device != null) {
                            cb.onDevice(device);
                        } else {
                            Ui.message(this, "Cannot reach " + ip, error != null ? error : "No answer");
                        }
                    }));
                });
    }

    protected void openChat(String key) {
        Intent i = new Intent(this, ChatActivity.class);
        i.putExtra(ChatActivity.EXTRA_KEY, key);
        startActivity(i);
    }

    /** Empty-state block: big tinted icon, title, text. */
    protected View emptyState(int icon, String title, String text) {
        LinearLayout box = Ui.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.pad(box, 32, 32, 32, 32);
        box.addView(Ui.circleIcon(this, icon, p.secondaryContainer, p.onSecondaryContainer, 72, 36));
        TextView t = Ui.bold(this, title, 18, p.onSurface);
        t.setGravity(Gravity.CENTER);
        Ui.pad(t, 0, 16, 0, 4);
        box.addView(t);
        TextView b = Ui.body(this, text);
        b.setGravity(Gravity.CENTER);
        box.addView(b);
        return box;
    }

    protected ImageView actionIcon(int res, View.OnClickListener l) {
        return Ui.iconButton(this, res, p.onSurfaceVariant, l);
    }
}
