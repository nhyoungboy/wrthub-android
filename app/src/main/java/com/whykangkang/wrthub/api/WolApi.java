package com.whykangkang.wrthub.api;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.whykangkang.wrthub.manager.DeviceNameStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Wake on LAN, matching luci-app-wol.
 *
 * Newer luci-app-wol exposes the ubus object luci.wol (stat / exec) and only allows
 * /usr/bin/etherwake and /usr/bin/wakeonlan. When that object is present it is used for
 * detection and for sending the packet; otherwise the old behaviour is kept (file.stat and
 * file.exec on /usr/bin/etherwake and /usr/bin/wol).
 *
 * Saved targets (name, mac, iface, broadcast, password) and the default program live in the
 * UCI config luci-wol: read with loadConfig, written with saveTarget / deleteTarget.
 */
public final class WolApi {

    public static final String ETHERWAKE = "/usr/bin/etherwake";
    public static final String WOL = "/usr/bin/wol";
    public static final String WAKEONLAN = "/usr/bin/wakeonlan";

    private static final String CONFIG = "luci-wol";

    /** true when the router provides luci.wol; decided by the last checkTools call */
    private static boolean useLuciWol;

    private WolApi() {
    }

    /** The two wake tools; a router does not necessarily have both */
    public static final class Tools {
        public boolean etherwake;
        /** the second tool: wakeonlan (luci.wol) or wol (old versions) */
        public boolean wol;
        public String wolPath = WOL;
        public boolean viaLuciWol;

        public boolean any() {
            return etherwake || wol;
        }

        /** Default program. etherwake can pick the interface and broadcast, so it wins. */
        public String preferred() {
            return etherwake ? ETHERWAKE : wolPath;
        }
    }

    /** A saved target from the luci-wol UCI config */
    public static final class Target {
        /** UCI section id (cfgXXXXXX), needed to delete it */
        public final String section;
        public final String name;
        public final String mac;
        public final String iface;
        public final boolean broadcast;
        public final String password;

        Target(String section, String name, String mac, String iface, boolean broadcast,
               String password) {
            this.section = section;
            this.name = name;
            this.mac = mac;
            this.iface = iface;
            this.broadcast = broadcast;
            this.password = password;
        }
    }

    /** luci-wol UCI config: saved targets and the default program */
    public static final class Config {
        public final List<Target> targets = new ArrayList<>();
        public String executable = "";
    }

    /** A host seen on the LAN (from luci-rpc getHostHints) */
    public static final class Host {
        public final String mac;
        public final String name;
        public final String ip;

        public Host(String mac, String name, String ip) {
            this.mac = mac;
            this.name = name == null ? "" : name;
            this.ip = ip == null ? "" : ip;
        }

        /** Label order: name set on the Devices page, then host name, then IPv4/IPv6 */
        public String label(Context c) {
            String nick = DeviceNameStore.get(c, mac);
            if (nick != null) return nick;
            if (!name.isEmpty()) return name;
            if (!ip.isEmpty()) return ip;
            return "?";
        }

        /** Same as the web page: "AA:BB:CC:DD:EE:FF (label)" */
        public String display(Context c) {
            return mac + " (" + label(c) + ")";
        }

        public boolean hasName(Context c) {
            return DeviceNameStore.get(c, mac) != null || !name.isEmpty();
        }
    }

    /** Candidate interfaces to send from */
    public static final class Iface {
        public final String name;
        public final String type;

        Iface(String name, String type) {
            this.name = name;
            this.type = type == null ? "" : type;
        }
    }

    /** Detect the installed tools. Callbacks run on the main thread. */
    public static void checkTools(ApiCallback<Tools> cb) {
        OpenWrtApi.getInstance().makeUbusCall("luci.wol", "stat", null, null,
                new ApiCallback<JsonObject>() {
                    @Override
                    public void onSuccess(JsonObject r) {
                        if (r != null && (r.has("etherwake") || r.has("wakeonlan"))) {
                            Tools tools = new Tools();
                            tools.etherwake = flag(r, "etherwake");
                            tools.wol = flag(r, "wakeonlan");
                            tools.wolPath = WAKEONLAN;
                            tools.viaLuciWol = true;
                            useLuciWol = true;
                            cb.onSuccess(tools);
                        } else {
                            checkToolsViaFile(cb);
                        }
                    }

                    @Override
                    public void onFailure(ApiError error) {
                        checkToolsViaFile(cb);
                    }
                });
    }

