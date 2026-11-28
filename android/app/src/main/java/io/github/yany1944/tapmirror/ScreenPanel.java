package io.github.yany1944.tapmirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The remote for screen mode: keyboard, left and right mouse buttons (held while pressed), the
 * cursor-only switch (touching moves the pointer, clicks come only from the buttons) and the
 * monitor to show. Used under the picture and in full screen.
 */
final class ScreenPanel {
    interface Host {
        void openKeyboard();

        /** The monitor changed: start the picture again. */
        void restart();
    }

    private final Activity a;
    private final Prefs p;
    private final TouchpadView pad;
    private final ImageButton move;
    private final TextView mon;
    private final boolean dark;
    private String[] labels = new String[0];
    private boolean[] mains = new boolean[0];

    ScreenPanel(Activity a, View root, Remote r, Prefs p, TouchpadView pad, boolean dark, Host host) {
        this.a = a;
        this.p = p;
        this.pad = pad;
        this.dark = dark;
        move = root.findViewById(R.id.panelMove);
        mon = root.findViewById(R.id.panelMon);
        root.findViewById(R.id.panelKb).setOnClickListener(v -> host.openKeyboard());
        Ui.holdButton(root.findViewById(R.id.panelLeft), r, "l", p);
        Ui.holdButton(root.findViewById(R.id.panelRight), r, "r", p);
        move.setOnClickListener(v -> {
            boolean on = !p.moveOnly();
            p.put("move_only", on);
            apply();
            Toast.makeText(a, on ? R.string.panel_move_on : R.string.panel_move_off, Toast.LENGTH_SHORT).show();
        });
        mon.setOnClickListener(v -> chooseMonitor(host));
        if (dark) {
            // over the picture in full screen: dark see-through buttons
            for (int id : new int[]{R.id.panelKb, R.id.panelLeft, R.id.panelRight, R.id.panelMove, R.id.panelMon}) {
                View b = root.findViewById(id);
                b.setBackgroundResource(R.drawable.btn_overlay_pill);
                if (b instanceof TextView) ((TextView) b).setTextColor(0xFFFFFFFF);
                if (b instanceof ImageButton) ((ImageButton) b).setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
            }
            mon.setCompoundDrawableTintList(ColorStateList.valueOf(0xFFFFFFFF));
        }
        mon.setText(String.valueOf(Math.max(1, p.screenMonitor() + 1)));
        mon.setVisibility(View.GONE); // shown once the PC says it has more than one monitor
        apply();
    }

    /** Cursor only on or off, on the touchpad and on the button. */
    void apply() {
        boolean on = p.moveOnly();
        pad.setMoveOnly(on);
        move.setBackgroundResource(on ? R.drawable.btn_primary : dark ? R.drawable.btn_overlay_pill : R.drawable.btn_chip);
        move.setImageTintList(ColorStateList.valueOf(on || dark ? 0xFFFFFFFF : a.getColor(R.color.text)));
    }

    /** The PC's monitors, from the picture's start. */
    void setMonitors(String[] labels, boolean[] main, int shown) {
        this.labels = labels;
        this.mains = main;
        mon.setVisibility(labels.length > 1 ? View.VISIBLE : View.GONE);
        mon.setText(String.valueOf(shown + 1));
    }

    private void chooseMonitor(Host host) {
        if (labels.length < 2) return;
        String[] items = new String[labels.length];
        for (int i = 0; i < labels.length; i++) {
            items[i] = a.getString(mains[i] ? R.string.mon_item_main : R.string.mon_item, i + 1, labels[i]);
        }
        new AlertDialog.Builder(a)
                .setTitle(R.string.mon_title)
                .setItems(items, (d, which) -> {
                    p.put("screen_mon", Integer.toString(which));
                    mon.setText(String.valueOf(which + 1));
                    host.restart();
                })
                .show();
    }
}
