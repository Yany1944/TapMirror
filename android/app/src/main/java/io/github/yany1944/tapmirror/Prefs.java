package io.github.yany1944.tapmirror;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/** All app settings in one place. */
final class Prefs {
    static final String MODE_AUTO = "auto";
    static final String MODE_ROOT = "root";
    static final String MODE_WIRELESS = "wireless";

    static final String AFTER_RESTORE = "restore";
    static final String AFTER_OFF = "off";

    final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("tapmirror", Context.MODE_PRIVATE);
    }

    /** Random id the PC uses to remember that this phone is allowed. */
    String phoneId() {
        String id = sp.getString("phone_id", null);
        if (id == null) {
            byte[] b = new byte[8];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            id = sb.toString();
            sp.edit().putString("phone_id", id).apply();
        }
        return id;
    }

    String mode() { return sp.getString("mode", MODE_AUTO); }
    String after() { return sp.getString("after", AFTER_RESTORE); }

    String pcId() { return sp.getString("pc_id", null); }
    String pcName() { return sp.getString("pc_name", null); }
    String pcIp() { return sp.getString("pc_ip", null); }
    String pcBoot() { return sp.getString("pc_boot", ""); }

    /**
     * Of the PCs found, the one this phone uses: the same id, or else the same address or name.
     * A PC gets a new id when its TapMirror settings are reset (reinstall, new Windows); matching
     * only the id would leave the phone stuck on a PC that no longer exists. Null if none fits.
     */
    Net.Pc ourPc(java.util.List<Net.Pc> found) {
        String id = pcId(), ip = pcIp(), name = pcName();
        if (id == null) return null;
        for (Net.Pc x : found) if (x.id.equals(id)) return x;
        for (Net.Pc x : found) if (x.addr.getAddress().getHostAddress().equals(ip)) return x;
        for (Net.Pc x : found) if (x.name.equals(name)) return x;
        return null;
    }

    /** The PC we use answered with a new id (see {@link #ourPc}): keep using it under that id. */
    void adoptPcId(String id) {
        if (id == null || id.isEmpty() || id.equals(pcId())) return;
        sp.edit().putString("pc_id", id).apply();
    }
    void setPc(Net.Pc pc) {
        String old = pcId();
        if (old != null && !old.equals(pc.id)
                && (pc.addr.getAddress().getHostAddress().equals(pcIp()) || pc.name.equals(pcName()))) {
            // the same PC under a new id: keep its pairing key (if the PC forgot this phone, it says so)
            String key = sp.getString("key_" + old, null);
            if (key != null) sp.edit().putString("key_" + pc.id, key).remove("key_" + old).apply();
        }
        SharedPreferences.Editor e = sp.edit().putString("pc_id", pc.id).putString("pc_name", pc.name)
                .putString("pc_ip", pc.addr.getAddress().getHostAddress())
                .putBoolean("pc_ctl", pc.ctl).putString("pc_boot", pc.boot);
        if (!pc.macs.isEmpty()) e.putString("pc_macs", pc.macs);
        else if (!pc.id.equals(pcId())) e.remove("pc_macs");
        e.apply();
    }
    /** Public ("white") IP or DDNS name of the home router, empty if not set. */
    String pubHost() { return sp.getString("pub_host", "").trim(); }
    /** UDP port forwarded on the router to the PC for Wake-on-LAN. */
    int pubWolPort() { return sp.getInt("pub_wol_port", 9); }
    /** UDP port forwarded on the router to the PC's TapMirror port (for turning it off). */
    int pubPcPort() { return sp.getInt("pub_pc_port", Net.PC_PORT); }
    boolean pubOn() { return !pubHost().isEmpty(); }

    /** The chosen PC runs TapMirror 0.2 or newer, which takes remote control commands. */
    boolean pcCtl() { return sp.getBoolean("pc_ctl", false); }

    // remote control
    int seekStep() { return Integer.parseInt(sp.getString("seek_step", "10")); }
    String speed() { return sp.getString("pad_speed", "1.0"); }
    boolean naturalScroll() { return sp.getBoolean("natural_scroll", true); }
    boolean haptics() { return sp.getBoolean("haptics", true); }
    /** Two fingers sideways: Back/Forward (on) or horizontal scrolling (off). */
    boolean navSwipe() { return sp.getBoolean("nav_swipe", true); }
    /** Screen mode: touching only moves the pointer, clicks come from the buttons. */
    boolean moveOnly() { return sp.getBoolean("move_only", false); }
    /** Picture width asked from the PC in screen mode; {@code auto} when the user left it to us. */
    int screenWidth(int auto) {
        int w = intPref("scr_res", 0);
        return w == 0 ? auto : w;
    }

    int screenFps() { return intPref("scr_fps", 30); }

    private int intPref(String key, int def) {
        try {
            return Integer.parseInt(sp.getString(key, String.valueOf(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Which PC monitor the screen mode shows, left to right from 0; -1 = the main one. */
    int screenMonitor() {
        try {
            return Integer.parseInt(sp.getString("screen_mon", "-1"));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // scrcpy options, sent to the PC with each request
    String maxSize() { return sp.getString("max_size", "0"); }
    String bitrate() { return sp.getString("bitrate", "8"); }
    String maxFps() { return sp.getString("max_fps", "0"); }
    String codec() { return sp.getString("codec", "h264"); }
    boolean video() { return sp.getBoolean("video", true); }
    boolean audio() { return sp.getBoolean("audio", true); }
    boolean screenOff() { return sp.getBoolean("screen_off", false); }
    boolean stayAwake() { return sp.getBoolean("stay_awake", true); }

    void put(String key, String value) { sp.edit().putString(key, value).apply(); }
    void put(String key, boolean value) { sp.edit().putBoolean(key, value).apply(); }
}
