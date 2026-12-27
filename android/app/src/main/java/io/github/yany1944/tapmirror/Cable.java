package io.github.yany1944.tapmirror;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

/** What Android says about the USB cable, in a broadcast that stays readable and needs no permission. */
final class Cable {
    private Cable() {}

    /** The cable goes to a computer (a charger doesn't count). */
    static boolean connected(Context c) {
        return extra(c, "connected");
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
