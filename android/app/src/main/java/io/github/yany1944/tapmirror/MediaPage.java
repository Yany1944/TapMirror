package io.github.yany1944.tapmirror;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The Media tab: what plays on the PC, with a seek bar and buttons. Asks the PC once a second
 * while the tab is open, nothing when it's closed.
 */
final class MediaPage {
    private final MainActivity a;
    private final View page;
    private final Remote r;
    private final Prefs p;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final TextView title, artist, app, pos, dur, backStep, fwdStep;
    private final SeekBar bar;
    private final ImageView art, artEmpty;
    private final ImageButton play;
    private final VolumeRow master;
    private final LinearLayout volApps;
    private final List<VolumeRow> appRows = new ArrayList<>();
    private String appKeys = "";
    private boolean expanded;
    private final VolumeRow.Sink volSink;

    private boolean visible, inFlight, seeking;
    private String st = "";
    private long basePos, baseAt, length;
    private boolean canSeek;
    private String artHash = "", artLoading;
    private long ignoreUntil; // after a button: don't let an older answer undo what we show

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!visible) return;
            ask();
            h.postDelayed(this, 1000);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!visible) return;
            renderTime();
            h.postDelayed(this, 250);
        }
    };

    MediaPage(MainActivity a, View page) {
        this.a = a;
        this.page = page;
        this.r = Remote.get(a);
        this.p = new Prefs(a);
        title = page.findViewById(R.id.tvTrack);
        artist = page.findViewById(R.id.tvArtist);
        app = page.findViewById(R.id.tvMediaApp);
        pos = page.findViewById(R.id.tvPos);
        dur = page.findViewById(R.id.tvDur);
        bar = page.findViewById(R.id.sbPos);
        art = page.findViewById(R.id.ivArt);
        artEmpty = page.findViewById(R.id.ivArtEmpty);
        play = page.findViewById(R.id.btnPlay);
        backStep = page.findViewById(R.id.tvBackStep);
        fwdStep = page.findViewById(R.id.tvFwdStep);
        page.findViewById(R.id.artBox).setClipToOutline(true);

        play.setOnClickListener(v -> {
            // show the new state at once; the PC confirms
            boolean wasPlaying = "playing".equals(st);
            if (wasPlaying) basePos = position();
            baseAt = SystemClock.elapsedRealtime();
            setPlaying(!wasPlaying);
            control("toggle", 0);
        });
        page.findViewById(R.id.btnNext).setOnClickListener(v -> control("next", 0));
        page.findViewById(R.id.btnPrev).setOnClickListener(v -> control("prev", 0));
        page.findViewById(R.id.btnBack).setOnClickListener(v -> jump(-1));
        page.findViewById(R.id.btnFwd).setOnClickListener(v -> jump(1));
        volSink = new VolumeRow.Sink() {
            @Override
            public void set(String target, int percent, boolean last) {
                String v = Integer.toString(percent);
                if (last) r.ordered("MCTL", "a", "setvol", "t", target, "v", v);
                else r.fire("MCTL", "a", "setvol", "t", target, "v", v);
            }

            @Override
            public void toggleMute(String target) {
                volume("togglemute", target);
            }
        };
        master = new VolumeRow("master", page.findViewById(R.id.btnMute), page.findViewById(R.id.sbVol),
                page.findViewById(R.id.tvVol), volSink);
        volApps = page.findViewById(R.id.volAppRows);
        // the list opens and closes smoothly: the card and the page below it follow its height
        for (int id : new int[]{R.id.volCard, R.id.volApps, R.id.volAppRows, R.id.mediaBody}) {
            android.animation.LayoutTransition lt = ((android.view.ViewGroup) page.findViewById(id)).getLayoutTransition();
            lt.enableTransitionType(android.animation.LayoutTransition.CHANGING);
            lt.setDuration(220);
        }
        expanded = p.sp.getBoolean("vol_expanded", false);
        page.findViewById(R.id.volApps).setVisibility(expanded ? View.VISIBLE : View.GONE);
        page.findViewById(R.id.ivVolExpand).setRotation(expanded ? 180 : 0);
        page.findViewById(R.id.volHeader).setOnClickListener(v -> {
            expanded = !expanded;
            p.put("vol_expanded", expanded);
            renderExpanded();
            if (expanded) ask(); // the list comes with the next answer; don't wait for the poll
        });

        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser && length > 0) pos.setText(time(length * progress / 1000));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                seeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                if (!canSeek || length <= 0) return;
                long to = length * s.getProgress() / 1000;
                basePos = to;
                baseAt = SystemClock.elapsedRealtime();
                control("seek", to);
            }
        });
    }

    void show() {
        visible = true;
        int step = p.seekStep();
        backStep.setText(String.valueOf(step));
        fwdStep.setText(String.valueOf(step));
        render();
        h.removeCallbacks(poll);
        h.removeCallbacks(tick);
        h.post(poll);
        h.post(tick);
    }

    void hide() {
        visible = false;
        h.removeCallbacks(poll);
        h.removeCallbacks(tick);
    }

    void render() {
        boolean on = a.linkState() == MainActivity.LINK_ONLINE;
        page.findViewById(R.id.mediaBody).setVisibility(on ? View.VISIBLE : View.GONE);
        View card = page.findViewById(R.id.mediaConnect);
        card.setVisibility(on ? View.GONE : View.VISIBLE);
        if (!on) {
            a.fillConnectCard(card, R.drawable.ic_music);
            app.setText(r.name());
        }
    }

    private void ask() {
        if (inFlight || a.linkState() != MainActivity.LINK_ONLINE) return;
        inFlight = true;
        long sent = SystemClock.elapsedRealtime();
        r.async((reply, err) -> {
            inFlight = false;
            if (err != null || reply == null) {
                a.callFailed();
                return;
            }
            a.callOk();
            if (sent < ignoreUntil) return;
            apply(reply);
        }, "MEDIA", "apps", expanded ? "1" : "0");
    }

    private void renderExpanded() {
        page.findViewById(R.id.volApps).setVisibility(expanded ? View.VISIBLE : View.GONE);
        page.findViewById(R.id.ivVolExpand).animate().rotation(expanded ? 180 : 0).setDuration(220)
                .setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)).start();
    }

    private void volume(String action, String target) {
        r.async((reply, err) -> {
            if (err != null) {
                android.widget.Toast.makeText(a, err, android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if ("MEDIA".equals(reply.type)) apply(reply);
        }, "MCTL", "a", action, "t", target, "apps", expanded ? "1" : "0");
    }

    /** Overall volume, and the app list while it is open. Rows are rebuilt only when the apps change. */
    private void applyVolumes(Net.Msg m) {
        master.update(intOf(m.get("mvol")), "1".equals(m.get("mmuted")));
        if (!expanded || m.get("vn").isEmpty()) return;
        int n = Math.max(0, intOf(m.get("vn")));
        StringBuilder keys = new StringBuilder(m.get("vplay")).append('|');
        for (int i = 0; i < n; i++) keys.append(m.get("v" + i + "k")).append('|');
        if (!keys.toString().equals(appKeys)) {
            appKeys = keys.toString();
            volApps.removeAllViews();
            appRows.clear();
            String playing = m.get("vplay");
            for (int i = 0; i < n; i++) {
                String k = m.get("v" + i + "k");
                appRows.add(VolumeRow.create(volApps, k, m.get("v" + i + "n"), k.equals(playing), volSink));
            }
            if (n == 0) {
                TextView none = new TextView(a);
                none.setText(R.string.media_vol_none);
                none.setTextColor(a.getColor(R.color.text3));
                none.setTextSize(13);
                none.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 4));
                volApps.addView(none);
            }
        }
        for (int i = 0; i < n && i < appRows.size(); i++) {
            appRows.get(i).update(intOf(m.get("v" + i + "v")), "1".equals(m.get("v" + i + "m")));
        }
    }

    private static int intOf(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void control(String action, long ms) {
        ignoreUntil = SystemClock.elapsedRealtime() + 50;
        r.async((reply, err) -> {
            if (err != null) {
                android.widget.Toast.makeText(a, err, android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if ("MEDIA".equals(reply.type)) apply(reply);
        }, "MCTL", "a", action, "ms", Long.toString(ms), "apps", expanded ? "1" : "0");
    }

    private void jump(int dir) {
        if (!canSeek) {
            android.widget.Toast.makeText(a, R.string.media_no_seek, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        long step = p.seekStep() * 1000L * dir;
        basePos = Math.max(0, Math.min(length, position() + step));
        baseAt = SystemClock.elapsedRealtime();
        renderTime();
        control("rel", step);
    }

    private void apply(Net.Msg m) {
        // volume works also when nothing plays
        applyVolumes(m);
        st = m.get("st");
        switch (st) {
            case "unsupported":
                showEmpty(a.getString(R.string.media_unsupported), a.getString(R.string.media_unsupported_body));
                return;
            case "none":
            case "":
                showEmpty(a.getString(R.string.media_none), a.getString(R.string.media_none_body));
                return;
        }
        title.setText(m.get("title").isEmpty() ? a.getString(R.string.media_untitled) : m.get("title"));
        artist.setText(m.get("artist"));
        String appName = m.get("app");
        app.setText(appName.isEmpty() ? r.name() : a.getString(R.string.media_on, appName, r.name()));
        setPlaying("playing".equals(st));
        canSeek = "1".equals(m.get("seek"));
        bar.setEnabled(canSeek);
        bar.setVisibility(View.VISIBLE);
        page.findViewById(R.id.btnNext).setAlpha("1".equals(m.get("next")) ? 1f : 0.35f);
        page.findViewById(R.id.btnPrev).setAlpha("1".equals(m.get("prev")) ? 1f : 0.35f);
        page.findViewById(R.id.btnBack).setAlpha(canSeek ? 1f : 0.35f);
        page.findViewById(R.id.btnFwd).setAlpha(canSeek ? 1f : 0.35f);
        try {
            length = Long.parseLong(m.get("dur"));
            if (!seeking) {
                basePos = Long.parseLong(m.get("pos"));
                baseAt = SystemClock.elapsedRealtime();
            }
        } catch (NumberFormatException e) {
            length = 0;
        }
        renderTime();
        String hash = m.get("art");
        if (hash.isEmpty()) {
            artHash = "";
            setArt(null);
        } else if (!hash.equals(artHash) && !hash.equals(artLoading)) {
            loadArt(hash);
        }
    }

    private void showEmpty(String t, String sub) {
        title.setText(t);
        artist.setText(sub);
        app.setText(r.name());
        setPlaying(false);
        canSeek = false;
        length = 0;
        bar.setEnabled(false);
        bar.setProgress(0);
        bar.setVisibility(View.INVISIBLE);
        pos.setText("");
        dur.setText("");
        artHash = "";
        setArt(null);
    }

    private void setPlaying(boolean playing) {
        st = playing ? "playing" : ("playing".equals(st) ? "paused" : st);
        play.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        play.setContentDescription(a.getString(playing ? R.string.media_pause : R.string.media_play));
    }

    private long position() {
        long p0 = basePos;
        if ("playing".equals(st)) p0 += SystemClock.elapsedRealtime() - baseAt;
        return length > 0 ? Math.min(p0, length) : p0;
    }

    private void renderTime() {
        if (length <= 0 || seeking) {
            if (length <= 0) {
                pos.setText("");
                dur.setText("");
            }
            return;
        }
        long now = position();
        pos.setText(time(now));
        dur.setText("-" + time(Math.max(0, length - now)));
        bar.setProgress((int) (now * 1000 / length));
    }

    private void loadArt(String hash) {
        artLoading = hash;
        r.async((reply, err) -> {
            artLoading = null;
            if (err != null || !"ART".equals(reply.type)) return;
            byte[] b = Crypto.unb64(reply.get("d"));
            Bitmap bmp = b == null || b.length == 0 ? null : BitmapFactory.decodeByteArray(b, 0, b.length);
            artHash = hash;
            setArt(bmp);
        }, "ART", "h", hash);
    }

    private void setArt(Bitmap b) {
        art.setImageBitmap(b);
        art.setVisibility(b == null ? View.GONE : View.VISIBLE);
        artEmpty.setVisibility(b == null ? View.VISIBLE : View.GONE);
    }

    static String time(long ms) {
        long s = ms / 1000;
        if (s >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
