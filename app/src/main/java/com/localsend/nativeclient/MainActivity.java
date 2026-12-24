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
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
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
    private TextView sendStatus, outboxLabel;
    private final List<Models.OutboxItem> outbox = new ArrayList<>();
    private OutboxAdapter outboxAdapter;

    // receive
    private CheckBox autoAccept;
    private ListView transferList;
    private TextView receiveStatus;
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

        loadApps();

        showTab(0);
        requestStorageIfNeeded();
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

    /** At least 4 columns; more on wide screens (~1 column per 90dp of width). */
    private void updateGridColumns() {
        if (appsGrid == null) return;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int widthDp = (int) (dm.widthPixels / dm.density);
        appsGrid.setNumColumns(Math.max(4, widthDp / 90));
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
        Models.DiscoveredDevice target = devs.get(position);
        sendStatus.setText(getString(R.string.sending_to, target.alias));
        final int total = outbox.size();
        engine.sendFiles(target, new ArrayList<>(outbox), new Engine.SendCallback() {
            @Override
            public void onStart() { }

            @Override
            public void onError(String msg) {
                runOnUiThread(() -> {
                    sendStatus.setText("Error: " + msg);
                    Toast.makeText(MainActivity.this, R.string.toast_failed, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onProgress(int done, int totalFiles) {
                runOnUiThread(() -> sendStatus.setText("Progress: " + done + "/" + totalFiles));
            }

            @Override
            public void onDone(int sent, int totalFiles) {
                runOnUiThread(() -> {
                    sendStatus.setText(getString(R.string.sent_summary, sent, totalFiles));
                    Toast.makeText(MainActivity.this, R.string.toast_sent, Toast.LENGTH_SHORT).show();
                });
            }
        });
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

    private void addUri(Uri uri) {
        File f = copyUriToCache(uri);
        if (f != null) {
            outbox.add(new Models.OutboxItem(Models.OutboxItem.TYPE_FILE, f.getAbsolutePath(), null, f.getName()));
        } else {
            Toast.makeText(this, "Could not read file", Toast.LENGTH_SHORT).show();
        }
    }

    private File copyUriToCache(Uri uri) {
        try {
            String name = null;
            Cursor c = getContentResolver().query(uri, null, null, null, null);
            if (c != null) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) name = c.getString(i);
                c.close();
            }
            if (name == null) name = uri.getLastPathSegment();
            if (name == null) name = "file";

            File dir = new File(getCacheDir(), "localsend_pick");
            dir.mkdirs();
            File out = new File(dir, name);
            InputStream is = getContentResolver().openInputStream(uri);
            OutputStream os = new FileOutputStream(out);
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            is.close();
            os.close();
            return out;
        } catch (Exception e) {
            return null;
        }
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
                        Toast.makeText(MainActivity.this,
                                success ? getString(R.string.toast_install_ok)
                                        : getString(R.string.toast_install_fail),
                                Toast.LENGTH_LONG).show();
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
            ((ImageView) convertView.findViewById(R.id.app_icon)).setImageDrawable(e.icon);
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
