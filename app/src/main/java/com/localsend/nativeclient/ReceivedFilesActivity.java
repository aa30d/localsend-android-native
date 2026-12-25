package com.localsend.nativeclient;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Every received file, grouped by type (Images, Videos, Audio, Documents, Apps, Archives, Other). */
public final class ReceivedFilesActivity extends BaseActivity {

    private static final int ALL = -1;

    private final List<Object> rows = new ArrayList<>(); // String header or ReceivedEntry
    private List<MessageStore.ReceivedEntry> all = new ArrayList<>();
    private int filter = ALL;
    private LinearLayout chips;
    private ListView list;
    private RowAdapter adapter;
    private View empty;
    private TextView locationText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = root();
        root.addView(topBar(L.s(R.string.received_files), true));

        locationText = Ui.oneLine(Ui.text(this, "", 12, p.onSurfaceVariant));
        Ui.pad(locationText, 20, 0, 20, 8);
        root.addView(locationText);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        chips = Ui.hbox(this);
        Ui.pad(chips, 16, 0, 16, 8);
        hs.addView(chips);
        root.addView(hs);

        FrameLayout body = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setClipToPadding(false);
        Ui.pad(list, 0, 0, 0, 16);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        body.addView(list);
        empty = emptyState(R.drawable.ic_inbox, L.s(R.string.nothing_received),
                L.s(R.string.nothing_received_text));
        body.addView(empty, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER));
        root.addView(body, Ui.lp(Ui.MATCH, 0, 1f));
        setContentView(root);
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        locationText.setText(L.s(R.string.saving_to, LocalSendApp.describeSaveLocation()));
    }

    @Override
    protected void onEvents(int events) {
        if ((events & Hub.EV_MESSAGES) != 0 && list != null) reload();
    }

    private void reload() {
        all = Hub.get().store.receivedFiles();
        int[] counts = new int[FileKinds.COUNT];
        for (MessageStore.ReceivedEntry e : all) {
            int k = e.file.kind;
            if (k >= 0 && k < FileKinds.COUNT) counts[k]++;
        }
        if (filter != ALL && counts[filter] == 0) filter = ALL;

        chips.removeAllViews();
        chips.addView(chip(L.s(R.string.filter_all) + " · " + all.size(), ALL));
        for (int k = 0; k < FileKinds.COUNT; k++) {
            if (counts[k] > 0) chips.addView(chip(FileKinds.label(k) + " · " + counts[k], k));
        }
        chips.setVisibility(all.isEmpty() ? View.GONE : View.VISIBLE);

        rows.clear();
        boolean grouped = filter == ALL;
        for (int k = 0; k < FileKinds.COUNT; k++) {
            if (filter != ALL && filter != k) continue;
            if (counts[k] == 0) continue;
            if (grouped) rows.add(FileKinds.label(k) + "  " + counts[k]);
            for (MessageStore.ReceivedEntry e : all) {
                if (e.file.kind == k || (k == FileKinds.OTHER && (e.file.kind < 0 || e.file.kind >= FileKinds.COUNT))) {
                    rows.add(e);
                }
            }
        }
        adapter.notifyDataSetChanged();
        empty.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private View chip(String label, final int kind) {
        boolean sel = filter == kind;
        TextView t = Ui.text(this, label, 14, sel ? p.onSecondaryContainer : p.onSurfaceVariant);
        Ui.pad(t, 14, 7, 14, 7);
        int bg = sel ? p.secondaryContainer : Color.TRANSPARENT;
        Ui.setBg(t, sel ? Ui.rounded(this, bg, 10) : Ui.outlined(this, bg, p.outlineVariant, 10));
        t.setOnClickListener(v -> {
            filter = kind;
            reload();
            list.setSelection(0);
        });
        LinearLayout.LayoutParams l = Ui.lp(Ui.WRAP, Ui.WRAP);
        Ui.marginEnd(l, Ui.dp(this, 8));
        t.setLayoutParams(l);
        return t;
    }

    private final class RowAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i) instanceof String ? 0 : 1; }
        @Override public boolean isEnabled(int position) { return false; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Object o = rows.get(position);
            if (o instanceof String) {
                TextView h = Ui.bold(ReceivedFilesActivity.this, (String) o, 14, p.primary);
                Ui.pad(h, 20, 18, 20, 6);
                return h;
            }
            return entryRow((MessageStore.ReceivedEntry) o);
        }
    }

    private View entryRow(final MessageStore.ReceivedEntry e) {
        final MessageStore.FileRef f = e.file;
        LinearLayout r = Ui.hbox(this);
        Ui.pad(r, 20, 10, 12, 10);
        int tint = FileKinds.tint(f.kind);
        r.addView(Ui.circleIcon(this, FileKinds.icon(f.kind), Palette.alpha(tint, 40), tint, 44, 24));
        LinearLayout t = Ui.vbox(this);
        Ui.pad(t, 14, 0, 8, 0);
        t.addView(Ui.oneLine(Ui.text(this, f.name, 15, p.onSurface)));
        t.addView(Ui.oneLine(Ui.text(this, Ui.size(f.size) + " · " + e.from + " · " + Ui.time(this, e.time),
                12, p.onSurfaceVariant)));
        r.addView(t, Ui.lp(0, Ui.WRAP, 1f));
        r.addView(Ui.iconButton(this, R.drawable.ic_more, p.onSurfaceVariant, v -> menu(e)));
        Ui.clickable(r, Color.TRANSPARENT, 0, v -> Hub.get().open(this, f));
        r.setOnLongClickListener(v -> {
            menu(e);
            return true;
        });
        return r;
    }

    private void menu(final MessageStore.ReceivedEntry e) {
        final MessageStore.FileRef f = e.file;
        final boolean apk = f.kind == FileKinds.APK;
        String[] labels = apk
                ? new String[]{L.s(R.string.install), L.s(R.string.show_in_chat), L.s(R.string.delete)}
                : new String[]{L.s(R.string.open), L.s(R.string.show_in_chat), L.s(R.string.delete)};
        Ui.choose(this, f.name, labels, -1, which -> {
            if (which == 0) {
                if (apk && e.message != null) installTogether(e);
                else Hub.get().open(this, f);
            } else if (which == 1) {
                openChat(e.conversationKey);
            } else if (which == 2) {
                Ui.confirm(this, L.s(R.string.delete_file), L.s(R.string.delete_file_text, f.name), L.s(R.string.delete), () -> delete(f));
            }
        });
    }

    /** Split APKs: install every APK of the same transfer at once. */
    private void installTogether(MessageStore.ReceivedEntry e) {
        List<MessageStore.FileRef> apks = new ArrayList<>();
        for (MessageStore.FileRef x : e.message.files) {
            if (x.isSaved() && (x.name.toLowerCase(java.util.Locale.US).endsWith(".apk")
                    || ApkUtils.obbPackage(x.name) != null)) apks.add(x);
        }
        if (apks.isEmpty()) apks.add(e.file);
        Hub.get().install(this, apks);
    }

    private void delete(MessageStore.FileRef f) {
        if (f.uri != null) {
            if (Build.VERSION.SDK_INT >= 21) SafStorage.delete(this, f.uri);
        } else if (f.path != null) {
            //noinspection ResultOfMethodCallIgnored
            new File(f.path).delete();
        }
        Hub.get().store.forget(f);
        Hub.get().store.save();
        reload();
    }
}
