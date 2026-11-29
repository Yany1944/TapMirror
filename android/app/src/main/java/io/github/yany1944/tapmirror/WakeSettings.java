package io.github.yany1944.tapmirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Settings → "Turning on the PC": Wake-on-LAN by hand (MAC, broadcast address, port) and the home
 * router, through which the PC wakes from any network (SSH + ether-wake). Rows like iOS settings:
 * the value on the right, a tap edits it.
 */
final class WakeSettings {
    private final Activity a;
    private final Prefs p;
    private final LinearLayout wakeList, pubList, routerList;

    WakeSettings(Activity a, View page) {
        this.a = a;
        this.p = new Prefs(a);
        wakeList = page.findViewById(R.id.wakeList);
        pubList = page.findViewById(R.id.pubList);
        routerList = page.findViewById(R.id.routerList);
        render();
    }

    void render() {
        wakeList.removeAllViews();
        String auto = p.sp.getString("pc_macs", "").split(",")[0];
        String mac = Waker.normalizeMac(p.sp.getString("wol_mac", ""));
        row(wakeList, R.string.wol_mac, mac != null ? mac
                        : Waker.normalizeMac(auto) != null ? a.getString(R.string.wol_auto_value, Waker.normalizeMac(auto)) : a.getString(R.string.wol_none),
                () -> edit(R.string.wol_mac, R.string.wol_mac_hint, "wol_mac", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, v -> {
                    if (!v.isEmpty() && Waker.normalizeMac(v) == null) return a.getString(R.string.wol_mac_bad);
                    p.put("wol_mac", v.isEmpty() ? "" : Waker.normalizeMac(v));
                    return null;
                }));
        row(wakeList, R.string.wol_bcast, value("wol_bcast", R.string.wol_auto),
                () -> edit(R.string.wol_bcast, R.string.wol_bcast_hint, "wol_bcast", InputType.TYPE_CLASS_PHONE, v -> {
                    if (!v.isEmpty() && !v.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return a.getString(R.string.wol_bcast_bad);
                    p.put("wol_bcast", v);
                    return null;
                }));
        row(wakeList, R.string.wol_port, String.valueOf(p.sp.getInt("wol_port", 9)),
                () -> editInt(R.string.wol_port, "wol_port", 9));

        pubList.removeAllViews();
        row(pubList, R.string.pub_host, value("pub_host", R.string.ssh_not_set),
                () -> edit(R.string.pub_host, R.string.pub_host_hint, "pub_host", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, v -> {
                    if (v.matches(".*[\\s/:].*")) return a.getString(R.string.pub_host_bad);
                    p.put("pub_host", v);
                    return null;
                }));
        if (p.pubOn()) {
            row(pubList, R.string.pub_wol_port, String.valueOf(p.pubWolPort()), () -> editInt(R.string.pub_wol_port, "pub_wol_port", 9));
            row(pubList, R.string.pub_pc_port, String.valueOf(p.pubPcPort()), () -> editInt(R.string.pub_pc_port, "pub_pc_port", Net.PC_PORT));
        }

        routerList.removeAllViews();
        Switch sw = new Switch(a);
        sw.setText(R.string.ssh_on);
        sw.setTextSize(16);
        sw.setTextColor(a.getColor(R.color.text));
        sw.setMinHeight(Ui.dp(a, 52));
        sw.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0);
        sw.setChecked(p.sp.getBoolean("ssh_on", false));
        sw.setOnCheckedChangeListener((b, on) -> {
            p.put("ssh_on", on);
            render();
        });
        routerList.addView(sw);
        if (!p.sp.getBoolean("ssh_on", false)) return;

        row(routerList, R.string.ssh_host, value("ssh_host", R.string.ssh_not_set),
                () -> edit(R.string.ssh_host, R.string.ssh_host_hint, "ssh_host", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, v -> {
                    if (!v.equals(p.sp.getString("ssh_host", ""))) p.put("ssh_known", ""); // a new router: learn its key again
                    p.put("ssh_host", v);
                    return null;
                }));
        row(routerList, R.string.ssh_port, String.valueOf(p.sp.getInt("ssh_port", 22)), () -> editInt(R.string.ssh_port, "ssh_port", 22));
        row(routerList, R.string.ssh_user, value("ssh_user", R.string.ssh_not_set),
                () -> edit(R.string.ssh_user, 0, "ssh_user", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, v -> {
                    p.put("ssh_user", v);
                    return null;
                }));
        boolean key = p.sp.getBoolean("ssh_use_key", false);
        row(routerList, R.string.ssh_auth, a.getString(key ? R.string.ssh_auth_key : R.string.ssh_auth_password), () ->
                new AlertDialog.Builder(a)
                        .setTitle(R.string.ssh_auth)
                        .setSingleChoiceItems(new String[]{a.getString(R.string.ssh_auth_password), a.getString(R.string.ssh_auth_key)},
                                key ? 1 : 0, (d, which) -> {
                                    p.put("ssh_use_key", which == 1);
                                    d.dismiss();
                                    render();
                                })
                        .show());
        if (key) {
            row(routerList, R.string.ssh_key, secretState("ssh_key"), () -> editSecret(R.string.ssh_key, R.string.ssh_key_hint, "ssh_key", true));
            row(routerList, R.string.ssh_passphrase, secretState("ssh_passphrase"),
                    () -> editSecret(R.string.ssh_passphrase, 0, "ssh_passphrase", false));
        } else {
            row(routerList, R.string.ssh_password, secretState("ssh_password"),
                    () -> editSecret(R.string.ssh_password, 0, "ssh_password", false));
        }
        row(routerList, R.string.ssh_cmd, p.sp.getString("ssh_cmd", "ether-wake -i br0"),
                () -> edit(R.string.ssh_cmd, R.string.ssh_cmd_hint, "ssh_cmd", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, v -> {
                    p.put("ssh_cmd", v.isEmpty() ? "ether-wake -i br0" : v);
                    return null;
                }));
        TextView test = action(R.string.ssh_test);
        test.setOnClickListener(v -> test());
        routerList.addView(test);
        String fp = Ssh.fingerprint(p);
        if (fp != null) {
            TextView reset = action(R.string.ssh_reset_key);
            reset.setTextColor(a.getColor(R.color.red));
            reset.setOnClickListener(v -> new AlertDialog.Builder(a)
                    .setTitle(R.string.ssh_reset_key)
                    .setMessage(a.getString(R.string.ssh_reset_key_q, fp))
                    .setPositiveButton(R.string.ssh_reset_key, (d, w) -> {
                        p.put("ssh_known", "");
                        render();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show());
            routerList.addView(reset);
        }
    }

    private void test() {
        Toast.makeText(a, R.string.ssh_testing, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            try {
                String version = Ssh.exec(a, p, Ssh.fromPrefs(p), null);
                msg = a.getString(R.string.ssh_test_ok, version == null ? "" : version, Ssh.fingerprint(p));
            } catch (Exception e) {
                msg = e.getMessage();
            }
            String m = msg;
            a.runOnUiThread(() -> {
                new AlertDialog.Builder(a).setTitle(R.string.ssh_test).setMessage(m).setPositiveButton(android.R.string.ok, null).show();
                render();
            });
        }).start();
    }

    // ---------- rows and dialogs ----------

    private String value(String key, int empty) {
        String v = p.sp.getString(key, "").trim();
        return v.isEmpty() ? a.getString(empty) : v;
    }

    private String secretState(String key) {
        return a.getString(p.sp.getString(key, "").isEmpty() ? R.string.ssh_not_set : R.string.ssh_saved);
    }

    private void row(LinearLayout list, int label, String value, Runnable onTap) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(Ui.dp(a, 52));
        r.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0);
        android.util.TypedValue tv = new android.util.TypedValue();
        a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        r.setBackgroundResource(tv.resourceId);
        TextView l = new TextView(a);
        l.setText(label);
        l.setTextSize(16);
        l.setTextColor(a.getColor(R.color.text));
        r.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = new TextView(a);
        v.setText(value);
        v.setTextSize(15);
        v.setTextColor(a.getColor(R.color.text2));
        v.setGravity(Gravity.END);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        vp.setMarginStart(Ui.dp(a, 12));
        r.addView(v, vp);
        r.setOnClickListener(x -> onTap.run());
        list.addView(r);
    }

    private TextView action(int text) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(16);
        t.setTextColor(a.getColor(R.color.accent));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(Ui.dp(a, 52));
        t.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0);
        android.util.TypedValue tv = new android.util.TypedValue();
        a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        t.setBackgroundResource(tv.resourceId);
        return t;
    }

    interface Check {
        /** Saves the value; returns an error to show, or null when it's fine. */
        String save(String v);
    }

    private EditText field(int hint, int inputType) {
        EditText e = new EditText(a);
        e.setInputType(inputType);
        if (hint != 0) e.setHint(hint);
        return e;
    }

    private void showField(int title, EditText e, Check check) {
        FrameLayout box = new FrameLayout(a);
        int pad = Ui.dp(a, 22);
        box.setPadding(pad, 0, pad, 0);
        box.addView(e);
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        // stays open while the value is wrong
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
            String err = check.save(e.getText().toString().trim());
            if (err != null) {
                e.setError(err);
                return;
            }
            d.dismiss();
            render();
        });
    }

    private void edit(int title, int hint, String key, int inputType, Check check) {
        EditText e = field(hint, inputType);
        e.setText(p.sp.getString(key, ""));
        e.setSelection(e.length());
        showField(title, e, check);
    }

    private void editInt(int title, String key, int def) {
        EditText e = field(0, InputType.TYPE_CLASS_NUMBER);
        e.setText(String.valueOf(p.sp.getInt(key, def)));
        e.setSelection(e.length());
        showField(title, e, v -> {
            int n;
            try {
                n = Integer.parseInt(v);
            } catch (NumberFormatException ex) {
                n = -1;
            }
            if (n < 1 || n > 65535) return a.getString(R.string.port_bad);
            p.sp.edit().putInt(key, n).apply();
            if (key.equals("ssh_port")) p.put("ssh_known", ""); // another port is another place
            return null;
        });
    }

    /** Secrets are never shown again: the field starts empty, and an empty OK keeps the old value. */
    private void editSecret(int title, int hint, String key, boolean multiline) {
        EditText e = field(hint, multiline
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (multiline) {
            e.setMinLines(4);
            e.setMaxLines(8);
            e.setTextSize(12);
            e.setTypeface(android.graphics.Typeface.MONOSPACE);
        }
        showField(title, e, v -> {
            if (!v.isEmpty()) p.put(key, Secrets.encrypt(v));
            return null;
        });
    }
}
