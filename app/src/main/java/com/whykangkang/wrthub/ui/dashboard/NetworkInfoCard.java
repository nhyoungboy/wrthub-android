package com.whykangkang.wrthub.ui.dashboard;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.whykangkang.wrthub.R;
import com.whykangkang.wrthub.api.ApiCallback;
import com.whykangkang.wrthub.api.ApiError;
import com.whykangkang.wrthub.api.OpenWrtApi;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Dashboard "Network Info" card: PPPoE dial-up details shown in the same collapsible card
 * template as System Info (built through DashboardFragment.collapsibleCard), placed first.
 *
 * Data: the pppoe interface from network.interface.dump plus the dial-up account from
 * uci network (the password is never read or shown). The dashboard rebuilds all cards on
 * every refresh, so results are cached in static fields and re-fetched at most every
 * 10 seconds; the visible card is updated in place. Hidden when there is no pppoe interface.
 */
final class NetworkInfoCard {

    private static final long MIN_INTERVAL_MS = 10_000L;

    static final class Info {
        String name = "";
        boolean up;
        long uptime;
        String device = "";
        String ip = "";
        String gateway = "";
        String dns = "";
        String username = "";
    }

    private static Info cached;
    private static boolean loaded;
    private static boolean fetching;
    private static long lastFetch;
    private static String deviceKey = "";
    private static WeakReference<LinearLayout> contentRef = new WeakReference<>(null);
    private static WeakReference<View> cardRef = new WeakReference<>(null);

    private NetworkInfoCard() {
    }

    static View build(DashboardFragment frag, Context ctx, ViewGroup parent) {
        OpenWrtApi api = OpenWrtApi.getInstance();
        String key = api.getHost() + ":" + api.getPort();
        if (!key.equals(deviceKey)) {
            deviceKey = key;
            cached = null;
            loaded = false;
            fetching = false;
            lastFetch = 0;
        }
        refreshIfNeeded();
        if (loaded && cached == null) return null;

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        fill(ctx, content);
        View card = frag.collapsibleCard("network_info", R.drawable.svc_interfaces,
                R.color.ios_blue, ctx.getString(R.string.netinfo_title), content, null, null);
        contentRef = new WeakReference<>(content);
        cardRef = new WeakReference<>(card);
        return card;
    }

