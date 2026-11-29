package io.github.yany1944.tapmirror;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small view builders shared by the pages: tile grids, key chips, the connect card. */
final class Ui {
    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** A square-ish tile: icon in a tinted circle, label under it. */
    static View tile(Context c, int icon, String label, boolean danger, View.OnClickListener click) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setBackgroundResource(R.drawable.btn_tile);
        int pad = dp(c, 12);
        t.setPadding(pad, dp(c, 16), pad, dp(c, 14));
        t.setOnClickListener(click);
        t.setContentDescription(label);

        FrameLayout circle = new FrameLayout(c);
        circle.setBackgroundResource(danger ? R.drawable.bg_icon_circle_red : R.drawable.bg_icon_circle);
        ImageView iv = new ImageView(c);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(c.getColor(danger ? R.color.red : R.color.accent)));
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(c, 22), dp(c, 22), Gravity.CENTER);
        circle.addView(iv, ip);
        t.addView(circle, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));

        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(c.getColor(R.color.text));
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 8);
        t.addView(tv, lp);
        return t;
    }

    /** Puts views in rows of {@code columns}, same width, small gaps. */
    static void grid(LinearLayout into, View[] items, int columns) {
        Context c = into.getContext();
        into.removeAllViews();
        int gap = dp(c, 5);
        for (int i = 0; i < items.length; i += columns) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < columns; j++) {
                View v = i + j < items.length ? items[i + j] : new View(c);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
                lp.setMargins(j == 0 ? 0 : gap, 0, j == columns - 1 ? 0 : gap, 0);
                row.addView(v, lp);
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = gap * 2;
            into.addView(row, rp);
        }
    }

    static TextView chip(Context c, String label, View.OnClickListener click) {
        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(15);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextColor(c.getColor(R.color.text));
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(c, 52));
        t.setMinHeight(dp(c, 44));
        t.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        t.setBackgroundResource(R.drawable.btn_chip);
        t.setOnClickListener(click);
        return t;
    }

    /**
     * Makes a block fold up when its header is tapped, with the arrow turning. The state is kept in
     * {@code key}. {@code onToggle} hears each change (true = opened), so content can be fetched only
     * while someone can see it. Returns whether it starts open.
     */
    static boolean foldable(View header, View chevron, View content, Prefs p, String key,
                            java.util.function.Consumer<Boolean> onToggle) {
        boolean[] open = {p.sp.getBoolean(key, true)};
        content.setVisibility(open[0] ? View.VISIBLE : View.GONE);
        chevron.setRotation(open[0] ? 180 : 0);
        header.setOnClickListener(v -> {
            open[0] = !open[0];
            p.put(key, open[0]);
            content.setVisibility(open[0] ? View.VISIBLE : View.GONE);
            chevron.animate().rotation(open[0] ? 180 : 0).setDuration(220)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)).start();
            if (onToggle != null) onToggle.accept(open[0]);
        });
        return open[0];
    }

    /** Smooth size changes for a container whose children appear, disappear or grow. */
    static void animateSize(ViewGroup g) {
        android.animation.LayoutTransition lt = g.getLayoutTransition();
        if (lt == null) {
            lt = new android.animation.LayoutTransition();
            g.setLayoutTransition(lt);
        }
        lt.enableTransitionType(android.animation.LayoutTransition.CHANGING);
        lt.setDuration(220);
    }

    /**
     * The mouse button stays pressed on the PC while the finger is on this view: a tap clicks,
     * holding it and moving on the touchpad drags (select text, move windows).
     */
    static void holdButton(View v, Remote r, String b, Prefs p) {
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    view.setPressed(true);
                    r.fire("BTN", "b", b, "s", "down");
                    if (p.haptics()) view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    view.setPressed(false);
                    // twice: a lost "up" would leave the button held on the PC, an extra one does nothing
                    r.fire("BTN", "b", b, "s", "up");
                    r.fire("BTN", "b", b, "s", "up");
                    if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) view.performClick();
                    return true;
            }
            return false;
        });
        v.setOnClickListener(x -> { });
    }

    /** Fills the shared "connect" card of the PC and Media pages. */
    static void connectCard(View card, int icon, String title, String body, String action, View.OnClickListener onAction,
                            boolean wake, View.OnClickListener onWake) {
        ((ImageView) card.findViewById(R.id.ivConn)).setImageResource(icon);
        ((TextView) card.findViewById(R.id.tvConnTitle)).setText(title);
        ((TextView) card.findViewById(R.id.tvConnBody)).setText(body);
        Button b = card.findViewById(R.id.btnConn);
        b.setVisibility(action == null ? View.GONE : View.VISIBLE);
        b.setText(action);
        b.setOnClickListener(onAction);
        Button w = card.findViewById(R.id.btnConnWake);
        w.setVisibility(wake ? View.VISIBLE : View.GONE);
        w.setOnClickListener(onWake);
        card.findViewById(R.id.btnConnOff).setVisibility(View.GONE);
    }
}
