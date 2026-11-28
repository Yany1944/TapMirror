package io.github.yany1944.tapmirror;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * One volume slider with a mute button and a percentage: the PC's overall volume or one app's.
 * While the finger is on it (and a moment after), answers from the PC don't move it back.
 */
final class VolumeRow {
    interface Sink {
        /** {@code last}: the finger lifted, so this value must arrive. */
        void set(String target, int percent, boolean last);

        void toggleMute(String target);
    }

    final String target;
    private final ImageButton mute;
    private final SeekBar bar;
    private final TextView pct;
    private boolean muted, dragging;
    private long until, sentAt;

    VolumeRow(String target, ImageButton mute, SeekBar bar, TextView pct, Sink sink) {
        this.target = target;
        this.mute = mute;
        this.bar = bar;
        this.pct = pct;
        bar.setMax(100);
        mute.setOnClickListener(v -> {
            until = SystemClock.elapsedRealtime() + 1500;
            muted = !muted;
            render(bar.getProgress());
            sink.toggleMute(target);
        });
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                until = SystemClock.elapsedRealtime() + 1500;
                muted = false;
                render(progress);
                // while dragging a few updates a second are enough
                long now = SystemClock.elapsedRealtime();
                if (now - sentAt > 80) {
                    sentAt = now;
                    sink.set(target, progress, false);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                until = SystemClock.elapsedRealtime() + 1500;
                sink.set(target, s.getProgress(), true);
            }
        });
    }

    /** A value from the PC; -1 means unknown. */
    void update(int percent, boolean isMuted) {
        boolean known = percent >= 0;
        bar.setEnabled(known);
        mute.setEnabled(known);
        if (!known) {
            pct.setText("");
            return;
        }
        if (dragging || SystemClock.elapsedRealtime() < until) return;
        muted = isMuted;
        bar.setProgress(percent);
        render(percent);
    }

    private void render(int v) {
        pct.setText(muted ? "" : v + "%");
        mute.setImageResource(muted || v == 0 ? R.drawable.ic_vol_mute : v < 50 ? R.drawable.ic_vol_down : R.drawable.ic_vol_up);
        bar.setAlpha(muted ? 0.4f : 1f);
    }

    /** Builds an app's row (name, then mute, slider, percentage) at the end of {@code into}. */
    static VolumeRow create(LinearLayout into, String target, String name, boolean playing, Sink sink) {
        Context c = into.getContext();
        TextView label = new TextView(c);
        label.setText(playing ? c.getString(R.string.media_vol_playing, name) : name);
        label.setTextSize(13);
        label.setTextColor(c.getColor(playing ? R.color.accent : R.color.text2));
        label.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(c, 10);
        into.addView(label, lp);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton mute = new ImageButton(c);
        mute.setBackgroundResource(R.drawable.btn_round);
        mute.setImageTintList(ColorStateList.valueOf(c.getColor(R.color.text)));
        mute.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        // same sizes as the overall volume row above, so the sliders line up
        int pad = Ui.dp(c, 9);
        mute.setPadding(pad, pad, pad, pad);
        mute.setContentDescription(c.getString(R.string.media_mute));
        row.addView(mute, new LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40)));
        SeekBar bar = new SeekBar(c);
        bar.setProgressTintList(ColorStateList.valueOf(c.getColor(R.color.accent)));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(c.getColor(R.color.text3)));
        bar.setThumbTintList(ColorStateList.valueOf(c.getColor(R.color.accent)));
        bar.setPadding(Ui.dp(c, 16), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 14));
        row.addView(bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView pct = new TextView(c);
        pct.setTextSize(14);
        pct.setTextColor(c.getColor(R.color.text2));
        pct.setGravity(Gravity.END);
        pct.setFontFeatureSettings("tnum");
        row.addView(pct, new LinearLayout.LayoutParams(Ui.dp(c, 44), ViewGroup.LayoutParams.WRAP_CONTENT));
        into.addView(row);
        return new VolumeRow(target, mute, bar, pct, sink);
    }
}