    private static void refreshIfNeeded() {
        long now = System.currentTimeMillis();
        if (fetching || now - lastFetch < MIN_INTERVAL_MS) return;
        OpenWrtApi api = OpenWrtApi.getInstance();
        if (!api.isConfigured()) return;
        fetching = true;
        lastFetch = now;
        final String startKey = deviceKey;
        api.getNetworkInterfaceDump(new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject dump) {
                if (!startKey.equals(deviceKey)) {
                    fetching = false;
                    return;
                }
                Info info = parseDump(dump);
                if (info == null) {
                    finish(null);
                    return;
                }
                api.uciGetConfig("network", new ApiCallback<JsonObject>() {
                    @Override
                    public void onSuccess(JsonObject uci) {
                        info.username = findUsername(uci, info.name);
                        finish(info);
                    }

                    @Override
                    public void onFailure(ApiError error) {
                        finish(info);
                    }
                });
            }

            @Override
            public void onFailure(ApiError error) {
                fetching = false;
            }
        });
    }

    private static void finish(Info info) {
        cached = info;
        loaded = true;
        fetching = false;
        LinearLayout content = contentRef.get();
        View card = cardRef.get();
        if (content == null || card == null) return;
        if (info == null) {
            card.setVisibility(View.GONE);
            return;
        }
        card.setVisibility(View.VISIBLE);
        fill(content.getContext(), content);
    }

    static Info parseDump(JsonObject dump) {
        if (dump == null || !dump.has("interface") || !dump.get("interface").isJsonArray()) {
            return null;
        }
        JsonObject pick = null;
        for (JsonElement el : dump.getAsJsonArray("interface")) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            if (!"pppoe".equals(str(o, "proto"))) continue;
            if (pick == null || (bool(o, "up") && !bool(pick, "up"))) pick = o;
        }
        if (pick == null) return null;

        Info info = new Info();
        info.name = str(pick, "interface");
        info.up = bool(pick, "up");
        info.uptime = pick.has("uptime") && !pick.get("uptime").isJsonNull()
                ? pick.get("uptime").getAsLong() : 0;
        info.device = str(pick, "l3_device");
        if (info.device.isEmpty()) info.device = str(pick, "device");

        JsonArray v4 = arr(pick, "ipv4-address");
        if (v4 != null && v4.size() > 0 && v4.get(0).isJsonObject()) {
            info.ip = str(v4.get(0).getAsJsonObject(), "address");
        }
        JsonArray routes = arr(pick, "route");
        if (routes != null) {
            for (JsonElement el : routes) {
                if (!el.isJsonObject()) continue;
                JsonObject r = el.getAsJsonObject();
                String hop = str(r, "nexthop");
                if (hop.isEmpty()) continue;
                if (info.gateway.isEmpty()) info.gateway = hop;
                if ("0.0.0.0".equals(str(r, "target"))) {
                    info.gateway = hop;
                    break;
                }
            }
        }
        JsonArray dns = arr(pick, "dns-server");
        if (dns != null) {
            List<String> list = new ArrayList<>();
            for (JsonElement e : dns) list.add(e.getAsString());
            info.dns = String.join(", ", list);
        }
        return info;
    }

    static String findUsername(JsonObject uci, String name) {
        if (uci == null) return "";
        JsonObject values = uci.has("values") && uci.get("values").isJsonObject()
                ? uci.getAsJsonObject("values") : uci;
        if (values.has(name) && values.get(name).isJsonObject()) {
            String u = str(values.getAsJsonObject(name), "username");
            if (!u.isEmpty()) return u;
        }
        for (String key : values.keySet()) {
            if (!values.get(key).isJsonObject()) continue;
            JsonObject s = values.getAsJsonObject(key);
            if ("pppoe".equals(str(s, "proto")) && !str(s, "username").isEmpty()) {
                return str(s, "username");
            }
        }
        return "";
    }

    private static void fill(Context ctx, LinearLayout content) {
        content.removeAllViews();
        if (!loaded || cached == null) {
            addRow(ctx, content, R.string.netinfo_status, ctx.getString(R.string.netinfo_loading), 0);
            return;
        }
        Info i = cached;
        addRow(ctx, content, R.string.netinfo_status,
                ctx.getString(i.up ? R.string.netinfo_online : R.string.netinfo_offline),
                i.up ? R.color.ios_green : R.color.ios_red);
        if (!i.username.isEmpty()) addRow(ctx, content, R.string.netinfo_account, i.username, 0);
        if (!i.ip.isEmpty()) addRow(ctx, content, R.string.netinfo_ip, i.ip, 0);
        if (!i.gateway.isEmpty()) addRow(ctx, content, R.string.netinfo_gateway, i.gateway, 0);
        if (!i.dns.isEmpty()) addRow(ctx, content, R.string.netinfo_dns, i.dns, 0);
        if (i.up && i.uptime > 0) {
            long d = i.uptime / 86400;
            long h = (i.uptime % 86400) / 3600;
            long m = (i.uptime % 3600) / 60;
            addRow(ctx, content, R.string.netinfo_uptime,
                    ctx.getString(R.string.netinfo_uptime_fmt, d, h, m), 0);
        }
        if (!i.device.isEmpty()) addRow(ctx, content, R.string.netinfo_device, i.device, 0);
    }

    private static void addRow(Context ctx, LinearLayout parent, int labelRes, String value,
                               int colorRes) {
        View row = LayoutInflater.from(ctx).inflate(R.layout.view_info_row, parent, false);
        ((TextView) row.findViewById(R.id.row_label)).setText(labelRes);
        TextView v = row.findViewById(R.id.row_value);
        v.setText(value);
        if (colorRes != 0) v.setTextColor(ctx.getColor(colorRes));
        parent.addView(row);
    }

    private static String str(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return "";
        try {
            return o.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean bool(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return false;
        try {
            return o.get(key).getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }

    private static JsonArray arr(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key) : null;
    }
}
