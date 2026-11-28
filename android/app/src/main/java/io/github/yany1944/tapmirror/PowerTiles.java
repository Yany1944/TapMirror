package io.github.yany1944.tapmirror;

import android.app.AlertDialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick settings tiles to turn the PC on and off, as in limon's limcore-wol. */
final class PowerTiles {
    private PowerTiles() {}

    /** Shows a short result on the tile for a few seconds, then the tile's normal look again. */
    static void flash(TileService s, String subtitle, int state) {
        Tile t = s.getQsTile();
        if (t == null) return;
        t.setState(state);
        if (Build.VERSION.SDK_INT >= 29) t.setSubtitle(subtitle);
        t.updateTile();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            Tile now = s.getQsTile();
            if (now == null) return;
            now.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) now.setSubtitle(null);
            now.updateTile();
        }, 5000);
    }

    /** Wakes the PC: on this network, and through the router if set up (works from anywhere). */
    public static class Wake extends TileService {
        @Override
        public void onStartListening() {
            Tile t = getQsTile();
            if (t == null) return;
            t.setState(Waker.canWake(new Prefs(this)) ? Tile.STATE_INACTIVE : Tile.STATE_UNAVAILABLE);
            t.updateTile();
        }

        @Override
        public void onClick() {
            Prefs p = new Prefs(this);
            if (!Waker.canWake(p)) {
                flash(this, getString(R.string.tile_wake_no_mac), Tile.STATE_UNAVAILABLE);
                return;
            }
            flash(this, getString(R.string.wake_sending), Tile.STATE_ACTIVE);
            new Thread(() -> {
                Waker.Result r = Waker.wake(this);
                String sub = r.router ? getString(R.string.tile_wake_router)
                        : r.routerError != null ? getString(R.string.tile_wake_router_failed)
                        : r.local ? getString(R.string.tile_wake_sent) : getString(R.string.tile_failed_short);
                new Handler(Looper.getMainLooper()).post(() ->
                        flash(this, sub, Waker.sent(r) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE));
            }).start();
        }
    }

    /** Shuts the PC down through TapMirror, after a confirmation in the shade. */
    public static class Shutdown extends TileService {
        @Override
        public void onStartListening() {
            Tile t = getQsTile();
            if (t == null) return;
            t.setState(Remote.get(this).paired() ? Tile.STATE_INACTIVE : Tile.STATE_UNAVAILABLE);
            t.updateTile();
        }

        @Override
        public void onClick() {
            Remote r = Remote.get(this);
            if (!r.paired()) {
                flash(this, getString(R.string.ctl_not_paired), Tile.STATE_UNAVAILABLE);
                return;
            }
            AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(r.name())
                    .setMessage(R.string.power_shutdown_q)
                    .setPositiveButton(R.string.power_shutdown, (x, w) -> {
                        flash(this, getString(R.string.tile_sending), Tile.STATE_ACTIVE);
                        r.async((reply, err) -> flash(this, err == null ? getString(R.string.tile_off_sent)
                                : getString(R.string.tile_failed_short), err == null ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE),
                                "POWER", "a", "shutdown");
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .create();
            showDialog(d);
        }
    }
}
