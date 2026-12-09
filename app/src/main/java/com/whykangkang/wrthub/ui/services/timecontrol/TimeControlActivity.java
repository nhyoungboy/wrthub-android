package com.whykangkang.wrthub.ui.services.timecontrol;

import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.whykangkang.wrthub.R;
import com.whykangkang.wrthub.api.ApiCallback;
import com.whykangkang.wrthub.api.ApiError;
import com.whykangkang.wrthub.api.TimeControlApi;
import com.whykangkang.wrthub.api.WolApi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Internet time control (luci-app-timecontrol).
 *
 * Service status, control intensity, and the device rules. Each rule row has an on/off switch;
 * tap a row to edit it, use the last row to add one. Everything is stored in the router's
 * timecontrol UCI config, so the web page and this app show the same rules.
 */
public class TimeControlActivity extends AppCompatActivity {

    private static final Pattern TIME = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");
    private static final String[] MODES = {"period", "duration", "combined"};
    private static final String[] RESETS = {"daily", "weekly", "monthly", "never"};

    private LinearLayout sections;
    private TimeControlApi.Config config;
    private Boolean running;
    private String error;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_timecontrol);
        sections = findViewById(R.id.tc_sections);
        render();
        reload();
    }

    private String t(String zh, String en) {
        return "zh".equals(getResources().getConfiguration().getLocales().get(0).getLanguage())
                ? zh : en;
    }

    // =====================================================================
    // Loading
    // =====================================================================

    private void reload() {
        TimeControlApi.load(new ApiCallback<TimeControlApi.Config>() {
            @Override
            public void onSuccess(TimeControlApi.Config result) {
                config = result;
                error = null;
                render();
            }

            @Override
            public void onFailure(ApiError e) {
                error = e.getMessage();
                render();
            }
        });
        TimeControlApi.isRunning(new ApiCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean value) {
                running = value;
                render();
            }

            @Override
            public void onFailure(ApiError e) {
            }
        });
    }

    private ApiCallback<Void> afterChange() {
        busy = true;
        return new ApiCallback<Void>() {
            @Override
            public void onSuccess(Void unused) {
                busy = false;
                reload();
            }

            @Override
            public void onFailure(ApiError e) {
                busy = false;
                alert(t("操作失败:", "Failed: ") + e.getMessage());
                reload();
            }
        };
    }

    // =====================================================================
    // Page
    // =====================================================================

    private void render() {
        if (isFinishing()) return;
        sections.removeAllViews();
        if (config == null) {
            sections.addView(note(error != null ? error : t("加载中…", "Loading…")));
            return;
        }

        sections.addView(header(t("服务", "Service")));
        LinearLayout service = card();
        String status = running == null ? "…"
                : running ? t("● 运行中", "● Running") : t("○ 未运行", "○ Not running");
        service.addView(valueRow(t("运行状态", "Status"), status, this::reload));
        service.addView(separator());
        service.addView(valueRow(t("控制强度", "Control Intensity"), chainLabel(config.chain),
                this::pickChain));
        sections.addView(note(t("“强控制”会让被控设备连不上路由器后台,请谨慎使用。没有任何已启用的规则时服务不会运行。",
                "Strong control also blocks controlled devices from the router admin page. The service only runs while at least one rule is enabled.")));

        sections.addView(header(t("设备规则", "Device Rules")));
        LinearLayout rules = card();
        for (TimeControlApi.Rule rule : config.rules) {
            rules.addView(ruleRow(rule, rules));
            rules.addView(separator());
        }
        rules.addView(valueRow(t("+ 添加规则", "+ Add Rule"), "", () -> showRuleDialog(null)));
        sections.addView(note(t("轻点规则编辑,右侧开关启用或停用。修改后会自动重启服务。",
                "Tap a rule to edit it; the switch enables or disables it. The service restarts automatically after a change.")));
    }

    private View ruleRow(TimeControlApi.Rule rule, ViewGroup parent) {
        View row = LayoutInflater.from(this).inflate(R.layout.view_switch_row, parent, false);
        TextView label = row.findViewById(R.id.row_label);
        label.setSingleLine(false);
        label.setMaxLines(3);
        label.setText(ruleTitle(rule) + "\n" + ruleSummary(rule));
        SwitchMaterial toggle = row.findViewById(R.id.row_switch);
        toggle.setChecked(rule.enabled);
        toggle.setOnCheckedChangeListener((b, on) -> {
            if (busy) return;
            Map<String, String> values = new LinkedHashMap<>();
            values.put("enable", on ? "1" : "0");
            TimeControlApi.saveRule(rule.section, values, null, afterChange());
        });
        row.setOnClickListener(v -> showRuleDialog(rule));
        return row;
    }

    private String ruleTitle(TimeControlApi.Rule rule) {
        return rule.comment.isEmpty() ? rule.mac : rule.comment;
    }

    private String ruleSummary(TimeControlApi.Rule rule) {
        StringBuilder sb = new StringBuilder();
        if (!rule.comment.isEmpty()) sb.append(rule.mac).append(" · ");
        if (!"duration".equals(rule.timeMode)) {
            sb.append(rule.timeStart).append("–").append(rule.timeEnd).append(" · ");
        }
        if (!"period".equals(rule.timeMode)) {
            sb.append(rule.duration).append(t(" 分钟 · ", " min · "));
        }
        sb.append(weekText(rule.week));
        return sb.toString();
    }

    // =====================================================================
    // Choices
    // =====================================================================

    private String chainLabel(String chain) {
        return "input".equals(chain) ? t("强控制 (input)", "Strong (input)")
                : t("普通转发控制 (forward)", "Ordinary (forward)");
    }

    private void pickChain() {
        String[] values = {"forward", "input"};
        CharSequence[] labels = {chainLabel("forward"), chainLabel("input")};
        int checked = "input".equals(config.chain) ? 1 : 0;
        new MaterialAlertDialogBuilder(this)
                .setTitle(t("控制强度", "Control Intensity"))
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    if (values[which].equals(config.chain) || busy) return;
                    TimeControlApi.setChain(config.globalSection, values[which], afterChange());
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private String modeLabel(String mode) {
        switch (mode) {
            case "duration":
                return t("上网时长(限定分钟数)", "Duration limit");
            case "combined":
                return t("时间段 + 时长", "Period + duration");
            default:
                return t("时间段(仅时段内可上网)", "Time period (online only inside it)");
        }
    }

    private String resetLabel(String reset) {
        switch (reset) {
            case "weekly":
                return t("每周重置", "Reset weekly");
            case "monthly":
                return t("每月重置", "Reset monthly");
            case "never":
                return t("不重置", "Never reset");
            default:
                return t("每天重置", "Reset daily");
        }
    }

    private String[] dayNames() {
        return "zh".equals(getResources().getConfiguration().getLocales().get(0).getLanguage())
                ? new String[]{"周一", "周二", "周三", "周四", "周五", "周六", "周日"}
                : new String[]{"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    }

    private String weekText(String week) {
        if (week == null || week.isEmpty() || "0".equals(week)) return t("每天", "Every day");
        if ("1,2,3,4,5".equals(week)) return t("工作日", "Weekdays");
        if ("6,7".equals(week)) return t("休息日", "Weekend");
        String[] names = dayNames();
        StringBuilder sb = new StringBuilder();
        for (String d : week.split(",")) {
            try {
                int i = Integer.parseInt(d.trim());
                if (i >= 1 && i <= 7) {
                    if (sb.length() > 0) sb.append(" ");
                    sb.append(names[i - 1]);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return sb.length() == 0 ? week : sb.toString();
    }

    // =====================================================================
    // Rule editor
    // =====================================================================

    private void showRuleDialog(TimeControlApi.Rule rule) {
        boolean editing = rule != null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        EditText comment = field(t("备注(可选)", "Note (optional)"), editing ? rule.comment : "");
        EditText address = field("192.168.1.100 / AA:BB:CC:DD:EE:FF", editing ? rule.mac : "");
        EditText start = field("00:00", editing ? rule.timeStart : "00:00");
        EditText end = field("23:55", editing ? rule.timeEnd : "23:55");
        EditText duration = field("60", editing ? rule.duration : "60");
        duration.setInputType(InputType.TYPE_CLASS_NUMBER);
        String[] mode = {editing ? rule.timeMode : "period"};
        String[] reset = {editing ? rule.resetCycle : "daily"};
        String[] week = {editing ? rule.week : "0"};

        CheckBox useDuration = new CheckBox(this);
        useDuration.setText(t("在允许的时间段内限制上网时长", "Limit duration inside the period"));
        useDuration.setChecked(editing && rule.useDuration);
        CheckBox enabled = new CheckBox(this);
        enabled.setText(t("启用这条规则", "Enable this rule"));
        enabled.setChecked(!editing || rule.enabled);

        TextView pickHost = link(t("从在线设备选择 ›", "Pick from devices ›"));
        TextView modeRow = link("");
        TextView resetRow = link("");
        TextView weekRow = link("");

        LinearLayout timeGroup = group();
        timeGroup.addView(caption(t("允许开始时间 (HH:MM)", "Allowed from (HH:MM)")));
        timeGroup.addView(start);
        timeGroup.addView(caption(t("允许结束时间 (HH:MM)", "Allowed until (HH:MM)")));
        timeGroup.addView(end);
        LinearLayout durGroup = group();
        durGroup.addView(caption(t("允许上网时长(分钟)", "Allowed duration (minutes)")));
        durGroup.addView(duration);
        durGroup.addView(caption(t("时长重置周期", "Reset cycle")));
        durGroup.addView(resetRow);

        box.addView(caption(t("备注", "Note")));
        box.addView(comment);
        box.addView(caption(t("IP / MAC 地址", "IP / MAC address")));
        box.addView(address);
        box.addView(pickHost);
        box.addView(caption(t("控制方式", "Control mode")));
        box.addView(modeRow);
        box.addView(timeGroup);
        box.addView(durGroup);
        box.addView(useDuration);
        box.addView(caption(t("生效星期", "Days")));
        box.addView(weekRow);
        box.addView(enabled);

        Runnable sync = () -> {
            modeRow.setText(modeLabel(mode[0]) + "  ›");
            resetRow.setText(resetLabel(reset[0]) + "  ›");
            weekRow.setText(weekText(week[0]) + "  ›");
            timeGroup.setVisibility("duration".equals(mode[0]) ? View.GONE : View.VISIBLE);
            durGroup.setVisibility("period".equals(mode[0]) ? View.GONE : View.VISIBLE);
            useDuration.setVisibility("combined".equals(mode[0]) ? View.VISIBLE : View.GONE);
        };
        sync.run();

        modeRow.setOnClickListener(v -> {
            CharSequence[] labels = new CharSequence[MODES.length];
            int checked = 0;
            for (int i = 0; i < MODES.length; i++) {
                labels[i] = modeLabel(MODES[i]);
                if (MODES[i].equals(mode[0])) checked = i;
            }
            new MaterialAlertDialogBuilder(this)
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        mode[0] = MODES[which];
                        d.dismiss();
                        sync.run();
                    })
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
        });
        resetRow.setOnClickListener(v -> {
            CharSequence[] labels = new CharSequence[RESETS.length];
            int checked = 0;
            for (int i = 0; i < RESETS.length; i++) {
                labels[i] = resetLabel(RESETS[i]);
                if (RESETS[i].equals(reset[0])) checked = i;
            }
            new MaterialAlertDialogBuilder(this)
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        reset[0] = RESETS[which];
                        d.dismiss();
                        sync.run();
                    })
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
        });
        weekRow.setOnClickListener(v -> {
            boolean[] checked = new boolean[7];
            if (!"0".equals(week[0]) && !week[0].isEmpty()) {
                for (String d : week[0].split(",")) {
                    try {
                        int i = Integer.parseInt(d.trim());
                        if (i >= 1 && i <= 7) checked[i - 1] = true;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle(t("生效星期(不选 = 每天)", "Days (none = every day)"))
                    .setMultiChoiceItems(dayNames(), checked, (d, which, on) -> checked[which] = on)
                    .setPositiveButton(R.string.ok, (d, w) -> {
                        StringBuilder sb = new StringBuilder();
                        int count = 0;
                        for (int i = 0; i < 7; i++) {
                            if (!checked[i]) continue;
                            count++;
                            if (sb.length() > 0) sb.append(",");
                            sb.append(i + 1);
                        }
                        week[0] = count == 0 || count == 7 ? "0" : sb.toString();
                        sync.run();
                    })
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
        });
        pickHost.setOnClickListener(v -> WolApi.loadHosts(this, new ApiCallback<List<WolApi.Host>>() {
            @Override
            public void onSuccess(List<WolApi.Host> hosts) {
                if (hosts.isEmpty()) {
                    toast(t("没有找到在线设备", "No devices found"));
                    return;
                }
                int n = Math.min(40, hosts.size());
                CharSequence[] items = new CharSequence[n];
                for (int i = 0; i < n; i++) items[i] = hosts.get(i).display(TimeControlActivity.this);
                new MaterialAlertDialogBuilder(TimeControlActivity.this)
                        .setTitle(t("选择设备(按 MAC 控制)", "Pick a device (controlled by MAC)"))
                        .setItems(items, (d, which) -> {
                            address.setText(hosts.get(which).mac);
                            if (comment.getText().toString().trim().isEmpty() && hosts.get(which).hasName(TimeControlActivity.this)) {
                                comment.setText(hosts.get(which).label(TimeControlActivity.this));
                            }
                        })
                        .setNegativeButton(R.string.action_cancel, null)
                        .show();
            }

            @Override
            public void onFailure(ApiError e) {
            }
        }));

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(editing ? t("编辑规则", "Edit Rule") : t("添加规则", "Add Rule"))
                .setView(scroll)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.ok, null);
        if (editing) {
            builder.setNeutralButton(R.string.action_delete, (d, w) -> confirmDelete(rule));
        }
        AlertDialog dialog = builder.create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String addr = address.getText().toString().trim();
            if (addr.isEmpty()) {
                toast(t("请填写 IP 或 MAC", "Enter an IP or MAC"));
                return;
            }
            if (addr.matches("(?i)^[0-9a-f]{2}([:-][0-9a-f]{2}){5}$")) addr = WolApi.normalizeMac(addr);
            String m = mode[0];
            String from = start.getText().toString().trim();
            String to = end.getText().toString().trim();
            if (!"duration".equals(m) && !(TIME.matcher(from).matches() && TIME.matcher(to).matches())) {
                toast(t("时间格式应为 HH:MM,例如 08:30", "Use HH:MM, for example 08:30"));
                return;
            }
            String minutes = duration.getText().toString().trim();
            if (!"period".equals(m)) {
                int n;
                try {
                    n = Integer.parseInt(minutes);
                } catch (NumberFormatException e) {
                    n = 0;
                }
                if (n < 1) {
                    toast(t("时长至少 1 分钟", "Duration must be at least 1 minute"));
                    return;
                }
                minutes = String.valueOf(n);
            }
            Map<String, String> values = new LinkedHashMap<>();
            values.put("mac", addr);
            values.put("enable", enabled.isChecked() ? "1" : "0");
            values.put("time_mode", m);
            values.put("week", week[0]);
            String note = comment.getText().toString().trim();
            if (!note.isEmpty()) values.put("comment", note);
            if (!"duration".equals(m)) {
                values.put("timestart", from);
                values.put("timeend", to);
            }
            if (!"period".equals(m)) {
                values.put("duration", minutes);
                values.put("reset_cycle", reset[0]);
            }
            if ("combined".equals(m)) values.put("use_duration", useDuration.isChecked() ? "1" : "0");
            List<String> remove = new ArrayList<>();
            if (editing && note.isEmpty() && !rule.comment.isEmpty()) remove.add("comment");
            v.setEnabled(false);
            TimeControlApi.saveRule(editing ? rule.section : null, values, remove,
                    new ApiCallback<Void>() {
                        @Override
                        public void onSuccess(Void unused) {
                            dialog.dismiss();
                            reload();
                        }

                        @Override
                        public void onFailure(ApiError e) {
                            v.setEnabled(true);
                            alert(t("保存失败:", "Save failed: ") + e.getMessage());
                        }
                    });
        });
    }

    private void confirmDelete(TimeControlApi.Rule rule) {
        new MaterialAlertDialogBuilder(this)
                .setMessage(t("删除这条规则?", "Delete this rule?") + "\n" + ruleTitle(rule))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) ->
                        TimeControlApi.deleteRule(rule.section, afterChange()))
                .show();
    }

    // =====================================================================
    // Views
    // =====================================================================

    private EditText field(String hint, String text) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setText(text);
        return e;
    }

    private TextView caption(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(getColor(R.color.label_secondary));
        tv.setPadding(0, dp(12), 0, 0);
        return tv;
    }

    private TextView link(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(16);
        tv.setTextColor(getColor(R.color.ios_blue));
        tv.setPadding(0, dp(10), 0, dp(10));
        return tv;
    }

    private LinearLayout group() {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        return g;
    }

    private TextView header(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextAppearance(R.style.TextAppearance_Wrthub_SectionHeader);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(20), 0, dp(8));
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView note(String text) {
        TextView footer = new TextView(this);
        footer.setText(text);
        footer.setTextSize(13);
        footer.setTextColor(getColor(R.color.label_secondary));
        footer.setLineSpacing(0, 1.1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(8), dp(16), 0);
        footer.setLayoutParams(lp);
        return footer;
    }

    private LinearLayout card() {
        MaterialCardView card = (MaterialCardView) LayoutInflater.from(this)
                .inflate(R.layout.view_section_card, sections, false);
        sections.addView(card);
        return card.findViewById(R.id.section_rows);
    }

    private View valueRow(String label, String value, Runnable onClick) {
        View row = LayoutInflater.from(this).inflate(R.layout.view_value_row, sections, false);
        ((TextView) row.findViewById(R.id.row_label)).setText(label);
        TextView v = row.findViewById(R.id.row_value);
        v.setText(value);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        v.setMaxWidth(getResources().getDisplayMetrics().widthPixels * 3 / 5);
        row.setOnClickListener(x -> onClick.run());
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

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void alert(String message) {
        if (isFinishing()) return;
        new MaterialAlertDialogBuilder(this)
                .setMessage(message)
                .setPositiveButton(R.string.ok, null)
                .show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
