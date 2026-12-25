package com.localsend.nativeclient;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.util.Linkify;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.HashSet;
import java.util.Set;

/** One conversation with a device: text and file bubbles, progress, "+" to attach, send text. */
public final class ChatActivity extends BaseActivity {

    public static final String EXTRA_KEY = "key";
    private static final int COLLAPSED_FILES = 4;

    private String key;
    private MessageStore.Conversation conv;
    private ListView list;
    private ChatAdapter adapter;
    private EditText input;
    private FrameLayout sendBtn;
    private TextView subtitle;
    private View emptyHint;
    private int lastCount = -1;
    private final Set<String> expanded = new HashSet<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        key = getIntent().getStringExtra(EXTRA_KEY);
        conv = Hub.get().store.get(key);
        if (conv == null) {
            finish();
            return;
        }
        setBarColors(p.surfaceContainer, p.surfaceContainer);
        LinearLayout root = root();

        // Header
        LinearLayout head = Ui.hbox(this);
        head.setBackgroundColor(p.surfaceContainer);
        Ui.pad(head, 4, 8, 12, 8);
        head.addView(Ui.iconButton(this, R.drawable.ic_back, p.onSurface, v -> onBackPressed()));
        head.addView(Ui.avatar(this, conv.alias, conv.key, 40));
        LinearLayout names = Ui.vbox(this);
        Ui.pad(names, 12, 0, 0, 0);
        names.addView(Ui.oneLine(Ui.bold(this, conv.alias, 17, p.onSurface)));
        subtitle = Ui.oneLine(Ui.text(this, "", 12, p.onSurfaceVariant));
        names.addView(subtitle);
        head.addView(names, Ui.lp(0, Ui.WRAP, 1f));
        root.addView(head);

