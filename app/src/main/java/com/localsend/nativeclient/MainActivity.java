package com.localsend.nativeclient;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class MainActivity extends Activity
        implements Engine.EngineListener, LocalSendApp.EngineStateListener {

    private static final int REQ_PICK_FILES = 1;

    private Engine engine;

    // tabs
    private LinearLayout pageSend, pageReceive, pageApps;
    private View pageSettings;
    private Button tabSend, tabReceive, tabApps, tabSettings;

    // send
    private ListView outboxList, deviceList;
    private TextView sendStatus, outboxLabel, sendSpeed;
    private android.widget.ProgressBar sendProgress;
    private boolean sendBusy;
    private final List<Models.OutboxItem> outbox = new ArrayList<>();
    private OutboxAdapter outboxAdapter;

    // receive
    private CheckBox autoAccept;
    private ListView transferList;
    private TextView receiveStatus, receiveSpeed;
    private android.widget.ProgressBar receiveProgress;
    private final List<Object> transferItems = new ArrayList<>();
    private final List<Models.PendingRequest> pendingList = new ArrayList<>();
    private TransferAdapter transferAdapter;

    // apps
    private GridView appsGrid;
    private Button btnAppsSend;
    private CheckBox showSystemApps;
    private TextView appsEmpty;
    private int appsLoadGen; // ignore results of superseded loads
    private final List<Models.AppEntry> apps = new ArrayList<>();
    private final Set<String> selectedPackages = new HashSet<>();
    private AppAdapter appAdapter;

    // settings
    private EditText editAlias;
    private TextView textSaveDir, textStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();

        tabSend.setOnClickListener(v -> showTab(0));
        tabReceive.setOnClickListener(v -> showTab(1));
        tabApps.setOnClickListener(v -> showTab(2));
        tabSettings.setOnClickListener(v -> showTab(3));

        setupSendPage();
        setupReceivePage();
        setupAppsPage();
        setupSettingsPage();

        outboxAdapter = new OutboxAdapter();
        outboxList.setAdapter(outboxAdapter);
        outboxList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                outbox.remove(position);
                refreshOutbox();
            }
        });

        transferAdapter = new TransferAdapter();
        transferList.setAdapter(transferAdapter);

        appAdapter = new AppAdapter();
        appsGrid.setAdapter(appAdapter);
        updateGridColumns();
        // Recompute once the real width is known, and on every later width change
        // (rotation, split screen, freeform windows).
        appsGrid.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (appsGrid.getWidth() > 0 && appsGrid.getWidth() != gridWidthPx) {
                            updateGridColumns();
                        }
                    }
                });

        loadApps();

        makeCopyable(sendStatus);
        makeCopyable(receiveStatus);
        makeCopyable(textStatus);

        showTab(0);
        requestStorageIfNeeded();
        handleShareIntent(getIntent());
        if (getIntent() != null && getIntent().getBooleanExtra("selftest_tls", false)) {
            SelfTest.runAsync(getApplicationContext());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    /** Files shared into this app from other apps (ACTION_SEND / SEND_MULTIPLE). */
    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        int added = 0;
        if (Intent.ACTION_SEND.equals(action)) {
            Object o = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (o instanceof Uri && addUri((Uri) o)) added++;
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<android.os.Parcelable> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                for (android.os.Parcelable o : list) {
                    if (o instanceof Uri && addUri((Uri) o)) added++;
                }
            }
        } else {
            return;
        }
        intent.setAction(null); // don't re-add on rotation
        refreshOutbox();
        showTab(0);
        if (added > 0) Toast.makeText(this, getString(R.string.added_n_files, added), Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------
    // Copyable errors
    // ------------------------------------------------------------------

    /** Long-press copies the text; tap shows it in a dialog with a Copy button. */
    private void makeCopyable(final TextView tv) {
        if (tv == null) return;
        tv.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                CharSequence t = tv.getText();
                if (t == null || t.length() == 0) return false;
                copyToClipboard(t.toString());
                return true;
            }
        });
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CharSequence t = tv.getText();
                if (t != null && t.length() > 0) showTextDialog(null, t.toString());
            }
        });
    }

    private void copyToClipboard(String text) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("LocalSend", text));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        }
    }

    /** A dialog whose text can be selected and copied (for error messages). */
    void showTextDialog(String title, final String message) {
        if (isFinishing()) return;
        TextView tv = new TextView(this);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        tv.setText(message);
        tv.setTextIsSelectable(true);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setView(sv)
                .setPositiveButton(R.string.btn_copy, (d, w) -> copyToClipboard(message))
                .setNegativeButton(R.string.btn_close, null);
        if (title != null) b.setTitle(title);
        b.show();
    }

    private static final int REQ_STORAGE = 2;

    /** Android 6-10 need WRITE_EXTERNAL_STORAGE for Download/LocalSend (11+ does not). */
    private void requestStorageIfNeeded() {
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 29
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            LocalSendApp.refreshSaveDir();
            refreshStatus();
            if (!LocalSendApp.isUsingPublicSaveDir()) {
                Toast.makeText(this, R.string.storage_denied, Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        LocalSendApp.addEngineStateListener(this);
        // Foreground service keeps the receiver alive while the app is in the background;
        // it is stopped again when the app is closed (see onDestroy / onTaskRemoved).
        startEngineService();
        LocalSendApp.ensureEngine();
        bindEngine();
    }

    @Override
    protected void onPause() {
        super.onPause();
        LocalSendApp.removeEngineStateListener(this);
        if (engine != null) engine.setListener(null);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Back-pressed out of the app (not a rotation): stop the server, free the ports.
        if (isFinishing()) {
            LocalSendApp.shutdown();
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateGridColumns();
    }

    private int gridWidthPx = -1;
    private int appIconPx;

    /**
     * At least 4 columns, more on wide screens (~1 per 100dp). The column width is computed
     * from the grid's real width so the cells always span the full row (no gap at the edges
     * on tablets), and icons grow with the cells.
     */
    private void updateGridColumns() {
        if (appsGrid == null) return;
        float d = getResources().getDisplayMetrics().density;
        int width = appsGrid.getWidth() - appsGrid.getPaddingLeft() - appsGrid.getPaddingRight();
        if (width <= 0) width = getResources().getDisplayMetrics().widthPixels;
        gridWidthPx = appsGrid.getWidth();
        int cols = Math.max(4, (int) (width / d / 100));
        int spacing = Math.round(4 * d);
        int colWidth = Math.max(1, (width - spacing * (cols - 1)) / cols);
        appsGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        appsGrid.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        appsGrid.setHorizontalSpacing(spacing);
        appsGrid.setColumnWidth(colWidth);
        appsGrid.setNumColumns(cols);
        appIconPx = (int) Math.max(48 * d, Math.min(72 * d, colWidth * 0.55f));
        if (appAdapter != null) appAdapter.notifyDataSetChanged();
    }

    private void bindEngine() {
        engine = LocalSendApp.getEngine();
        if (engine != null) {
            engine.setListener(this);
            autoAccept.setChecked(engine.isAutoAccept());
        }
        refreshStatus();
        refreshDevices();
        refreshTransfers();
        refreshOutbox();
    }

    private void startEngineService() {
        Intent s = new Intent(this, LocalSendService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(s);
        } else {
            startService(s);
        }
    }

    // ------------------------------------------------------------------
    // View binding
    // ------------------------------------------------------------------

    private void bindViews() {
        pageSend = findViewById(R.id.page_send);
        pageReceive = findViewById(R.id.page_receive);
        pageApps = findViewById(R.id.page_apps);
        pageSettings = findViewById(R.id.page_settings);
        tabSend = findViewById(R.id.tab_send);
        tabReceive = findViewById(R.id.tab_receive);
        tabApps = findViewById(R.id.tab_apps);
        tabSettings = findViewById(R.id.tab_settings);

        outboxList = findViewById(R.id.outbox_list);
        deviceList = findViewById(R.id.device_list);
        sendStatus = findViewById(R.id.send_status);
        sendSpeed = findViewById(R.id.send_speed);
        sendProgress = findViewById(R.id.send_progress);
        receiveSpeed = findViewById(R.id.receive_speed);
        receiveProgress = findViewById(R.id.receive_progress);
        outboxLabel = findViewById(R.id.outbox_label);

        autoAccept = findViewById(R.id.auto_accept);
        transferList = findViewById(R.id.transfer_list);
        receiveStatus = findViewById(R.id.receive_status);

        appsGrid = findViewById(R.id.apps_grid);
        btnAppsSend = findViewById(R.id.btn_apps_send);
        showSystemApps = findViewById(R.id.check_show_system);
        appsEmpty = findViewById(R.id.apps_empty);

        editAlias = findViewById(R.id.edit_alias);
        textSaveDir = findViewById(R.id.text_save_dir);
        textStatus = findViewById(R.id.text_status);
    }

    private void showTab(int idx) {
        pageSend.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        pageReceive.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        pageApps.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);

        int sel = 0xFFFDD835, unsel = 0xFFFFFFFF;
        tabSend.setTextColor(idx == 0 ? sel : unsel);
        tabReceive.setTextColor(idx == 1 ? sel : unsel);
        tabApps.setTextColor(idx == 2 ? sel : unsel);
        tabSettings.setTextColor(idx == 3 ? sel : unsel);
    }

    // ------------------------------------------------------------------
    // Send page
    // ------------------------------------------------------------------

    private void setupSendPage() {
        findViewById(R.id.btn_add_files).setOnClickListener(v -> pickFiles());
        findViewById(R.id.btn_add_apps).setOnClickListener(v -> showTab(2));
        findViewById(R.id.btn_clear).setOnClickListener(v -> {
            outbox.clear();
            refreshOutbox();
        });
        findViewById(R.id.btn_scan).setOnClickListener(v -> {
            if (engine != null) engine.discover(3000);
            Toast.makeText(this, "Scanning…", Toast.LENGTH_SHORT).show();
        });

        DeviceAdapter deviceAdapter = new DeviceAdapter();
        deviceList.setAdapter(deviceAdapter);
        deviceList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                sendToDevice(position);
            }
        });
        this.deviceAdapterRef = deviceAdapter;
    }

    private DeviceAdapter deviceAdapterRef;

    private void sendToDevice(int position) {
        if (engine == null) {
            Toast.makeText(this, R.string.not_running, Toast.LENGTH_SHORT).show();
            return;
        }
        if (outbox.isEmpty()) {
            Toast.makeText(this, R.string.toast_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        List<Models.DiscoveredDevice> devs = engine.getDevices();
        if (position < 0 || position >= devs.size()) return;
        final Models.DiscoveredDevice target = devs.get(position);
        if (sendBusy) {
            Toast.makeText(this, getString(R.string.sending_to, target.alias), Toast.LENGTH_SHORT).show();
            return;
        }
        sendBusy = true;
        sendStatus.setText(getString(R.string.sending_to, target.alias));
        sendProgress.setVisibility(View.VISIBLE);
        sendProgress.setIndeterminate(true);
        sendSpeed.setVisibility(View.GONE);
        final long started = android.os.SystemClock.elapsedRealtime();
        final Models.Progress[] last = new Models.Progress[1];
        engine.sendFiles(target, new ArrayList<>(outbox), new Engine.SendCallback() {
            @Override
            public void onStart() { }

            @Override
            public void onError(final String msg) {
                runOnUiThread(() -> {
                    sendBusy = false;
                    sendProgress.setVisibility(View.GONE);
                    sendSpeed.setVisibility(View.GONE);
                    String text = "Error: " + msg;
                    sendStatus.setText(text);
                    showTextDialog(getString(R.string.toast_failed), text);
                });
            }

            @Override
            public void onProgress(int done, int totalFiles) { }

            @Override
            public void onBytes(final Models.Progress p) {
                last[0] = p;
                runOnUiThread(() -> {
                    if (!sendBusy) return;
                    sendProgress.setIndeterminate(false);
                    sendProgress.setProgress(RateMeter.percent(p));
                    sendStatus.setText(getString(R.string.sending_file, target.alias,
                            p.currentFile != null ? p.currentFile : "…"));
                    sendSpeed.setVisibility(View.VISIBLE);
                    sendSpeed.setText(RateMeter.describe(p));
                });
            }

            @Override
            public void onDone(final int sent, final int totalFiles) {
                runOnUiThread(() -> {
                    sendBusy = false;
                    long ms = Math.max(1, android.os.SystemClock.elapsedRealtime() - started);
                    Models.Progress p = last[0];
                    long bytes = p != null ? p.bytesDone : 0;
                    sendProgress.setIndeterminate(false);
                    sendProgress.setProgress(1000);
                    sendSpeed.setVisibility(View.GONE);
                    sendStatus.setText(getString(R.string.sent_detail, sent, totalFiles,
                            RateMeter.formatBytes(bytes), formatDuration(ms),
                            RateMeter.formatBytes(bytes * 1000L / ms)));
                    Toast.makeText(MainActivity.this, R.string.toast_sent, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private static String formatDuration(long ms) {
        long s = ms / 1000;
        if (s < 1) return ms + " ms";
        if (s < 60) return String.format(java.util.Locale.US, "%.1f s", ms / 1000f);
        return (s / 60) + "m " + (s % 60) + "s";
    }

    private void pickFiles() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (Build.VERSION.SDK_INT >= 18) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        startActivityForResult(intent, REQ_PICK_FILES);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == RESULT_OK && data != null) {
            if (Build.VERSION.SDK_INT >= 16 && data.getClipData() != null) {
                android.content.ClipData cd = data.getClipData();
                for (int i = 0; i < cd.getItemCount(); i++) {
                    addUri(cd.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                addUri(data.getData());
            }
            refreshOutbox();
        }
    }

    /**
     * Adds a picked/shared file. The content is streamed straight from the provider when
     * sending (no copy into the cache), so huge videos work and nothing is duplicated.
     */
    private boolean addUri(Uri uri) {
        if (uri == null) return false;
        String name = null;
        long size = -1;
        String err = null;
        try {
            if (Build.VERSION.SDK_INT >= 19) {
                // Keep access across restarts where the provider allows it (documents UI).
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) { }
            }
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                File f = new File(uri.getPath());
                name = f.getName();
                if (f.isFile()) size = f.length();
            } else {
                Cursor c = null;
                try {
                    c = getContentResolver().query(uri, null, null, null, null);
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
            // Probe now so the user sees a real error immediately instead of at send time.
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) throw new java.io.IOException("Provider returned no data stream");
            is.close();
        } catch (Exception e) {
            err = Engine.describeError(e);
        }
        if (err != null) {
            showTextDialog(getString(R.string.error_title), getString(R.string.read_failed,
                    name != null ? name : String.valueOf(uri), err) + "\n\nURI: " + uri);
            return false;
        }
        String mime = null;
        try {
            mime = getContentResolver().getType(uri);
        } catch (Exception ignored) { }
        outbox.add(Models.OutboxItem.forUri(uri.toString(), name, size, mime));
        return true;
    }

    private void refreshOutbox() {
        outboxLabel.setText(outbox.isEmpty()
                ? getString(R.string.outbox_empty)
                : "Outbox (" + outbox.size() + ")");
        if (outboxAdapter != null) outboxAdapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------
    // Receive page
    // ------------------------------------------------------------------

    private void setupReceivePage() {
        autoAccept.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (engine != null) engine.setAutoAccept(isChecked);
                LocalSendApp.setAutoAccept(isChecked);
            }
        });

        Button enableInstall = findViewById(R.id.btn_enable_install);
        if (Build.VERSION.SDK_INT >= 26) {
            enableInstall.setVisibility(View.VISIBLE);
            enableInstall.setOnClickListener(v -> ApkUtils.openInstallSettings(this));
        } else {
            enableInstall.setVisibility(View.GONE);
        }
    }

    private void refreshTransfers() {
        transferItems.clear();
        transferItems.addAll(pendingList);
        if (engine != null) transferItems.addAll(engine.getTransfers());
        if (transferAdapter != null) transferAdapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------
    // Apps page
    // ------------------------------------------------------------------

    private void setupAppsPage() {
        btnAppsSend.setOnClickListener(v -> {
            if (selectedPackages.isEmpty()) {
                Toast.makeText(this, "Select apps first", Toast.LENGTH_SHORT).show();
                return;
            }
            outbox.clear();
            for (Models.AppEntry e : apps) {
                if (selectedPackages.contains(e.packageName)) {
                    outbox.add(new Models.OutboxItem(
                            Models.OutboxItem.TYPE_APP, null, e.packageName, e.label));
                }
            }
            selectedPackages.clear();
            if (appAdapter != null) appAdapter.notifyDataSetChanged();
            updateAppsButton();
            refreshOutbox();
            showTab(0);
            Toast.makeText(this, "Apps added — pick a device to send", Toast.LENGTH_SHORT).show();
        });

        showSystemApps.setChecked(getSharedPreferences("localsend", MODE_PRIVATE)
                .getBoolean("showSystemApps", false));
        showSystemApps.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                getSharedPreferences("localsend", MODE_PRIVATE).edit()
                        .putBoolean("showSystemApps", checked).apply();
                loadApps();
            }
        });

        appsGrid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Models.AppEntry e = apps.get(position);
                if (!selectedPackages.remove(e.packageName)) selectedPackages.add(e.packageName);
                appAdapter.notifyDataSetChanged();
                updateAppsButton();
            }
        });
        appsGrid.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                Models.AppEntry e = apps.get(position);
                Toast.makeText(MainActivity.this, e.label + "\n" + e.packageName + "\n"
                        + formatSize(e.size) + (e.split ? " · split APK" : ""), Toast.LENGTH_LONG).show();
                return true;
            }
        });
    }

    private void updateAppsButton() {
        int n = selectedPackages.size();
        btnAppsSend.setText(n == 0 ? getString(R.string.apps_send_none) : getString(R.string.apps_send_n, n));
        btnAppsSend.setEnabled(n > 0);
    }

    private static String formatSize(long b) {
        if (b >= 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f MB", b / (1024f * 1024f));
        return (b / 1024) + " KB";
    }

    private void loadApps() {
        final boolean includeSystem = showSystemApps != null && showSystemApps.isChecked();
        final int gen = ++appsLoadGen;
        appsEmpty.setText(R.string.apps_loading);
        appsEmpty.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Models.AppEntry> list =
                        ApkUtils.getInstalledApps(MainActivity.this, includeSystem);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != appsLoadGen) return;
                        apps.clear();
                        apps.addAll(list);
                        // Drop selections that are no longer visible.
                        Set<String> visible = new HashSet<>();
                        for (Models.AppEntry e : list) visible.add(e.packageName);
                        selectedPackages.retainAll(visible);
                        if (appAdapter != null) appAdapter.notifyDataSetChanged();
                        appsEmpty.setText(R.string.apps_none);
                        appsEmpty.setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
                        updateAppsButton();
                    }
                });
            }
        }, "load-apps").start();
    }

    // ------------------------------------------------------------------
    // Settings page
    // ------------------------------------------------------------------

    private void setupSettingsPage() {
        editAlias.setText(LocalSendApp.getAlias());

        findViewById(R.id.btn_save_alias).setOnClickListener(v -> {
            String a = editAlias.getText().toString().trim();
            if (!a.isEmpty()) {
                LocalSendApp.setAlias(a);
                Toast.makeText(this, "Name saved", Toast.LENGTH_SHORT).show();
                refreshStatus();
            }
        });

        findViewById(R.id.btn_restart).setOnClickListener(v -> {
            LocalSendApp.stopEngine();
            LocalSendApp.ensureEngine();
            bindEngine();
        });
    }

    private void refreshDevices() {
        if (deviceAdapterRef != null) deviceAdapterRef.notifyDataSetChanged();
    }

    private void refreshStatus() {
        if (engine != null && engine.isRunning()) {
            String ip = engine.getLocalIp();
            textStatus.setText(getString(R.string.running_on, ip, engine.getListenPort())
                    + "\nFingerprint: " + engine.getFingerprint().substring(0, 16) + "…"
                    + "\nSave folder: " + LocalSendApp.getSaveDir().getAbsolutePath());
        } else if (LocalSendApp.isStarting()) {
            textStatus.setText(R.string.starting);
        } else if (LocalSendApp.getLastError() != null) {
            textStatus.setText(getString(R.string.start_failed, LocalSendApp.getLastError()));
        } else {
            textStatus.setText(R.string.not_running);
        }
        if (LocalSendApp.getSaveDir() != null) {
            textSaveDir.setText(LocalSendApp.getSaveDir().getAbsolutePath());
        }
    }

    // ------------------------------------------------------------------
    // Engine.EngineListener
    // ------------------------------------------------------------------

    @Override
    public void onDevicesChanged() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (deviceAdapterRef != null) deviceAdapterRef.notifyDataSetChanged();
            }
        });
    }

    @Override
    public void onEngineStateChanged() {
        if (engine != null && engine != LocalSendApp.getEngine()) engine.setListener(null);
        bindEngine();
    }

    @Override
    public void onStatusChanged() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                refreshStatus();
            }
        });
    }

    @Override
    public void onIncomingRequest(final Models.PendingRequest req) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                pendingList.add(req);
                refreshTransfers();
                // auto-remove if it times out unanswered
                final int pos = pendingList.indexOf(req);
                new android.os.Handler().postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (pendingList.contains(req)) {
                            pendingList.remove(req);
                            refreshTransfers();
                        }
                    }
                }, 32000);
            }
        });
    }

    @Override
    public void onTransferComplete(final Models.ReceivedTransfer t) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                refreshTransfers();
                receiveStatus.setText("Received from " + t.senderName);
            }
        });
    }

    @Override
    public void onReceiveProgress(final Models.Progress p) {
        // Already dispatched on the main thread by the engine.
        if (p == null) {
            receiveProgress.setVisibility(View.GONE);
            receiveSpeed.setVisibility(View.GONE);
            return;
        }
        receiveProgress.setVisibility(View.VISIBLE);
        receiveProgress.setProgress(RateMeter.percent(p));
        receiveStatus.setText(getString(R.string.receiving_from, p.peer,
                p.currentFile != null ? p.currentFile : "…"));
        receiveSpeed.setVisibility(View.VISIBLE);
        receiveSpeed.setText(RateMeter.describe(p));
    }

    @Override
    public void onFileReceived(Models.ReceivedTransfer t, Models.ReceivedFile f) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                refreshTransfers();
            }
        });
    }

    // ------------------------------------------------------------------
    // Transfer actions
    // ------------------------------------------------------------------

    void onAcceptRequest(String id) {
        if (engine != null) engine.acceptRequest(id);
        removePending(id);
    }

    void onDeclineRequest(String id) {
        if (engine != null) engine.declineRequest(id);
        removePending(id);
    }

    private void removePending(String id) {
        for (int i = 0; i < pendingList.size(); i++) {
            if (pendingList.get(i).id.equals(id)) {
                pendingList.remove(i);
                break;
            }
        }
        refreshTransfers();
    }

    void onInstallTransfer(Models.ReceivedTransfer t) {
        List<File> apks = new ArrayList<>();
        for (Models.ReceivedFile f : t.files) {
            if (f.name.toLowerCase().endsWith(".apk")) apks.add(f.file);
        }
        if (apks.isEmpty()) {
            Toast.makeText(this, "No APK files in this transfer", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !ApkUtils.canInstallPackages(this)) {
            ApkUtils.openInstallSettings(this);
            Toast.makeText(this, R.string.toast_need_permission, Toast.LENGTH_LONG).show();
            return;
        }
        ApkUtils.installSplit(this, apks, new ApkUtils.InstallResult() {
            @Override
            public void onResult(boolean success, String message) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (success) {
                            Toast.makeText(MainActivity.this, R.string.toast_install_ok, Toast.LENGTH_LONG).show();
                        } else {
                            showTextDialog(getString(R.string.toast_install_fail),
                                    message != null ? message : getString(R.string.toast_install_fail));
                        }
                    }
                });
            }
        });
    }

    void onOpenTransfer(Models.ReceivedTransfer t) {
        if (!t.files.isEmpty()) {
            Toast.makeText(this, "Saved to: " + t.files.get(0).file.getParent(), Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------
    // Adapters
    // ------------------------------------------------------------------

    private final class DeviceAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return engine == null ? 0 : engine.getDevices().size();
        }

        @Override
        public Object getItem(int position) {
            return engine.getDevices().get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.list_item_device, parent, false);
            }
            Models.DiscoveredDevice d = engine.getDevices().get(position);
            ((TextView) convertView.findViewById(R.id.device_name)).setText(d.alias);
            String sub = d.ip + ":" + d.port + "  (" + d.deviceType + ", " + d.deviceModel + ")";
            ((TextView) convertView.findViewById(R.id.device_sub)).setText(sub);
            ((TextView) convertView.findViewById(R.id.device_fp))
                    .setText("fp: " + (d.fingerprint.length() > 16 ? d.fingerprint.substring(0, 16) : d.fingerprint));
            return convertView;
        }
    }

    private final class OutboxAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return outbox.size();
        }

        @Override
        public Object getItem(int position) {
            return outbox.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = new TextView(MainActivity.this);
                ((TextView) convertView).setPadding(12, 12, 12, 12);
            }
            ((TextView) convertView).setText("• " + outbox.get(position).displayName());
            return convertView;
        }
    }

    private final class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return apps.size();
        }

        @Override
        public Object getItem(int position) {
            return apps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.grid_item_app, parent, false);
            }
            final Models.AppEntry e = apps.get(position);
            boolean sel = selectedPackages.contains(e.packageName);
            ImageView icon = convertView.findViewById(R.id.app_icon);
            icon.setImageDrawable(e.icon);
            if (appIconPx > 0) {
                ViewGroup.LayoutParams lp = icon.getLayoutParams();
                if (lp.width != appIconPx) {
                    lp.width = appIconPx;
                    lp.height = appIconPx;
                    icon.setLayoutParams(lp);
                    View frame = (View) icon.getParent();
                    ViewGroup.LayoutParams flp = frame.getLayoutParams();
                    int extra = Math.round(10 * getResources().getDisplayMetrics().density);
                    flp.width = appIconPx + extra;
                    flp.height = appIconPx + extra;
                    frame.setLayoutParams(flp);
                }
            }
            ((TextView) convertView.findViewById(R.id.app_label)).setText(e.label);
            ((TextView) convertView.findViewById(R.id.app_size)).setText(formatSize(e.size));
            convertView.findViewById(R.id.app_badge).setVisibility(e.split ? View.VISIBLE : View.GONE);
            convertView.findViewById(R.id.app_check).setVisibility(sel ? View.VISIBLE : View.GONE);
            convertView.setBackgroundColor(sel ? 0xFFB2DFDB : 0x00000000);
            return convertView;
        }
    }

    private final class TransferAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return transferItems.size();
        }

        @Override
        public Object getItem(int position) {
            return transferItems.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.list_item_transfer, parent, false);
            }
            final Object item = transferItems.get(position);
            TextView title = convertView.findViewById(R.id.tr_title);
            TextView files = convertView.findViewById(R.id.tr_files);
            Button accept = convertView.findViewById(R.id.tr_accept);
            Button decline = convertView.findViewById(R.id.tr_decline);
            Button install = convertView.findViewById(R.id.tr_install);
            Button open = convertView.findViewById(R.id.tr_open);

            if (item instanceof Models.PendingRequest) {
                final Models.PendingRequest pr = (Models.PendingRequest) item;
                title.setText(getString(R.string.incoming_from, pr.senderName, pr.senderIp));
                files.setText(fileNamesFromJson(pr.files));
                accept.setVisibility(View.VISIBLE);
                decline.setVisibility(View.VISIBLE);
                install.setVisibility(View.GONE);
                open.setVisibility(View.GONE);
                accept.setOnClickListener(v -> onAcceptRequest(pr.id));
                decline.setOnClickListener(v -> onDeclineRequest(pr.id));
            } else if (item instanceof Models.ReceivedTransfer) {
                final Models.ReceivedTransfer t = (Models.ReceivedTransfer) item;
                title.setText("From " + t.senderName);
                StringBuilder sb = new StringBuilder();
                for (Models.ReceivedFile f : t.files) {
                    sb.append(f.name).append(" (" + (f.size / 1024) + " KB)\n");
                }
                files.setText(sb.toString().trim());
                accept.setVisibility(View.GONE);
                decline.setVisibility(View.GONE);
                boolean hasApk = false;
                for (Models.ReceivedFile f : t.files) {
                    if (f.name.toLowerCase().endsWith(".apk")) hasApk = true;
                }
                install.setVisibility(hasApk ? View.VISIBLE : View.GONE);
                open.setVisibility(View.VISIBLE);
                install.setOnClickListener(v -> onInstallTransfer(t));
                open.setOnClickListener(v -> onOpenTransfer(t));
            }
            return convertView;
        }

        private String fileNamesFromJson(JSONObject files) {
            StringBuilder sb = new StringBuilder();
            try {
                Iterator<String> it = files.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject m = files.getJSONObject(k);
                    sb.append(m.optString("fileName", k)).append("\n");
                }
            } catch (Exception e) {
                sb.append("(unknown)");
            }
            return sb.toString().trim();
        }
    }
}
