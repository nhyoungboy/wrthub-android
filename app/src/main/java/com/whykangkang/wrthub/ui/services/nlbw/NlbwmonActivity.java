package com.whykangkang.wrthub.ui.services.nlbw;

import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.whykangkang.wrthub.R;
import com.whykangkang.wrthub.api.ApiCallback;
import com.whykangkang.wrthub.api.ApiError;
import com.whykangkang.wrthub.api.OpenWrtApi;
import com.whykangkang.wrthub.api.WolApi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bandwidth Monitor (luci-app-nlbwmon on the main router): traffic distribution per device
 * and per application protocol.
 *
 * Data source is the same call the LuCI page makes:
 * /usr/libexec/nlbwmon-action download -g family,mac,ip,layer7 -o -rx_bytes,-tx_bytes
 * which prints JSON {columns:[...], data:[[...]]} (allowed for rpcd by the luci-app-nlbwmon ACL).
 */
public class NlbwmonActivity extends AppCompatActivity {

    private static final String ACTION = "/usr/libexec/nlbwmon-action";
    private static final String ZERO_MAC = "00:00:00:00:00:00";

    private static final class Item {
        String key;
        long rx;
        long tx;
        long conns;

        long total() {
            return rx + tx;
        }
    }

    private SwipeRefreshLayout refresh;
    private LinearLayout list;
    private TextView summary;
    private TextView status;
    private MaterialButtonToggleGroup group;
    private int btnHost;
    private int btnApp;
    private final List<String> columns = new ArrayList<>();
    private JsonArray data;
    private final Map<String, String> hostNames = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setPadding(dp(16), 0, dp(16), 0);

        TextView title = new TextView(this);
        title.setText(R.string.svc_nlbw);
        title.setTextAppearance(R.style.TextAppearance_Wrthub_LargeTitle);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(12);
        root.addView(title, tlp);

        btnHost = View.generateViewId();
        btnApp = View.generateViewId();
        group = new MaterialButtonToggleGroup(this);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        group.addView(toggle(btnHost, R.string.nlbw_by_host));
        group.addView(toggle(btnApp, R.string.nlbw_by_app));
        group.check(btnHost);
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (checked) render();
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(12);
        root.addView(group, glp);

        summary = new TextView(this);
        summary.setTextSize(13);
        summary.setTextColor(getColor(R.color.label_secondary));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(12);
        root.addView(summary, slp);

        status = new TextView(this);
        status.setTextSize(15);
        status.setGravity(Gravity.CENTER);
        status.setTextColor(getColor(R.color.label_secondary));
        status.setVisibility(View.GONE);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = dp(24);
        root.addView(status, stlp);

