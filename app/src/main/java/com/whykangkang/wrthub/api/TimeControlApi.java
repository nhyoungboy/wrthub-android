package com.whykangkang.wrthub.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Internet time control, matching luci-app-timecontrol.
 *
 * Same approach as the Wake on LAN screen: the rules live in the router's UCI config
 * "timecontrol" (one global section plus one "device" section per rule), read with uci get and
 * written with uci add / set / delete over ubus. After a commit the init script is restarted,
 * because its procd reload trigger only fires on a LuCI apply.
 */
public final class TimeControlApi {

    public static final String CONFIG = "timecontrol";
    private static final String INIT = "/etc/init.d/timecontrol";

    private TimeControlApi() {
    }

    /** One device rule */
    public static final class Rule {
        public final String section;
        public final String comment;
        /** IP, IP range / CIDR, or MAC */
        public final String mac;
        public final boolean enabled;
        /** period / duration / combined */
        public final String timeMode;
        public final String timeStart;
        public final String timeEnd;
        public final String duration;
        public final String resetCycle;
        public final boolean useDuration;
        /** 0 = every day, otherwise comma separated 1..7 */
        public final String week;

        Rule(String section, String comment, String mac, boolean enabled, String timeMode,
             String timeStart, String timeEnd, String duration, String resetCycle,
             boolean useDuration, String week) {
            this.section = section;
            this.comment = comment;
            this.mac = mac;
            this.enabled = enabled;
            this.timeMode = timeMode;
            this.timeStart = timeStart;
            this.timeEnd = timeEnd;
            this.duration = duration;
            this.resetCycle = resetCycle;
            this.useDuration = useDuration;
            this.week = week;
        }
    }

    public static final class Config {
        /** UCI id of the global section (type timecontrol) */
        public String globalSection = "";
        /** forward = ordinary control, input = strong control */
        public String chain = "forward";
        public final List<Rule> rules = new ArrayList<>();
    }

    /** Read the whole config; failure is reported so the screen can show it */
    public static void load(ApiCallback<Config> cb) {
        OpenWrtApi.getInstance().uciGetConfig(CONFIG, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject result) {
                cb.onSuccess(parse(result));
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onFailure(error);
            }
        });
    }

    /** Testable: uci get response to Config; rules keep their order from the config file */
    public static Config parse(JsonObject result) {
        Config config = new Config();
        if (result == null) return config;
        JsonObject values = result.has("values") && result.get("values").isJsonObject()
                ? result.getAsJsonObject("values") : result;
        List<JsonObject> devices = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : values.entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            JsonObject o = e.getValue().getAsJsonObject();
            String type = str(o, ".type");
            if ("device".equals(type)) {
                if (!o.has(".name")) o.addProperty(".name", e.getKey());
                devices.add(o);
            } else if ("timecontrol".equals(type)) {
                config.globalSection = e.getKey();
                String chain = str(o, "chain");
                if (!chain.isEmpty()) config.chain = chain;
            }
        }
        devices.sort((a, b) -> Integer.compare(index(a), index(b)));
        for (JsonObject o : devices) {
            config.rules.add(new Rule(str(o, ".name"), str(o, "comment"), str(o, "mac"),
                    "1".equals(str(o, "enable")),
                    orDefault(str(o, "time_mode"), "period"),
                    orDefault(str(o, "timestart"), "00:00"),
                    orDefault(str(o, "timeend"), "00:00"),
                    orDefault(str(o, "duration"), "60"),
                    orDefault(str(o, "reset_cycle"), "daily"),
                    "1".equals(str(o, "use_duration")),
                    orDefault(str(o, "week"), "0")));
        }
        return config;
    }

    /** Whether the timecontrolctrl daemon is running (same check as the web page) */
    public static void isRunning(ApiCallback<Boolean> cb) {
        OpenWrtApi.getInstance().fileExec("/bin/ps", new String[]{"w"}, 10,
                new ApiCallback<JsonObject>() {
                    @Override
                    public void onSuccess(JsonObject r) {
                        cb.onSuccess(str(r, "stdout").contains("timecontrolctrl"));
                    }

                    @Override
                    public void onFailure(ApiError error) {
                        cb.onSuccess(false);
                    }
                });
    }

    /** Set the control intensity (forward / input) on the global section */
    public static void setChain(String globalSection, String chain, ApiCallback<Void> cb) {
        JsonObject values = new JsonObject();
        values.addProperty("chain", chain);
        JsonObject p = new JsonObject();
        p.addProperty("config", CONFIG);
        if (globalSection == null || globalSection.isEmpty()) {
            p.addProperty("type", "timecontrol");
            p.add("values", values);
            call("add", p, cb, () -> apply(cb));
        } else {
            p.addProperty("section", globalSection);
            p.add("values", values);
            call("set", p, cb, () -> apply(cb));
        }
    }

    /**
     * Add a rule (section == null) or update one. Options in remove are deleted, for example a
     * note that was cleared. Commits and restarts the service when done.
     */
    public static void saveRule(String section, Map<String, String> values, List<String> remove,
                                ApiCallback<Void> cb) {
        JsonObject vals = new JsonObject();
        for (Map.Entry<String, String> e : values.entrySet()) {
            vals.addProperty(e.getKey(), e.getValue());
        }
        JsonObject p = new JsonObject();
        p.addProperty("config", CONFIG);
        if (section == null) {
            p.addProperty("type", "device");
            p.add("values", vals);
            call("add", p, cb, () -> apply(cb));
            return;
        }
        p.addProperty("section", section);
        p.add("values", vals);
        call("set", p, cb, () -> {
            if (remove == null || remove.isEmpty()) {
                apply(cb);
                return;
            }
            JsonObject d = new JsonObject();
            d.addProperty("config", CONFIG);
            d.addProperty("section", section);
            JsonArray options = new JsonArray();
            for (String o : remove) options.add(o);
            d.add("options", options);
            call("delete", d, cb, () -> apply(cb));
        });
    }

    public static void deleteRule(String section, ApiCallback<Void> cb) {
        JsonObject p = new JsonObject();
        p.addProperty("config", CONFIG);
        p.addProperty("section", section);
        call("delete", p, cb, () -> apply(cb));
    }

    private static void call(String method, JsonObject params, ApiCallback<Void> cb, Runnable next) {
        OpenWrtApi.getInstance().makeUbusCall("uci", method, params, null,
                new ApiCallback<JsonObject>() {
                    @Override
                    public void onSuccess(JsonObject r) {
                        next.run();
                    }

                    @Override
                    public void onFailure(ApiError error) {
                        cb.onFailure(error);
                    }
                });
    }

    /** Commit, then restart the service so the new rules take effect; a failed restart is not fatal */
    private static void apply(ApiCallback<Void> cb) {
        JsonObject p = new JsonObject();
        p.addProperty("config", CONFIG);
        OpenWrtApi api = OpenWrtApi.getInstance();
        api.makeUbusCall("uci", "commit", p, null, new ApiCallback<JsonObject>() {
            @Override
            public void onSuccess(JsonObject r) {
                api.fileExec(INIT, new String[]{"restart"}, 30, new ApiCallback<JsonObject>() {
                    @Override
                    public void onSuccess(JsonObject x) {
                        cb.onSuccess(null);
                    }

                    @Override
                    public void onFailure(ApiError error) {
                        cb.onSuccess(null);
                    }
                });
            }

            @Override
            public void onFailure(ApiError error) {
                cb.onFailure(error);
            }
        });
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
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
