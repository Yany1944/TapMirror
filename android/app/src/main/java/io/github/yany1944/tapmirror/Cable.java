package io.github.yany1944.tapmirror;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

/** What Android says about the USB cable, in a broadcast that stays readable and needs no permission. */
final class Cable {
    private Cable() {}

    /** The cable goes to a computer (a charger doesn't count). */
    static boolean connected(Context c) {
        return extra(c, "connected");
    }

    /**
     * Same, but gives USB a moment to come back: when adb restarts (after a session over Wi-Fi with root)
     * the computer is gone for a second or two while the power stays.
     */
    static boolean settled(Context c) throws InterruptedException {
        for (int i = 0; i < 30 && !connected(c) && powered(c); i++) Thread.sleep(100);
        return connected(c);
    }

    private static boolean powered(Context c) {
        Intent i = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int from = i == null ? 0 : i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        return from == BatteryManager.BATTERY_PLUGGED_USB;
    }

    /** USB debugging is on. The setting itself can't be read by apps. */
    static boolean debugging(Context c) {
        return extra(c, "adb");
    }

    private static boolean extra(Context c, String name) {
        Intent i = c.registerReceiver(null, new IntentFilter("android.hardware.usb.action.USB_STATE"));
        return i != null && i.getBooleanExtra(name, false);
    }
}