        // Messages
        FrameLayout middle = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setStackFromBottom(true);
        list.setTranscriptMode(AbsListView.TRANSCRIPT_MODE_NORMAL);
        list.setClipToPadding(false);
        Ui.pad(list, 0, 8, 0, 8);
        adapter = new ChatAdapter();
        list.setAdapter(adapter);
        middle.addView(list);
        emptyHint = emptyState(R.drawable.ic_send, L.s(R.string.say_hello),
                L.s(R.string.say_hello_text, conv.alias));
        middle.addView(emptyHint, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER));
        root.addView(middle, Ui.lp(Ui.MATCH, 0, 1f));

        // Input bar
        LinearLayout bar = Ui.hbox(this);
        bar.setBackgroundColor(p.surfaceContainer);
        Ui.pad(bar, 8, 8, 8, 8);
        FrameLayout plus = Ui.circleIcon(this, R.drawable.ic_add, p.secondaryContainer, p.onSecondaryContainer, 44, 24);
        Ui.clickable(plus, p.secondaryContainer, -1, v -> {
            Intent i = new Intent(this, SendActivity.class);
            i.putExtra(SendActivity.EXTRA_TARGET, key);
            startActivity(i);
        });
        bar.addView(plus);
        input = Ui.field(this, L.s(R.string.message));
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        Ui.setBg(input, Ui.rounded(this, p.surfaceContainerHigh, 22));
        LinearLayout.LayoutParams ilp = Ui.lp(0, Ui.WRAP, 1f);
        ilp.setMargins(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        bar.addView(input, ilp);
        sendBtn = Ui.circleIcon(this, R.drawable.ic_send, p.primary, p.onPrimary, 44, 22);
        Ui.clickable(sendBtn, p.primary, -1, v -> sendText());
        bar.addView(sendBtn);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }

            @Override
            public void afterTextChanged(Editable s) {
                Ui.setEnabled(sendBtn, s.toString().trim().length() > 0);
            }
        });
        Ui.setEnabled(sendBtn, false);
        root.addView(bar);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (conv == null) return;
        Hub.get().openConversation = key;
        Hub.get().markRead(conv);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (key != null && key.equals(Hub.get().openConversation)) Hub.get().openConversation = null;
    }

    @Override
    protected void onEvents(int events) {
        if (conv == null) return;
        if ((events & (Hub.EV_DEVICES | Hub.EV_STATUS)) != 0) updateSubtitle();
        if ((events & (Hub.EV_MESSAGES | Hub.EV_PROGRESS)) != 0) {
            if (Hub.get().store.get(key) == null) {
                finish(); // deleted
                return;
            }
            int n = conv.messages.size();
            adapter.notifyDataSetChanged();
            emptyHint.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
            if (n != lastCount) {
                lastCount = n;
                list.setSelection(Math.max(0, n - 1));
                if (conv.unread > 0 && key.equals(Hub.get().openConversation)) Hub.get().markRead(conv);
            }
        }
    }

    private void updateSubtitle() {
        boolean online = Hub.get().isOnline(conv);
        Models.DiscoveredDevice d = Hub.get().deviceFor(conv);
        String model = conv.deviceModel != null && !conv.deviceModel.isEmpty() ? conv.deviceModel + " · " : "";
        subtitle.setText(L.s(online ? R.string.online : R.string.offline) + " · " + model
                + (d != null && d.ip != null ? "\u200E" + d.ip + "\u200E" : ""));
        subtitle.setTextColor(online ? p.primary : p.onSurfaceVariant);
    }

    private void sendText() {
        String t = input.getText().toString();
        if (t.trim().isEmpty()) return;
        Models.DiscoveredDevice d = Hub.get().deviceFor(conv);
        if (d == null) {
            Ui.toast(this, L.s(R.string.not_reachable, conv.alias));
            return;
        }
        input.setText("");
        Hub.get().sendText(d, t);
    }

    // ------------------------------------------------------------------ bubbles

    private final class ChatAdapter extends BaseAdapter {
        @Override public int getCount() { return conv.messages.size(); }
        @Override public Object getItem(int i) { return conv.messages.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean isEnabled(int position) { return false; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            return bubble(conv.messages.get(position));
        }
    }

    private View bubble(final MessageStore.Message m) {
        final boolean out = m.outgoing;
        int bg = out ? p.primary : p.surfaceContainerHigh;
        final int fg = out ? p.onPrimary : p.onSurface;
        final int fg2 = out ? Palette.alpha(p.onPrimary, 200) : p.onSurfaceVariant;

        LinearLayout row = Ui.hbox(this);
        row.setGravity(out ? Gravity.END : Gravity.START);
        Ui.pad(row, 12, 3, 12, 3);

        LinearLayout b = Ui.vbox(this);
        Ui.pad(b, 14, 10, 14, 8);
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(bg);
        float r = Ui.dp(this, 20);
        float s = Ui.dp(this, 6);
        shape.setCornerRadii(out ? new float[]{r, r, r, r, s, s, r, r} : new float[]{r, r, r, r, r, r, s, s});
        Ui.setBg(b, shape);
        int maxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.8f);
        b.setMinimumWidth(Ui.dp(this, 120));

        if (m.text != null) {
            final TextView t = Ui.text(this, m.text, 16, fg);
            t.setAutoLinkMask(Linkify.WEB_URLS | Linkify.EMAIL_ADDRESSES);
            t.setLinkTextColor(out ? p.onPrimary : p.primary);
            t.setMaxWidth(maxW - Ui.dp(this, 28));
            t.setOnLongClickListener(v -> {
                Ui.copy(this, m.text);
                return true;
            });
            b.addView(t);
        } else {
            int n = Math.max(m.files.size(), m.fileCount);
            String head = L.n(R.plurals.n_files, n) + (m.totalSize > 0 ? " · " + Ui.size(m.totalSize) : "");
            TextView h = Ui.text(this, head, 12, fg2);
            Ui.pad(h, 0, 0, 0, 4);
            b.addView(h);
            boolean all = expanded.contains(m.id) || m.files.size() <= COLLAPSED_FILES + 1;
            int shown = all ? m.files.size() : COLLAPSED_FILES;
            for (int i = 0; i < shown; i++) b.addView(fileRow(m, m.files.get(i), fg, fg2, maxW));
            if (!all) {
                TextView more = Ui.bold(this, L.n(R.plurals.n_more, m.files.size() - shown), 13, out ? p.onPrimary : p.primary);
                Ui.pad(more, 0, 6, 0, 2);
                more.setOnClickListener(v -> {
                    expanded.add(m.id);
                    adapter.notifyDataSetChanged();
                });
                b.addView(more);
            }
            if (!out && m.files.isEmpty() && m.status == MessageStore.ST_ACTIVE) {
                b.addView(Ui.text(this, L.s(R.string.receiving), 14, fg));
            }
        }

        // Progress
        if (m.status == MessageStore.ST_ACTIVE || m.status == MessageStore.ST_WAITING) {
            Ui.Bar bar = new Ui.Bar(this);
            bar.setColors(out ? p.onPrimary : p.primary, out ? Palette.alpha(p.onPrimary, 60) : Palette.alpha(p.primary, 50));
            if (m.status == MessageStore.ST_WAITING || m.totalSize <= 0) bar.setIndeterminate(true);
            else bar.setProgress((int) (m.bytesDone * 1000 / Math.max(1, m.totalSize)));
            LinearLayout.LayoutParams blp = Ui.lp(Ui.MATCH, Ui.dp(this, 6));
            blp.topMargin = Ui.dp(this, 8);
            b.addView(bar, blp);
            String st = m.status == MessageStore.ST_WAITING
                    ? (m.text != null ? L.s(R.string.sending) : L.s(R.string.waiting_accept, conv.alias))
                    : Ui.size(m.bytesDone) + " / " + Ui.size(m.totalSize)
                    + (m.bytesPerSecond > 0 ? " · " + Ui.size(m.bytesPerSecond) + "/s" : "");
            TextView pt = Ui.text(this, st, 12, fg2);
            Ui.pad(pt, 0, 4, 0, 0);
            b.addView(pt);
            if (out) {
                TextView cancel = Ui.bold(this, L.s(R.string.cancel), 13, p.onPrimary);
                Ui.pad(cancel, 0, 6, 0, 2);
                cancel.setOnClickListener(v -> Hub.get().cancel(m));
                b.addView(cancel);
            }
        }

        // Install button for received apps (all APKs of the transfer together: split APKs)
        if (!out && m.status == MessageStore.ST_DONE) {
            int apks = 0;
            for (MessageStore.FileRef f : m.files) if (f.name.toLowerCase(java.util.Locale.US).endsWith(".apk")) apks++;
            if (apks > 0) {
                TextView inst = Ui.button(this, apks > 1 ? L.s(R.string.install_app_n, apks) : L.s(R.string.install_app),
                        Ui.BTN_FILLED, v -> Hub.get().install(this, m.files));
                LinearLayout.LayoutParams il = Ui.lp(Ui.MATCH, Ui.WRAP);
                il.topMargin = Ui.dp(this, 8);
                b.addView(inst, il);
            }
        }

        // Footer: time + status
        LinearLayout foot = Ui.hbox(this);
        foot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Ui.pad(foot, 0, 4, 0, 0);
        String status = null;
        int statusColor = fg2;
        switch (m.status) {
            case MessageStore.ST_FAILED:
                status = L.s(R.string.failed) + (m.error != null ? " · " + L.s(R.string.details) : "");
                statusColor = out ? p.onPrimary : p.error;
                break;
            case MessageStore.ST_DECLINED: status = L.s(R.string.declined); break;
            case MessageStore.ST_CANCELLED: status = L.s(R.string.cancelled); break;
            case MessageStore.ST_DONE:
                if (m.error != null) status = m.error;
                break;
            default: break;
        }
        if (status != null) {
            TextView stv = Ui.text(this, status + "  ", 12, statusColor);
            if (m.error != null) {
                stv.setOnClickListener(v -> Ui.message(this, L.s(R.string.transfer_problem), m.error));
            }
            foot.addView(stv);
        }
        foot.addView(Ui.text(this, Ui.time(this, m.time), 11, fg2));
        if (out && m.status == MessageStore.ST_DONE) {
            android.widget.ImageView ok = Ui.icon(this, R.drawable.ic_check, fg2, 14);
            LinearLayout.LayoutParams ol = Ui.lp(Ui.dp(this, 14), Ui.dp(this, 14));
            Ui.marginStart(ol, Ui.dp(this, 4));
            foot.addView(ok, ol);
        }
        b.addView(foot, Ui.lp(Ui.MATCH, Ui.WRAP));

        row.addView(b, Ui.lp(Ui.WRAP, Ui.WRAP));
        return row;
    }

    private View fileRow(final MessageStore.Message m, final MessageStore.FileRef f, int fg, int fg2, int maxW) {
        LinearLayout r = Ui.hbox(this);
        Ui.pad(r, 0, 4, 0, 4);
        int tint = FileKinds.tint(f.kind);
        r.addView(Ui.circleIcon(this, FileKinds.icon(f.kind),
                m.outgoing ? Palette.alpha(p.onPrimary, 40) : Palette.alpha(tint, 40),
                m.outgoing ? p.onPrimary : tint, 36, 20));
        LinearLayout t = Ui.vbox(this);
        Ui.pad(t, 10, 0, 0, 0);
        TextView name = Ui.oneLine(Ui.text(this, f.name, 14, fg));
        name.setMaxWidth(maxW - Ui.dp(this, 80));
        t.addView(name);
        String sub = f.kind == FileKinds.FOLDER ? L.s(R.string.kind_folder) : f.size >= 0 ? Ui.size(f.size) : "";
        if (!sub.isEmpty()) t.addView(Ui.text(this, sub, 12, fg2));
        r.addView(t, Ui.lp(Ui.WRAP, Ui.WRAP));
        if (f.isSaved()) {
            r.setOnClickListener(v -> Hub.get().open(this, f));
        }
        return r;
    }
}