        refresh = new SwipeRefreshLayout(this);
        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(12), 0, dp(24));
        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        refresh.addView(scroll, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(refresh, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        refresh.setOnRefreshListener(this::load);
        load();
    }

    private MaterialButton toggle(int id, int textRes) {
        MaterialButton b = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setId(id);
        b.setText(textRes);
        b.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return b;
    }

    private void load() {
        refresh.setRefreshing(true);
        // Host names come from the router's host hints and the names set on the Devices page
        WolApi.loadHosts(this, new ApiCallback<List<WolApi.Host>>() {
            @Override
            public void onSuccess(List<WolApi.Host> hosts) {
                hostNames.clear();
                for (WolApi.Host h : hosts) hostNames.put(h.mac, h.label(NlbwmonActivity.this));
                fetch();
            }

            @Override
            public void onFailure(ApiError error) {
                fetch();
            }
        });
    }

    private void fetch() {
        String[] args = {"download", "-g", "family,mac,ip,layer7", "-o", "-rx_bytes,-tx_bytes"};
        OpenWrtApi.getInstance().fileExec(ACTION, args, 30, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                refresh.setRefreshing(false);
                int code = r.has("code") && !r.get("code").isJsonNull() ? r.get("code").getAsInt() : 0;
                String out = r.has("stdout") && !r.get("stdout").isJsonNull()
                        ? r.get("stdout").getAsString() : "";
                if (code != 0) {
                    String err = r.has("stderr") && !r.get("stderr").isJsonNull()
                            ? r.get("stderr").getAsString().trim() : "";
                    showStatus(getString(R.string.nlbw_failed, err.isEmpty() ? "exit " + code : err));
                    return;
                }
                try {
                    JsonObject root = new JsonParser().parse(out).getAsJsonObject();
                    columns.clear();
                    for (JsonElement c : root.getAsJsonArray("columns")) columns.add(c.getAsString());
                    data = root.getAsJsonArray("data");
                } catch (Exception e) {
                    data = null;
                    showStatus(getString(R.string.nlbw_failed, "malformed data"));
                    return;
                }
                render();
            }

            @Override
            public void onFailure(ApiError error) {
                refresh.setRefreshing(false);
                if (error.getType() == ApiError.Type.PERMISSION_DENIED
                        || error.getType() == ApiError.Type.ACCESS_DENIED) {
                    showStatus(getString(R.string.nlbw_denied));
                } else {
                    showStatus(getString(R.string.nlbw_failed, String.valueOf(error.getMessage())));
                }
            }
        });
    }

    private void showStatus(String message) {
        list.removeAllViews();
        summary.setText("");
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private void render() {
        list.removeAllViews();
        if (data == null) return;
        int iMac = columns.indexOf("mac");
        int iL7 = columns.indexOf("layer7");
        int iRx = columns.indexOf("rx_bytes");
        int iTx = columns.indexOf("tx_bytes");
        int iConn = columns.indexOf("conns");
        boolean byHost = group.getCheckedButtonId() == btnHost;

        Map<String, Item> map = new LinkedHashMap<>();
        long rxT = 0;
        long txT = 0;
        long connT = 0;
        for (JsonElement el : data) {
            if (!el.isJsonArray()) continue;
            JsonArray r = el.getAsJsonArray();
            long rx = num(r, iRx);
            long tx = num(r, iTx);
            long conns = num(r, iConn);
            if (rx <= 0 && tx <= 0) continue;
            String key = byHost ? text(r, iMac).toUpperCase(Locale.ROOT) : text(r, iL7);
            Item it = map.get(key);
            if (it == null) {
                it = new Item();
                it.key = key;
                map.put(key, it);
            }
            it.rx += rx;
            it.tx += tx;
            it.conns += conns;
            rxT += rx;
            txT += tx;
            connT += conns;
        }
        List<Item> items = new ArrayList<>(map.values());
        Collections.sort(items, (a, b) -> Long.compare(b.total(), a.total()));
        if (items.isEmpty()) {
            showStatus(getString(R.string.nlbw_empty));
            return;
        }
        status.setVisibility(View.GONE);
        summary.setText(getString(R.string.nlbw_summary, fmt(rxT), fmt(txT), connT, items.size()));

        LayoutInflater inflater = LayoutInflater.from(this);
        MaterialCardView card = (MaterialCardView) inflater.inflate(
                R.layout.view_section_card, list, false);
        LinearLayout rows = card.findViewById(R.id.section_rows);
        long grand = rxT + txT;
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) rows.addView(separator());
            rows.addView(buildRow(items.get(i), byHost, grand));
        }
        list.addView(card);
    }

    private View buildRow(Item it, boolean byHost, long grand) {
        String title;
        String sub = "";
        if (byHost) {
            if (it.key.isEmpty() || ZERO_MAC.equals(it.key)) {
                title = getString(R.string.nlbw_other);
            } else {
                String name = hostNames.get(it.key);
                title = name != null ? name : it.key;
                sub = name != null ? it.key : "";
            }
        } else {
            title = it.key.isEmpty() ? getString(R.string.nlbw_other) : it.key;
        }
        double share = grand > 0 ? (double) it.total() / grand : 0;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView t = new TextView(this);
        t.setText(sub.isEmpty() ? title : title + "  " + sub);
        t.setTextSize(15);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setTextColor(getColor(R.color.label_primary));
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pct = new TextView(this);
        pct.setText(String.format(Locale.US, "%.1f%%", share * 100));
        pct.setTextSize(13);
        pct.setTextColor(getColor(R.color.label_secondary));
        head.addView(t);
        head.addView(pct);
        row.addView(head);

        TextView detail = new TextView(this);
        detail.setText(getString(R.string.nlbw_item_detail, fmt(it.rx), fmt(it.tx), it.conns));
        detail.setTextSize(13);
        detail.setTextColor(getColor(R.color.label_secondary));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(4);
        row.addView(detail, dlp);

        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgress(share > 0 ? Math.max(4, (int) Math.round(share * 1000)) : 0);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        blp.topMargin = dp(8);
        row.addView(bar, blp);
        return row;
    }

    private View separator() {
        View line = new View(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.setMarginStart(dp(16));
        line.setLayoutParams(lp);
        line.setBackgroundColor(getColor(R.color.separator));
        return line;
    }

    private static long num(JsonArray r, int idx) {
        if (idx < 0 || idx >= r.size() || r.get(idx).isJsonNull()) return 0;
        try {
            return r.get(idx).getAsLong();
        } catch (Exception e) {
            return 0;
        }
    }

    private static String text(JsonArray r, int idx) {
        if (idx < 0 || idx >= r.size() || r.get(idx).isJsonNull()) return "";
        try {
            return r.get(idx).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String fmt(long bytes) {
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = 0;
        while (v >= 1024 && i < units.length - 1) {
            v /= 1024;
            i++;
        }
        return i == 0 ? bytes + " B" : String.format(Locale.US, "%.2f %s", v, units[i]);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