    private static void checkToolsViaFile(ApiCallback<Tools> cb) {
        useLuciWol = false;
        OpenWrtApi api = OpenWrtApi.getInstance();
        Tools tools = new Tools();
        int[] pending = {2};
        Runnable done = () -> {
            if (--pending[0] == 0) cb.onSuccess(tools);
        };
        api.fileStat(ETHERWAKE, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                tools.etherwake = r != null && r.has("type");
                done.run();
            }

            @Override
            public void onFailure(ApiError e) {
                done.run();
            }
        });
        api.fileStat(WOL, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                tools.wol = r != null && r.has("type");
                done.run();
            }

            @Override
            public void onFailure(ApiError e) {
                done.run();
            }
        });
    }

    /** Read the luci-wol config (saved targets and default program); failure gives an empty config */
    public static void loadConfig(ApiCallback<Config> cb) {
        OpenWrtApi.getInstance().uciGetConfig(CONFIG, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject result) {
                cb.onSuccess(parseConfig(result));
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onSuccess(new Config());
            }
        });
    }

    /** Testable: uci get response to Config. Targets keep their order from the config file. */
    public static Config parseConfig(JsonObject result) {
        Config config = new Config();
        if (result == null) return config;
        JsonObject values = result.has("values") && result.get("values").isJsonObject()
                ? result.getAsJsonObject("values") : result;
        List<JsonObject> targets = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : values.entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            JsonObject o = e.getValue().getAsJsonObject();
            String type = str(o, ".type");
            if ("target".equals(type)) {
                if (!o.has(".name")) o.addProperty(".name", e.getKey());
                targets.add(o);
            } else if ("defaults".equals(e.getKey()) || "wol".equals(type)) {
                String exe = str(o, "executable");
                if (!exe.isEmpty()) config.executable = exe;
            }
        }
        targets.sort((a, b) -> Integer.compare(index(a), index(b)));
        for (JsonObject o : targets) {
            String mac = normalizeMac(str(o, "mac"));
            if (mac == null) continue;
            String name = str(o, "name");
            config.targets.add(new Target(str(o, ".name"), name.isEmpty() ? mac : name, mac,
                    str(o, "iface"), "1".equals(str(o, "broadcast")), str(o, "password")));
        }
        return config;
    }

    /** Add a target to the router's luci-wol config, same fields as the web page, then commit */
    public static void saveTarget(String name, String mac, String iface, boolean broadcast,
                                  String password, ApiCallback<Void> cb) {
        JsonObject values = new JsonObject();
        values.addProperty("name", name);
        values.addProperty("mac", mac);
        if (iface != null && !iface.isEmpty()) values.addProperty("iface", iface);
        if (broadcast) values.addProperty("broadcast", "1");
        if (password != null && !password.isEmpty()) values.addProperty("password", password);
        JsonObject p = new JsonObject();
        p.addProperty("config", CONFIG);
        p.addProperty("type", "target");
        p.add("values", values);
        OpenWrtApi.getInstance().makeUbusCall("uci", "add", p, null, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                commit(cb);
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onFailure(error);
            }
        });
    }

    /** Remove a saved target by its UCI section id, then commit */
    public static void deleteTarget(String section, ApiCallback<Void> cb) {
        JsonObject p = new JsonObject();
        p.addProperty("config", CONFIG);
        p.addProperty("section", section);
        OpenWrtApi.getInstance().makeUbusCall("uci", "delete", p, null, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                commit(cb);
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onFailure(error);
            }
        });
    }

    private static void commit(ApiCallback<Void> cb) {
        JsonObject p = new JsonObject();
        p.addProperty("config", CONFIG);
        OpenWrtApi.getInstance().makeUbusCall("uci", "commit", p, null, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                cb.onSuccess(null);
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onFailure(error);
            }
        });
    }

    /** Hosts seen on the LAN, to pick a wake target; failure gives an empty list */
    public static void loadHosts(Context context, ApiCallback<List<Host>> cb) {
        Context app = context.getApplicationContext();
        OpenWrtApi.getInstance().getHostHints(new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject result) {
                cb.onSuccess(parseHosts(app, result));
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onSuccess(new ArrayList<>());
            }
        });
    }

    /** Testable: getHostHints response to host list. Named hosts first, then by label. */
    public static List<Host> parseHosts(Context c, JsonObject data) {
        List<Host> hosts = new ArrayList<>();
        if (data == null) return hosts;
        for (Map.Entry<String, JsonElement> e : data.entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            JsonObject o = e.getValue().getAsJsonObject();
            // field names differ between versions: ipaddrs / ipv4 both exist
            String v4 = first(o, "ipaddrs", "ipv4");
            String v6 = first(o, "ip6addrs", "ipv6");
            String name = o.has("name") && o.get("name").isJsonPrimitive()
                    ? o.get("name").getAsString() : "";
            hosts.add(new Host(e.getKey().toUpperCase(Locale.ROOT), name,
                    v4 != null ? v4 : (v6 != null ? v6 : "")));
        }
        hosts.sort((a, b) -> {
            boolean an = a.hasName(c), bn = b.hasName(c);
            if (an != bn) return an ? -1 : 1;
            return a.label(c).compareToIgnoreCase(b.label(c));
        });
        return hosts;
    }

    private static String first(JsonObject o, String... keys) {
        for (String k : keys) {
            if (o.has(k) && o.get(k).isJsonArray()) {
                JsonArray arr = o.getAsJsonArray(k);
                if (arr.size() > 0 && arr.get(0).isJsonPrimitive()) return arr.get(0).getAsString();
            }
        }
        return null;
    }

    /** Interfaces to send from (luci-rpc getNetworkDevices): skips down devices and lo */
    public static void loadInterfaces(ApiCallback<List<Iface>> cb) {
        OpenWrtApi.getInstance().getNetworkDevices(new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject result) {
                cb.onSuccess(parseInterfaces(result));
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onSuccess(new ArrayList<>());
            }
        });
    }

    /** Testable: bridges first (wake packets usually go out of br-lan), then by name */
    public static List<Iface> parseInterfaces(JsonObject data) {
        List<Iface> list = new ArrayList<>();
        if (data == null) return list;
        for (Map.Entry<String, JsonElement> e : data.entrySet()) {
            if ("lo".equals(e.getKey()) || !e.getValue().isJsonObject()) continue;
            JsonObject o = e.getValue().getAsJsonObject();
            if (o.has("up") && o.get("up").isJsonPrimitive() && !o.get("up").getAsBoolean()) continue;
            String type = o.has("devtype") && o.get("devtype").isJsonPrimitive()
                    ? o.get("devtype").getAsString() : "";
            list.add(new Iface(e.getKey(), type));
        }
        list.sort((a, b) -> {
            boolean ab = "bridge".equals(a.type), bb = "bridge".equals(b.type);
            if (ab != bb) return ab ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return list;
    }

    /** Send a wake packet without a password */
    public static void wake(String mac, String executable, String iface, boolean broadcast,
                            ApiCallback<String> cb) {
        wake(mac, executable, iface, broadcast, null, cb);
    }

    /**
     * Send a wake packet. Arguments follow luci-app-wol:
     *  - etherwake:  -D [-i iface] [-b] [-p password] mac
     *  - wakeonlan:  mac
     *  - wol (old):  -v mac
     * The exit code must be checked: etherwake reports errors with a non-zero code.
     */
    public static void wake(String mac, String executable, String iface, boolean broadcast,
                            String password, ApiCallback<String> cb) {
        List<String> args = new ArrayList<>();
        if (ETHERWAKE.equals(executable)) {
            args.add("-D");
            if (iface != null && !iface.isEmpty()) {
                args.add("-i");
                args.add(iface);
            }
            if (broadcast) args.add("-b");
            if (password != null && !password.isEmpty()) {
                args.add("-p");
                args.add(password);
            }
            args.add(mac);
        } else if (WAKEONLAN.equals(executable)) {
            args.add(mac);
        } else {
            args.add("-v");
            args.add(mac);
        }
        ApiCallback<JsonObject> handler = new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                int code = r.has("code") && !r.get("code").isJsonNull() ? r.get("code").getAsInt() : 0;
                String stdout = str(r, "stdout");
                String stderr = str(r, "stderr");
                if (code == 0) {
                    cb.onSuccess(stdout);
                } else {
                    String detail = (stderr.isEmpty() ? stdout : stderr).trim();
                    cb.onFailure(new ApiError(ApiError.Type.UBUS_ERROR,
                            detail + " (exit " + code + ")", code));
                }
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onFailure(error);
            }
        };
        OpenWrtApi api = OpenWrtApi.getInstance();
        if (useLuciWol) {
            JsonObject params = new JsonObject();
            params.addProperty("name", executable);
            JsonArray arr = new JsonArray();
            for (String a : args) arr.add(a);
            params.add("args", arr);
            api.makeUbusCall("luci.wol", "exec", params, 20, handler);
        } else {
            api.fileExec(executable, args.toArray(new String[0]), 20, handler);
        }
    }

    /** Testable: normalize a MAC to AA:BB:CC:DD:EE:FF; null when invalid */
    public static String normalizeMac(String raw) {
        if (raw == null) return null;
        StringBuilder hex = new StringBuilder();
        for (char ch : raw.toUpperCase(Locale.ROOT).toCharArray()) {
            if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'F')) hex.append(ch);
        }
        if (hex.length() != 12) return null;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            if (out.length() > 0) out.append(':');
            out.append(hex, i, i + 2);
        }
        return out.toString();
    }

    private static boolean flag(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() && o.get(k).getAsBoolean();
    }

    private static int index(JsonObject o) {
        try {
            return o.has(".index") ? o.get(".index").getAsInt() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }
}
