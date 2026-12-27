package io.github.yany1944.tapmirror;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.Icon;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.net.DatagramSocket;
import java.util.Arrays;
import java.util.List;

/**
 * Four tabs: Mirror (status and quality), PC (touchpad, keyboard, power, clipboard, apps),
 * Media (what plays on the PC) and Settings (the PC, pairing, setup checklist, help).
 */
public class MainActivity extends Activity {
    static final String REPO = "https://github.com/Yany1944/TapMirror";

    // state of the link to the paired PC, shared by the PC and Media tabs
    static final int LINK_NO_PC = 0, LINK_OLD_PC = 1, LINK_NOT_PAIRED = 2, LINK_CHECKING = 3, LINK_ONLINE = 4, LINK_OFFLINE = 5;

    private static final int TAB_MIRROR = 0, TAB_CONTROL = 1, TAB_MEDIA = 2, TAB_SETTINGS = 3;
    private static final int[] TAB_IDS = {R.id.tabMirror, R.id.tabControl, R.id.tabMedia, R.id.tabSettings};
    private static final int[] PAGE_IDS = {R.id.pageMirror, R.id.pageControl, R.id.pageMedia, R.id.pageSettings};

    private Prefs p;
    private Remote remote;
    private ControlPage control;
    private WakeSettings wakeSettings;
    private MediaPage media;
    private int tab;
    private int link = LINK_NO_PC;
    private boolean linkChecking, ctlRefreshed;
    private int failures; // commands in a row without an answer
    private boolean resumed;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            // only the Mirror tab shows the session; elsewhere this timer stops (selectTab starts it again)
            if (tab != TAB_MIRROR) return;
            renderSession();
            handler.postDelayed(this, 700);
        }
    };
    // an offline PC may come back (woken up, Wi-Fi back): look again now and then while a PC tab is open
    private final Runnable recheck = new Runnable() {
        @Override
        public void run() {
            if (resumed && (tab == TAB_CONTROL || tab == TAB_MEDIA) && link == LINK_OFFLINE) checkLink(true);
            handler.postDelayed(this, 8000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        p = new Prefs(this);
        remote = Remote.get(this);

        findViewById(R.id.btnToggle).setOnClickListener(v -> {
            if (MirrorService.state == MirrorService.IDLE) MirrorService.start(this);
            else MirrorService.stop(this);
        });
        findViewById(R.id.btnDownload).setOnClickListener(v -> open(REPO + "/releases/latest"));
        findViewById(R.id.btnGithub).setOnClickListener(v -> open(REPO));
        findViewById(R.id.btnReport).setOnClickListener(v -> new Thread(() -> {
            String report = BugReport.collect(this, p);
            runOnUiThread(() -> {
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("TapMirror", report));
                Toast.makeText(this, R.string.report_copied, Toast.LENGTH_LONG).show();
            });
        }).start());
        findViewById(R.id.btnIssue).setOnClickListener(v -> open(REPO + "/issues/new/choose"));
        findViewById(R.id.btnUpdate).setOnClickListener(v -> update());
        findViewById(R.id.btnWhatsNew).setOnClickListener(v -> open(REPO + "/releases/tag/" + updateTag));
        findViewById(R.id.btnFind).setOnClickListener(v -> findPcs(p.pcIp()));
        findViewById(R.id.btnAddress).setOnClickListener(v -> askAddress());
        findViewById(R.id.btnRoot).setOnClickListener(v -> checkRoot());
        findViewById(R.id.btnCopy).setOnClickListener(v -> {
            getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("adb", grantCommand()));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btnDev).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS));
            }
        });
        findViewById(R.id.btnTile).setOnClickListener(v -> addTile());
        findViewById(R.id.btnCheckUpdates).setOnClickListener(v -> checkUpdateManual());
        findViewById(R.id.btnNotif).setOnClickListener(v -> {
            if (notificationsAllowed()) openNotificationSettings();
            else askNotifications();
        });
        findViewById(R.id.btnPair).setOnClickListener(v -> startPair());
        findViewById(R.id.btnUnpair).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.unpair)
                .setMessage(getString(R.string.unpair_q, remote.name()))
                .setPositiveButton(R.string.unpair, (d, w) -> {
                    remote.forget();
                    refreshSetup();
                    checkLink();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        ((TextView) findViewById(R.id.tvCommand)).setText(grantCommand());

        spinner(R.id.spMode, R.array.mode_entries, R.array.mode_values, "mode", p.mode());
        spinner(R.id.spLink, R.array.link_entries, R.array.link_values, "link", p.link());
        spinner(R.id.spSize, R.array.size_entries, R.array.size_values, "max_size", p.maxSize());
        spinner(R.id.spBitrate, R.array.bitrate_entries, R.array.bitrate_values, "bitrate", p.bitrate());
        spinner(R.id.spFps, R.array.fps_entries, R.array.fps_values, "max_fps", p.maxFps());
        spinner(R.id.spCodec, R.array.codec_entries, R.array.codec_values, "codec", p.codec());
        spinner(R.id.spAfter, R.array.after_entries, R.array.after_values, "after", p.after());
        spinner(R.id.spSeek, R.array.seek_entries, R.array.seek_values, "seek_step", String.valueOf(p.seekStep()));
        spinner(R.id.spScrRes, R.array.scr_res_entries, R.array.scr_res_values, "scr_res", p.sp.getString("scr_res", "0"));
        spinner(R.id.spScrFps, R.array.scr_fps_values, R.array.scr_fps_values, "scr_fps", String.valueOf(p.screenFps()));
        spinner(R.id.spSpeed, R.array.speed_entries, R.array.speed_values, "pad_speed", p.speed());
        Switch swVideo = findViewById(R.id.swVideo);
        Switch swAudio = findViewById(R.id.swAudio);
        swVideo.setChecked(p.video());
        swAudio.setChecked(p.audio());
        swVideo.setOnCheckedChangeListener((b, on) -> {
            if (!on && !swAudio.isChecked()) {
                swAudio.setChecked(true);
                p.put("audio", true);
            }
            p.put("video", on);
        });
        swAudio.setOnCheckedChangeListener((b, on) -> {
            if (!on && !swVideo.isChecked()) {
                swVideo.setChecked(true);
                p.put("video", true);
            }
            p.put("audio", on);
        });
        toggle(R.id.swScreenOff, "screen_off", p.screenOff());
        toggle(R.id.swNatural, "natural_scroll", p.naturalScroll());
        toggle(R.id.swHaptics, "haptics", p.haptics());
        toggle(R.id.swNavSwipe, "nav_swipe", p.navSwipe());

        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            ((TextView) findViewById(R.id.tvVersion)).setText("TapMirror " + v);
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        wakeSettings = new WakeSettings(this, findViewById(R.id.pageSettings));
        control = new ControlPage(this, findViewById(R.id.pageControl));
        // the keyboard open: hide the tabs to leave room for the touchpad above it
        View rootView = findViewById(R.id.root);
        rootView.setOnApplyWindowInsetsListener((v, insets) -> {
            boolean ime = insets.isVisible(android.view.WindowInsets.Type.ime());
            View bar = findViewById(R.id.tabBar);
            int want = ime ? View.GONE : View.VISIBLE;
            if (bar.getVisibility() != want) bar.setVisibility(want);
            control.onImeChanged(ime);
            return v.onApplyWindowInsets(insets);
        });
        media = new MediaPage(this, findViewById(R.id.pageMedia));
        for (int i = 0; i < TAB_IDS.length; i++) {
            int index = i;
            findViewById(TAB_IDS[i]).setOnClickListener(v -> selectTab(index));
        }
        int start = p.sp.getInt("tab", TAB_MIRROR);
        selectTab(start >= 0 && start < TAB_IDS.length ? start : TAB_MIRROR);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        remote.routeChanged = () -> {
            if (resumed) setLink(link);
        };
        checkUpdate();
        refreshSetup();
        handler.post(poll);
        handler.postDelayed(recheck, 8000);
        checkLink();
        if (tab == TAB_MEDIA) media.show();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        remote.routeChanged = null;
        control.onHidden();
        handler.removeCallbacks(poll);
        handler.removeCallbacks(recheck);
        media.hide();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        refreshSetup();
    }

    // ---------- tabs ----------

    private void selectTab(int t) {
        tab = t;
        p.sp.edit().putInt("tab", t).apply();
        for (int i = 0; i < TAB_IDS.length; i++) {
            boolean on = i == t;
            findViewById(PAGE_IDS[i]).setVisibility(on ? View.VISIBLE : View.GONE);
            ViewGroup tabView = findViewById(TAB_IDS[i]);
            // iOS 27: the chosen tab sits in a grey capsule, blue; the others are black
            int color = getColor(on ? R.color.accent : R.color.text);
            ((ImageView) tabView.getChildAt(0)).setImageTintList(ColorStateList.valueOf(color));
            ((TextView) tabView.getChildAt(1)).setTextColor(color);
            tabView.setBackgroundResource(on ? R.drawable.tab_sel : 0);
            tabView.setSelected(on);
        }
        if (t == TAB_MEDIA && resumed) media.show();
        else media.hide();
        if (t == TAB_CONTROL) control.render();
        else control.onHidden();
        handler.removeCallbacks(poll);
        if (t == TAB_MIRROR && resumed) handler.post(poll);
        if (t == TAB_SETTINGS) refreshSetup();
        if ((t == TAB_CONTROL || t == TAB_MEDIA) && link != LINK_ONLINE && !linkChecking) checkLink();
    }

    // ---------- link to the PC ----------

    /** The app is in front (not paused): the screen picture may run. */
    boolean isResumedNow() {
        return resumed;
    }

    int linkState() {
        return link;
    }

    /** Works out what the PC and Media tabs can show, asking the PC if needed. */
    void checkLink() {
        checkLink(false);
    }

    /** {@code quiet}: the screen stays as it is until there is a result, so nothing moves under the finger. */
    private void checkLink(boolean quiet) {
        if (p.pcId() == null) {
            setLink(LINK_NO_PC);
            return;
        }
        if (!remote.paired()) {
            if (!p.pcCtl() && !ctlRefreshed) {
                // saved by an older version, or the PC was updated since: look again, quietly
                ctlRefreshed = true;
                refreshPcQuietly();
                return;
            }
            setLink(p.pcCtl() ? LINK_NOT_PAIRED : LINK_OLD_PC);
            return;
        }
        if (!quiet) remote.retryRouter();
        if (linkChecking) return;
        linkChecking = true;
        if (link != LINK_ONLINE && !quiet) setLink(LINK_CHECKING);
        new Thread(() -> {
            Net.Msg r = null;
            try {
                r = remote.connect();
            } catch (Exception ignored) {
            }
            boolean ok = r != null;
            runOnUiThread(() -> {
                linkChecking = false;
                if (!remote.paired()) {
                    // the PC forgot us (removed in its tray menu)
                    Toast.makeText(this, getString(R.string.pair_lost, remote.name()), Toast.LENGTH_LONG).show();
                    setLink(LINK_NOT_PAIRED);
                    return;
                }
                failures = 0;
                setLink(ok ? LINK_ONLINE : LINK_OFFLINE);
            });
        }).start();
    }

    private void refreshPcQuietly() {
        setLink(LINK_CHECKING);
        new Thread(() -> {
            Network wifi = Net.wifi(this);
            if (wifi != null) {
                try (DatagramSocket s = Net.openSocket(wifi)) {
                    Net.Pc pc = p.ourPc(Net.discover(this, s, wifi, p.phoneId(), p.pcIp()));
                    if (pc != null) p.setPc(pc);
                } catch (Exception ignored) {
                }
            }
            runOnUiThread(this::checkLink);
        }).start();
    }

    /** A command got no answer. A few in a row: check whether the PC is still there. */
    void callFailed() {
        if (++failures >= 3 && link == LINK_ONLINE && !linkChecking) checkLink();
    }

    void callOk() {
        failures = 0;
    }

    void markOffline() {
        setLink(LINK_OFFLINE);
    }

    private void setLink(int s) {
        boolean changed = s != link;
        link = s;
        if (changed && s != LINK_ONLINE) control.onLinkLost();
        control.render();
        media.render();
        refreshPairCard();
        renderPc();
    }

    /** Settings → Your PC: its name, address and whether it answers. */
    private void renderPc() {
        TextView name = findViewById(R.id.tvPc), sub = findViewById(R.id.tvPcSub);
        ImageView dot = findViewById(R.id.ivPcDot);
        if (p.pcId() == null) {
            name.setText(R.string.find_none);
            sub.setText(R.string.pc_none_sub);
            dot.setVisibility(View.GONE);
            Button find = findViewById(R.id.btnFind);
            if (find.isEnabled()) find.setText(R.string.search);
            return;
        }
        int state, color;
        switch (link) {
            case LINK_ONLINE:
                state = remote.viaRouter() ? R.string.pc_state_router : R.string.pc_state_online;
                color = R.color.green;
                break;
            case LINK_CHECKING: state = R.string.pc_state_checking; color = R.color.orange; break;
            case LINK_NOT_PAIRED: state = R.string.pc_state_unpaired; color = R.color.text3; break;
            case LINK_OLD_PC: state = R.string.pc_state_old; color = R.color.text3; break;
            default: state = R.string.pc_state_offline; color = R.color.red;
        }
        name.setText(remote.name());
        String ip = p.pcIp();
        sub.setText(ip != null ? ip + "  ·  " + getString(state) : getString(state));
        dot.setVisibility(View.VISIBLE);
        dot.setImageTintList(ColorStateList.valueOf(getColor(color)));
        Button find = findViewById(R.id.btnFind);
        if (find.isEnabled()) find.setText(R.string.search_other); // not while it searches
    }

    void renderStatusLine(TextView tv, ImageView dot) {
        String name = remote.name();
        int color = R.color.text3;
        String text;
        switch (link) {
            case LINK_ONLINE:
                text = getString(remote.viaRouter() ? R.string.link_online_router : R.string.link_online, name);
                color = R.color.green;
                break;
            case LINK_CHECKING: text = getString(R.string.link_checking, name); color = R.color.orange; break;
            case LINK_OFFLINE: text = getString(R.string.link_offline, name); color = R.color.red; break;
            case LINK_NOT_PAIRED: text = getString(R.string.link_not_paired, name); break;
            case LINK_OLD_PC: text = getString(R.string.link_old, name); break;
            default: text = getString(R.string.link_no_pc);
        }
        tv.setText(text);
        dot.setImageTintList(ColorStateList.valueOf(getColor(color)));
    }

    void fillConnectCard(View card, int icon) {
        String name = remote.name();
        switch (link) {
            case LINK_NO_PC:
                Ui.connectCard(card, R.drawable.ic_computer, getString(R.string.conn_no_pc), getString(R.string.conn_no_pc_body),
                        getString(R.string.conn_open_settings), v -> selectTab(TAB_SETTINGS), false, null);
                break;
            case LINK_OLD_PC:
                Ui.connectCard(card, R.drawable.ic_computer, getString(R.string.conn_old, name), getString(R.string.conn_old_body),
                        getString(R.string.conn_check_again), v -> {
                            ctlRefreshed = false;
                            checkLink();
                        }, false, null);
                break;
            case LINK_NOT_PAIRED:
                Ui.connectCard(card, icon, getString(R.string.conn_pair, name), getString(R.string.conn_pair_body),
                        getString(R.string.pair), v -> startPair(), false, null);
                break;
            case LINK_CHECKING:
                Ui.connectCard(card, icon, getString(R.string.link_checking, name), getString(R.string.conn_checking_body),
                        null, null, false, null);
                break;
            default:
                // through the router we know more: off, or on without TapMirror answering
                String why = remote.routerError();
                String body = why != null ? why : getString(R.string.conn_offline_body);
                if (Waker.canWake(p)) {
                    // a PC that doesn't answer is most often asleep or off: waking it is the main action
                    Ui.connectCard(card, R.drawable.ic_wifi_off, getString(R.string.conn_offline, name), body,
                            getString(R.string.ctl_wake), v -> wake(), true, v -> checkLink());
                    ((android.widget.Button) card.findViewById(R.id.btnConnWake)).setText(R.string.conn_retry);
                } else {
                    Ui.connectCard(card, R.drawable.ic_wifi_off, getString(R.string.conn_offline, name), body,
                            getString(R.string.conn_retry), v -> checkLink(), false, null);
                }
        }
    }

    /** Wake-on-LAN: on this network, and through the router if set up. */
    void wake() {
        Toast.makeText(this, R.string.wake_sending, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            Waker.Result r = Waker.wake(this);
            runOnUiThread(() -> {
                Toast.makeText(this, Waker.message(this, r, remote.name()), Toast.LENGTH_LONG).show();
                if (Waker.sent(r)) {
                    // a PC needs a while to wake up and join the network
                    handler.postDelayed(this::checkLink, 6000);
                    handler.postDelayed(this::checkLink, 15000);
                    handler.postDelayed(this::checkLink, 30000);
                }
            });
        }).start();
    }

    // ---------- pairing ----------

    private void startPair() {
        if (p.pcId() == null) {
            selectTab(TAB_SETTINGS);
            Toast.makeText(this, R.string.conn_no_pc_body, Toast.LENGTH_LONG).show();
            return;
        }
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.pair_dialog_title, remote.name()))
                .setMessage(getString(R.string.pair_waiting, remote.name()))
                .setNegativeButton(android.R.string.cancel, (x, w) -> remote.cancelPair())
                .setPositiveButton(R.string.pair_match, null)
                .setCancelable(false)
                .show();
        Button match = d.getButton(AlertDialog.BUTTON_POSITIVE);
        match.setVisibility(View.GONE); // until there is a code to compare
        match.setOnClickListener(x -> {
            match.setEnabled(false);
            remote.confirmPair();
        });
        remote.pair(new Remote.PairListener() {
            @Override
            public void code(String code) {
                if (!d.isShowing()) return;
                // the code big and bold, easy to compare from a distance
                String msg = getString(R.string.pair_code, remote.name(), code);
                android.text.SpannableString sp = new android.text.SpannableString(msg);
                int at = msg.lastIndexOf(code);
                if (at >= 0) {
                    sp.setSpan(new android.text.style.RelativeSizeSpan(2.2f), at, at + code.length(), 0);
                    sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at, at + code.length(), 0);
                    sp.setSpan(new android.text.style.ForegroundColorSpan(getColor(R.color.accent)), at, at + code.length(), 0);
                }
                d.setMessage(sp);
                match.setVisibility(View.VISIBLE);
            }

            @Override
            public void done(boolean ok, String error) {
                if (d.isShowing()) d.dismiss();
                if (ok) {
                    Toast.makeText(MainActivity.this, getString(R.string.pair_ok, remote.name()), Toast.LENGTH_LONG).show();
                } else if (error != null && !isFinishing()) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle(R.string.pair_failed)
                            .setMessage(error)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                }
                refreshSetup();
                checkLink();
            }
        });
    }

    private void refreshPairCard() {
        TextView tv = findViewById(R.id.tvPair);
        boolean paired = remote.paired();
        String name = remote.name();
        // like an iOS row: plain text, a green checkmark when done
        if (p.pcId() == null) {
            tv.setText(R.string.find_none);
            tv.setTextColor(getColor(R.color.text2));
        } else {
            tv.setText(paired ? getString(R.string.pair_status_ok, name) : getString(R.string.pair_status_no, name));
            tv.setTextColor(getColor(R.color.text));
        }
        findViewById(R.id.ivPairOk).setVisibility(paired ? View.VISIBLE : View.GONE);
        ((Button) findViewById(R.id.btnPair)).setText(paired ? R.string.pair_again : R.string.pair);
        findViewById(R.id.btnPair).setEnabled(p.pcId() != null);
        findViewById(R.id.btnUnpair).setVisibility(paired ? View.VISIBLE : View.GONE);
    }

    // ---------- mirroring ----------

    private void renderSession() {
        TextView status = findViewById(R.id.tvStatus);
        TextView sub = findViewById(R.id.tvMirrorPc);
        Button btn = findViewById(R.id.btnToggle);
        String d = MirrorService.detail;
        String pc = p.pcName();
        String subText = pc != null ? getString(R.string.mirror_to, pc) : getString(R.string.find_none);
        boolean active = false;
        switch (MirrorService.state) {
            case MirrorService.SEARCHING:
                status.setText(R.string.st_searching);
                active = true;
                break;
            case MirrorService.CONNECTING:
                status.setText(getString(R.string.st_connecting, d));
                active = true;
                break;
            case MirrorService.APPROVAL:
                status.setText(getString(R.string.st_approval, d));
                subText = getString(R.string.st_approval_text);
                active = true;
                break;
            case MirrorService.MIRRORING:
                status.setText(getString(MirrorService.cable ? R.string.st_mirroring_cable : R.string.st_mirroring, d));
                subText = !MirrorService.notCable.isEmpty() ? getString(R.string.st_not_cable, MirrorService.notCable)
                        : p.video() ? getString(R.string.st_mirroring_sub) : getString(R.string.notif_no_video);
                active = true;
                break;
            default:
                status.setText(R.string.st_idle);
                if (!d.isEmpty()) subText = getString(R.string.st_last_error, d);
        }
        sub.setText(subText);
        btn.setText(active ? R.string.stop : R.string.start);
        btn.setBackgroundResource(active ? R.drawable.btn_danger : R.drawable.btn_primary);
        btn.setTextColor(getColor(active ? R.color.red : R.color.on_accent));
        ((ImageView) findViewById(R.id.ivMirror)).setImageTintList(ColorStateList.valueOf(
                getColor(MirrorService.state == MirrorService.MIRRORING ? R.color.green : R.color.accent)));
    }

    private void refreshSetup() {
        renderPc();

        int root = p.sp.getInt("root", -1);
        mark(R.id.tvRoot, root == 1, getString(root == 1 ? R.string.access_root_ok
                : root == 0 ? R.string.access_root_no : R.string.access_root_unknown));
        boolean wss = DebugSwitch.hasSecureSettings(this);
        mark(R.id.tvWss, wss, getString(wss ? R.string.access_wss_ok : R.string.access_wss_no));

        // no status for Developer options: Android reports them as off to apps either way

        boolean tile = p.sp.getBoolean("tile_added", false);
        mark(R.id.tvTile, tile, getString(tile ? R.string.tile_added : R.string.tile_not_added));
        findViewById(R.id.btnTile).setVisibility(Build.VERSION.SDK_INT >= 33 ? View.VISIBLE : View.GONE);

        // both are fine: with notifications off, the tile alone shows the state
        boolean notif = notificationsAllowed();
        mark(R.id.tvNotif, true, getString(notif ? R.string.notif_on : R.string.notif_tile_only));
        ((Button) findViewById(R.id.btnNotif)).setText(notif ? R.string.notif_turn_off : R.string.notif_turn_on);
        refreshPairCard();
        control.applySettings();
        if (wakeSettings != null) wakeSettings.render(); // the PC may have reported its MAC since
    }

    private void mark(int id, boolean ok, String text) {
        TextView t = findViewById(id);
        t.setText(getString(ok ? R.string.ok : R.string.todo) + "  " + text);
        t.setTextColor(getColor(ok ? R.color.ok : R.color.todo));
    }

    private String grantCommand() {
        return "adb shell pm grant " + getPackageName() + " android.permission.WRITE_SECURE_SETTINGS";
    }

    /** For networks where searching can't work (some VPNs): the PC shows its address in the tray menu. */
    private void askAddress() {
        EditText input = new EditText(this);
        input.setHint("192.168.1.10");
        input.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        if (p.pcIp() != null) input.setText(p.pcIp());
        // the dialog gives a custom view no side margins of its own
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        int pad = (int) (22 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, 0, pad, 0);
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle(R.string.address_title)
                .setMessage(R.string.address_body)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String ip = input.getText().toString().trim();
                    if (ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) findPcs(ip);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private String updateTag;

    /** Shows the update card if GitHub has a newer release (asks GitHub at most once an hour). */
    private void checkUpdate() {
        new Thread(() -> {
            String tag;
            try {
                tag = Updater.newerTag(this, p);
            } catch (Exception e) {
                return; // offline or GitHub unreachable: try next time
            }
            runOnUiThread(() -> {
                updateTag = tag;
                findViewById(R.id.cardUpdate).setVisibility(tag != null ? View.VISIBLE : View.GONE);
                if (tag != null) {
                    ((TextView) findViewById(R.id.tvUpdate)).setText(getString(R.string.update_available,
                            Updater.version(tag), Updater.currentVersion(this)));
                }
            });
        }).start();
    }

    private void checkUpdateManual() {
        Button btn = findViewById(R.id.btnCheckUpdates);
        btn.setEnabled(false);
        Toast.makeText(this, R.string.checking_updates, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String tag = null;
            boolean err = false;
            try {
                tag = Updater.newerTag(this, p, true);
            } catch (Exception e) {
                err = true;
            }
            final String finalTag = tag;
            final boolean finalErr = err;
            runOnUiThread(() -> {
                btn.setEnabled(true);
                if (finalErr) {
                    Toast.makeText(this, R.string.check_updates_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                updateTag = finalTag;
                findViewById(R.id.cardUpdate).setVisibility(finalTag != null ? View.VISIBLE : View.GONE);
                if (finalTag != null) {
                    ((TextView) findViewById(R.id.tvUpdate)).setText(getString(R.string.update_available,
                            Updater.version(finalTag), Updater.currentVersion(this)));
                    selectTab(TAB_MIRROR);
                } else {
                    Toast.makeText(this, getString(R.string.update_latest, Updater.currentVersion(this)),
                            Toast.LENGTH_SHORT).show();
                }
            });
        }).start();
    }

    private void update() {
        if (updateTag == null) return;
        if (MirrorService.state != MirrorService.IDLE) {
            Toast.makeText(this, R.string.update_stop_first, Toast.LENGTH_LONG).show();
            return;
        }
        if (!getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, R.string.update_allow, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        Button btn = findViewById(R.id.btnUpdate);
        btn.setEnabled(false);
        String tag = updateTag;
        new Thread(() -> {
            try {
                Updater.install(this, tag, pct -> runOnUiThread(() -> btn.setText(getString(R.string.update_downloading, pct))));
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.update_failed, msg), Toast.LENGTH_LONG).show());
            }
            runOnUiThread(() -> {
                btn.setEnabled(true);
                btn.setText(R.string.update);
            });
        }).start();
    }

    /** Searches the network; {@code knownIp} is asked first, directly (works through VPNs). */
    private void findPcs(String knownIp) {
        Button btn = findViewById(R.id.btnFind);
        btn.setText(R.string.find_searching);
        btn.setEnabled(false);
        new Thread(() -> {
            List<Net.Pc> pcs = null;
            String error = null;
            Network wifi = Net.wifi(this);
            if (wifi == null) {
                error = getString(R.string.err_no_wifi);
            } else {
                try (DatagramSocket s = Net.openSocket(wifi)) {
                    pcs = Net.discover(this, s, wifi, p.phoneId(), knownIp);
                } catch (Exception e) {
                    error = e.toString();
                }
            }
            List<Net.Pc> found = pcs;
            String err = error;
            runOnUiThread(() -> showPcs(found, err));
        }).start();
    }

    private void showPcs(List<Net.Pc> pcs, String error) {
        findViewById(R.id.btnFind).setEnabled(true);
        LinearLayout group = findViewById(R.id.pcGroup);
        group.removeAllViews();
        group.setVisibility(View.GONE);
        if (error != null) Toast.makeText(this, error, Toast.LENGTH_LONG).show();
        if (pcs == null || pcs.isEmpty()) {
            if (error == null) Toast.makeText(this, R.string.err_no_pc, Toast.LENGTH_LONG).show();
            refreshSetup();
            return;
        }
        Net.Pc chosen = pcs.get(0);
        Net.Pc ours = p.ourPc(pcs);
        if (ours != null) chosen = ours;
        p.setPc(chosen);
        remote.setBoot(chosen.boot);
        // one PC: it is simply chosen; several: a list with a checkmark, like iOS
        if (pcs.size() > 1) {
            for (Net.Pc pc : pcs) group.addView(pcRow(pc, pc == chosen));
            group.setVisibility(View.VISIBLE);
        }
        refreshSetup();
        checkLink();
    }

    private View pcRow(Net.Pc pc, boolean chosen) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(Ui.dp(this, 52));
        r.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        r.setBackgroundResource(Ui.pressable(this));
        TextView t = new TextView(this);
        t.setText(pc.name);
        t.setTextSize(17);
        t.setLetterSpacing(-0.01f);
        t.setTextColor(getColor(R.color.text));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView ip = new TextView(this);
        ip.setText(pc.addr.getAddress().getHostAddress());
        ip.setTextSize(17);
        ip.setTextColor(getColor(R.color.text2));
        LinearLayout.LayoutParams ipl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ipl.setMarginStart(Ui.dp(this, 12));
        r.addView(ip, ipl);
        ImageView check = new ImageView(this);
        check.setImageResource(R.drawable.ic_check);
        check.setImageTintList(ColorStateList.valueOf(getColor(R.color.accent)));
        check.setVisibility(chosen ? View.VISIBLE : View.INVISIBLE);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22));
        cl.setMarginStart(Ui.dp(this, 16));
        r.addView(check, cl);
        r.setOnClickListener(v -> {
            p.setPc(pc);
            remote.setBoot(pc.boot);
            LinearLayout group = findViewById(R.id.pcGroup);
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup row = (ViewGroup) group.getChildAt(i);
                row.getChildAt(2).setVisibility(row == v ? View.VISIBLE : View.INVISIBLE);
            }
            refreshSetup();
            checkLink();
        });
        return r;
    }

    private void checkRoot() {
        new Thread(() -> {
            DebugSwitch.checkRoot(p);
            runOnUiThread(this::refreshSetup);
        }).start();
    }

    private void addTile() {
        if (Build.VERSION.SDK_INT < 33) return;
        getSystemService(StatusBarManager.class).requestAddTileService(
                new ComponentName(this, MirrorTile.class), getString(R.string.tile_label),
                Icon.createWithResource(this, R.drawable.ic_tile), getMainExecutor(), result -> {
                    if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                            || result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                        p.put("tile_added", true);
                    }
                    refreshSetup();
                });
    }

    private boolean notificationsAllowed() {
        return getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    private void askNotifications() {
        // the system asks only while the user hasn't refused for good; otherwise use its settings page
        if (Build.VERSION.SDK_INT >= 33 && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                || !p.sp.getBoolean("notif_asked", false)) {
            p.put("notif_asked", true);
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else {
            openNotificationSettings();
        }
    }

    private void openNotificationSettings() {
        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    private void open(String url) {
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    }

    private void spinner(int id, int entries, int values, String key, String current) {
        Spinner s = findViewById(id);
        ArrayAdapter<CharSequence> a = ArrayAdapter.createFromResource(this, entries, R.layout.spinner_item);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        String[] vals = getResources().getStringArray(values);
        s.setSelection(Math.max(0, Arrays.asList(vals).indexOf(current)), false);
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long rowId) {
                p.put(key, vals[pos]);
                if (control != null) control.applySettings();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private void toggle(int id, String key, boolean current) {
        Switch sw = findViewById(id);
        sw.setChecked(current);
        sw.setOnCheckedChangeListener((b, on) -> {
            p.put(key, on);
            if (control != null) control.applySettings();
        });
    }
}
