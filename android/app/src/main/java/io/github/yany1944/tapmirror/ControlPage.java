package io.github.yany1944.tapmirror;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.util.Patterns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** The PC tab: touchpad or the PC screen, keyboard, power, windows and quick apps. */
final class ControlPage {
    private final MainActivity a;
    private final View page;
    private final Remote r;
    private final Prefs p;
    private final TouchpadView pad;
    private final android.widget.EditText type;
    private final KeyboardField typer;
    private boolean imeVisible;
    private boolean appsLoaded, shown, winOpen, appsOpen;
    private final ScreenView screen;
    private final TouchpadView screenPad;
    private final ScreenPanel panel;
    private final TextView screenState;
    private final ScreenClient client;
    private String mode;

    // ---------- touchpad or screen ----------

    private void setMode(String m) {
        if (m.equals(mode)) return;
        mode = m;
        p.put("ctl_mode", m);
        showMode();
        if (m.equals("screen")) maybeStartScreen();
        else stopScreen();
    }

    private void showMode() {
        boolean scr = mode.equals("screen");
        page.findViewById(R.id.padBox).setVisibility(scr ? View.GONE : View.VISIBLE);
        page.findViewById(R.id.screenBox).setVisibility(scr ? View.VISIBLE : View.GONE);
        TextView pad = page.findViewById(R.id.segPad), sc = page.findViewById(R.id.segScreen);
        pad.setBackgroundResource(scr ? 0 : R.drawable.seg_on);
        sc.setBackgroundResource(scr ? R.drawable.seg_on : 0);
        pad.setTextColor(a.getColor(scr ? R.color.text2 : R.color.text));
        sc.setTextColor(a.getColor(scr ? R.color.text : R.color.text2));
    }

    /** The picture runs only while it can be seen: screen mode, this tab, the app in front, the PC there. */
    private void maybeStartScreen() {
        if (!mode.equals("screen") || client.running() || page.getVisibility() != View.VISIBLE
                || !a.isResumedNow() || a.linkState() != MainActivity.LINK_ONLINE) return;
        screenState.setText(R.string.scr_connecting);
        screenState.setVisibility(View.VISIBLE);
        ScreenClient.matchRefresh(a, p.screenFps());
        client.start(p.screenWidth(1280), p.screenFps(), p.screenMonitor(), new ScreenClient.Listener() {
            @Override
            public void monitors(String[] labels, boolean[] main, int shown) {
                panel.setMonitors(labels, main, shown);
            }

            @Override
            public void frame(android.graphics.Bitmap b, int sw, int sh, int cx, int cy) {
                screenState.setVisibility(View.GONE);
                View frame = page.findViewById(R.id.screenFrame);
                screen.setFrame(b, sw, sh, cx, cy);
                int want = screen.heightFor(frame.getWidth());
                if (want > 0 && frame.getLayoutParams().height != want) {
                    frame.getLayoutParams().height = want; // the PC screen's shape
                    frame.requestLayout();
                }
            }

            @Override
            public void state(String error) {
                if (error == null) return;
                ScreenClient.matchRefresh(a, 0);
                screen.clear();
                screenState.setText(error);
                screenState.setVisibility(View.VISIBLE);
            }
        });
    }

    private void stopScreen() {
        client.stop();
        ScreenClient.matchRefresh(a, 0);
    }

    // label, key, modifiers
    private static final String[][] KEYS = {
            {"Esc", "esc", ""}, {"Tab", "tab", ""}, {"Enter", "enter", ""}, {"⌫", "backspace", ""}, {"Del", "delete", ""},
            {"←", "left", ""}, {"↑", "up", ""}, {"↓", "down", ""}, {"→", "right", ""},
            {"Win", "win", ""}, {"Alt+Tab", "tab", "alt"}, {"Win+D", "d", "win"},
            {"Ctrl+C", "c", "ctrl"}, {"Ctrl+V", "v", "ctrl"}, {"Ctrl+Z", "z", "ctrl"}, {"Ctrl+A", "a", "ctrl"},
            {"Alt+F4", "f4", "alt"}, {"F5", "f5", ""}, {"F11", "f11", ""}, {"Home", "home", ""}, {"End", "end", ""},
            {"PrtSc", "prtsc", ""},
    };

    ControlPage(MainActivity a, View page) {
        this.a = a;
        this.page = page;
        this.r = Remote.get(a);
        this.p = new Prefs(a);

        pad = page.findViewById(R.id.touchpad);
        TouchpadView.Sink sink = PadSink.of(r);
        pad.setSink(sink);
        type = page.findViewById(R.id.etType);
        typer = new KeyboardField(type, r);
        page.findViewById(R.id.screenFrame).setClipToOutline(true); // the picture keeps the rounded corners
        screen = page.findViewById(R.id.screenView);
        // over the picture the finger works as a touchpad: the cursor moves from where it is
        screenPad = page.findViewById(R.id.screenPad);
        screenPad.setSink(sink);
        screenPad.setPinch(screen::zoomBy);
        panel = new ScreenPanel(a, page.findViewById(R.id.screenPanel), r, p, screenPad, false, new ScreenPanel.Host() {
            @Override
            public void openKeyboard() {
                // the keyboard field is on this page, just below
                type.requestFocus();
                a.getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(type, 0);
            }

            @Override
            public void restart() {
                stopScreen();
                maybeStartScreen();
            }
        });
        screenState = page.findViewById(R.id.tvScreenState);
        client = new ScreenClient(a);
        page.findViewById(R.id.segPad).setOnClickListener(v -> setMode("pad"));
        page.findViewById(R.id.segScreen).setOnClickListener(v -> setMode("screen"));
        page.findViewById(R.id.btnFullscreen).setOnClickListener(v -> {
            stopScreen(); // the fullscreen view runs its own picture
            a.startActivity(new android.content.Intent(a, ScreenActivity.class));
        });
        mode = p.sp.getString("ctl_mode", "pad");
        showMode();

        Ui.holdButton(page.findViewById(R.id.btnLeft), r, "l", p);
        Ui.holdButton(page.findViewById(R.id.btnRight), r, "r", p);
        page.findViewById(R.id.btnCtlRefresh).setOnClickListener(v -> {
            appsLoaded = false;
            a.checkLink();
        });


        LinearLayout keys = page.findViewById(R.id.keysRow);
        for (String[] k : KEYS) {
            TextView chip = Ui.chip(a, k[0], v -> key(k[1], k[2]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(Ui.dp(a, 8));
            keys.addView(chip, lp);
        }

        Ui.grid(page.findViewById(R.id.powerGrid), new View[]{
                // Wake-on-LAN, always here: harmless if the PC is on already, easy to find when it's off
                Ui.tile(a, R.drawable.ic_bolt, a.getString(R.string.power_wake), false, v -> a.wake()),
                Ui.tile(a, R.drawable.ic_lock, a.getString(R.string.power_lock), false, v -> power("lock", 0)),
                Ui.tile(a, R.drawable.ic_display, a.getString(R.string.power_display), false, v -> power("display", 0)),
                Ui.tile(a, R.drawable.ic_moon, a.getString(R.string.power_sleep), false, v -> power("sleep", R.string.power_sleep_q)),
                Ui.tile(a, R.drawable.ic_restart, a.getString(R.string.power_restart), true, v -> power("restart", R.string.power_restart_q)),
                Ui.tile(a, R.drawable.ic_power, a.getString(R.string.power_shutdown), true, v -> power("shutdown", R.string.power_shutdown_q)),
        }, 3);

        page.findViewById(R.id.btnWinRefresh).setOnClickListener(v -> {
            if (!winOpen) return;
            loadWindows();
        });
        Ui.animateSize(page.findViewById(R.id.ctlBody));
        Ui.animateSize(page.findViewById(R.id.winList));
        Ui.foldable(page.findViewById(R.id.powerHeader), page.findViewById(R.id.powerChevron),
                page.findViewById(R.id.powerGrid), p, "fold_power", null);
        // folded windows and apps aren't asked from the PC until they open
        winOpen = Ui.foldable(page.findViewById(R.id.winHeader), page.findViewById(R.id.winChevron),
                page.findViewById(R.id.winBox), p, "fold_windows", open -> {
                    winOpen = open;
                    if (open && a.linkState() == MainActivity.LINK_ONLINE) loadWindows();
                });
        appsOpen = Ui.foldable(page.findViewById(R.id.appsHeader), page.findViewById(R.id.appsChevron),
                page.findViewById(R.id.appsBox), p, "fold_apps", open -> {
                    appsOpen = open;
                    if (open && !appsLoaded && a.linkState() == MainActivity.LINK_ONLINE) loadApps();
                });
    }

    private int powerIndex = -1;

    /**
     * Power (turn on, shut down...) stays within reach when the PC doesn't answer, e.g. on another
     * network: the section moves under the connection card, and back into place when the PC is there.
     */
    private void movePower(boolean offline) {
        ViewGroup body = page.findViewById(R.id.ctlBody);
        ViewGroup off = page.findViewById(R.id.ctlPowerOffline);
        View header = page.findViewById(R.id.powerHeader), grid = page.findViewById(R.id.powerGrid);
        if (powerIndex < 0) powerIndex = body.indexOfChild(header);
        // an animated removal keeps the old parent until it ends, and then the view can't be added elsewhere
        android.animation.LayoutTransition anim = body.getLayoutTransition();
        body.setLayoutTransition(null);
        if (offline && header.getParent() == body) {
            body.removeView(header);
            body.removeView(grid);
            off.addView(header);
            off.addView(grid);
        } else if (!offline && header.getParent() == off) {
            off.removeView(header);
            off.removeView(grid);
            body.addView(header, powerIndex);
            body.addView(grid, powerIndex + 1);
        }
        body.setLayoutTransition(anim);
        off.setVisibility(offline ? View.VISIBLE : View.GONE);
    }

    /** The tab became visible, or the PC state changed. */
    void render() {
        applySettings();
        int st = a.linkState();
        boolean on = st == MainActivity.LINK_ONLINE;
        page.findViewById(R.id.ctlBody).setVisibility(on ? View.VISIBLE : View.GONE);
        View card = page.findViewById(R.id.ctlConnect);
        card.setVisibility(on ? View.GONE : View.VISIBLE);
        // an offline PC is looked for again every few seconds: Power stays during the check
        boolean checkingAgain = st == MainActivity.LINK_CHECKING && page.findViewById(R.id.ctlPowerOffline).getVisibility() == View.VISIBLE;
        movePower(st == MainActivity.LINK_OFFLINE || checkingAgain);
        a.renderStatusLine(page.findViewById(R.id.tvCtlStatus), page.findViewById(R.id.ivCtlDot));
        if (!on) a.fillConnectCard(card, R.drawable.ic_computer);
        if (on && appsOpen && !appsLoaded) loadApps();
        if (on && winOpen) loadWindows(); // once per visit, no polling
        if (on) maybeStartScreen();
        else stopScreen();
        if (on && !shown) {
            // the keyboard field must not take focus and scroll the page down when it appears
            shown = true;
            // the page itself is the ScrollView (the include's id replaces its own)
            page.post(() -> page.scrollTo(0, 0));
        }
        if (!on) shown = false;
    }

    /** Touchpad settings from Settings: speed (also for scrolling), natural scrolling, vibration, swipe back. */
    static void applyPad(TouchpadView t, Prefs p) {
        try {
            t.setSpeed(Float.parseFloat(p.speed()));
        } catch (NumberFormatException ignored) {
        }
        t.setNatural(p.naturalScroll());
        t.setHaptics(p.haptics());
        t.setNavSwipe(p.navSwipe());
    }

    void applySettings() {
        applyPad(pad, p);
        if (screenPad != null) applyPad(screenPad, p);
        if (panel != null) panel.apply();
    }

    /** The tab was left: nothing keeps running for it. */
    void onHidden() {
        pad.stop();
        if (screenPad != null) screenPad.stop();
        stopScreen();
        if (imeVisible) {
            a.getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(type.getWindowToken(), 0);
            type.clearFocus();
        }
    }

    void onLinkLost() {
        appsLoaded = false;
        stopScreen();
    }

    // ---------- keyboard ----------

    private void key(String k, String mods) {
        r.ordered("KEY", "k", k, "mods", mods);
    }

    /** The phone keyboard opened or closed: show the touchpad and click buttons above it, empty the field. */
    void onImeChanged(boolean visible) {
        if (visible == imeVisible) return; // insets come with every layout; act on changes only
        imeVisible = visible;
        if (visible && page.getVisibility() == View.VISIBLE) {
            View padBox = page.findViewById(R.id.clickRow); // buttons, then the touchpad under them
            page.post(() -> {
                android.graphics.Rect rect = new android.graphics.Rect();
                padBox.getDrawingRect(rect);
                ((android.view.ViewGroup) page).offsetDescendantRectToMyCoords(padBox, rect);
                ((android.widget.ScrollView) page).smoothScrollTo(0, Math.max(0, rect.top - Ui.dp(a, 8)));
            });
        }
        if (!visible) {
            typer.clear();
            type.clearFocus();
        }
    }

    // ---------- power ----------

    private void power(String action, int question) {
        Runnable go = () -> r.async((reply, err) -> {
            if (err != null) {
                Toast.makeText(a, err, Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(a, R.string.done, Toast.LENGTH_SHORT).show();
            if (action.equals("sleep") || action.equals("shutdown") || action.equals("restart")) a.markOffline();
        }, "POWER", "a", action);
        if (question == 0) {
            go.run();
            return;
        }
        new AlertDialog.Builder(a)
                .setTitle(r.name())
                .setMessage(question)
                .setPositiveButton(R.string.yes, (d, w) -> go.run())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** The first web link in the text, with https:// added if it has no scheme. */
    static String findUrl(String text) {
        java.util.regex.Matcher m = Patterns.WEB_URL.matcher(text);
        if (!m.find()) return null;
        String u = m.group();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            if (u.contains("://")) return null;
            u = "https://" + u;
        }
        return u;
    }

    // ---------- windows ----------

    private final java.util.Map<String, android.graphics.Bitmap> icons = new java.util.HashMap<>();
    private final java.util.Set<String> iconAsked = new java.util.HashSet<>();
    private boolean winLoading;

    /** The PC's windows, in Alt+Tab order. Asked when the tab opens, on refresh and after an action. */
    private void loadWindows() {
        if (winLoading) return;
        winLoading = true;
        r.async((reply, err) -> {
            winLoading = false;
            if (err != null || !"WINS".equals(reply.type)) return;
            LinearLayout list = page.findViewById(R.id.winList);
            list.removeAllViews();
            int n;
            try {
                n = Integer.parseInt(reply.get("n"));
            } catch (NumberFormatException e) {
                n = 0;
            }
            for (int i = 0; i < n; i++) {
                list.addView(windowRow(reply.get("w" + i + "h"), reply.get("w" + i + "t"), reply.get("w" + i + "a"),
                        reply.get("w" + i + "k"), reply.get("w" + i + "s")));
            }
            if (n == 0) {
                TextView none = new TextView(a);
                none.setText(R.string.win_none);
                none.setTextColor(a.getColor(R.color.text3));
                none.setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 14));
                list.addView(none);
            }
        }, "WINS");
    }

    private View windowRow(String handle, String title, String app, String key, String state) {
        boolean front = state.contains("f"), min = state.contains("m");
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(a, 60));
        row.setPadding(Ui.dp(a, 14), Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 8));
        android.util.TypedValue tv = new android.util.TypedValue();
        a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        row.setBackgroundResource(tv.resourceId);

        ImageView icon = new ImageView(a);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.dp(a, 32), Ui.dp(a, 32));
        ip.setMarginEnd(Ui.dp(a, 14));
        row.addView(icon, ip);
        setIcon(icon, key);

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(a.getColor(R.color.text));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(t);
        TextView sub = new TextView(a);
        String s = app.isEmpty() ? key : app;
        if (front) s = a.getString(R.string.win_active, s);
        else if (min) s = a.getString(R.string.win_minimized, s);
        sub.setText(s);
        sub.setTextSize(13);
        sub.setTextColor(a.getColor(front ? R.color.accent : R.color.text2));
        sub.setSingleLine(true);
        texts.addView(sub);
        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        android.widget.ImageButton more = new android.widget.ImageButton(a);
        more.setImageResource(R.drawable.ic_more);
        more.setImageTintList(ColorStateList.valueOf(a.getColor(R.color.text2)));
        a.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        more.setBackgroundResource(tv.resourceId);
        more.setContentDescription(a.getString(R.string.win_actions));
        int pad = Ui.dp(a, 10);
        more.setPadding(pad, pad, pad, pad);
        row.addView(more, new LinearLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 44)));

        // tap: bring it to the front (restored if minimized)
        row.setOnClickListener(v -> windowAction(handle, "focus", null));
        more.setOnClickListener(v -> {
            String name = app.isEmpty() ? title : app;
            String[] items = {a.getString(R.string.win_focus), a.getString(R.string.win_min),
                    a.getString(R.string.win_close), a.getString(R.string.win_kill)};
            new AlertDialog.Builder(a)
                    .setTitle(title)
                    .setItems(items, (d, which) -> {
                        switch (which) {
                            case 0: windowAction(handle, "focus", null); break;
                            case 1: windowAction(handle, "min", null); break;
                            case 2: windowAction(handle, "close", null); break;
                            case 3:
                                new AlertDialog.Builder(a)
                                        .setTitle(R.string.win_kill)
                                        .setMessage(a.getString(R.string.win_kill_q, name))
                                        .setPositiveButton(R.string.win_kill, (dd, w) -> windowAction(handle, "kill", null))
                                        .setNegativeButton(android.R.string.cancel, null)
                                        .show();
                                break;
                        }
                    })
                    .show();
        });
        return row;
    }

    private void windowAction(String handle, String action, Runnable after) {
        r.async((reply, err) -> {
            if (err != null) {
                Toast.makeText(a, a.getString(R.string.win_gone), Toast.LENGTH_SHORT).show();
            }
            // the window list changed: ask again once the PC has done it
            page.postDelayed(this::loadWindows, action.equals("kill") || action.equals("close") ? 700 : 250);
        }, "WIN", "h", handle, "a", action);
    }

    private void setIcon(ImageView iv, String key) {
        android.graphics.Bitmap b = icons.get(key);
        if (b != null) {
            iv.setImageBitmap(b);
            return;
        }
        iv.setImageResource(R.drawable.ic_computer);
        iv.setImageTintList(ColorStateList.valueOf(a.getColor(R.color.text3)));
        if (key.isEmpty() || !iconAsked.add(key)) return;
        // icons of a program don't change: once per app while the app runs
        r.async((reply, err) -> {
            if (err != null || !"ICON".equals(reply.type)) {
                iconAsked.remove(key);
                return;
            }
            byte[] png = Crypto.unb64(reply.get("d"));
            if (png == null || png.length == 0) return;
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) return;
            icons.put(key, bmp);
            iv.setImageTintList(null);
            iv.setImageBitmap(bmp);
        }, "ICON", "k", key);
    }

    // ---------- quick apps ----------

    private void loadApps() {
        appsLoaded = true;
        LinearLayout grid = page.findViewById(R.id.appsGrid);
        r.async((reply, err) -> {
            if (err != null || !"APPS".equals(reply.type)) {
                appsLoaded = false;
                return;
            }
            int n;
            try {
                n = Integer.parseInt(reply.get("n"));
            } catch (NumberFormatException e) {
                n = 0;
            }
            View[] tiles = new View[n];
            for (int i = 0; i < n; i++) {
                String name = reply.get("a" + i);
                int index = i;
                tiles[i] = Ui.tile(a, R.drawable.ic_launch, name, false, v -> r.async((rr, e) ->
                        Toast.makeText(a, e != null ? e : rr.type.equals("OK") ? a.getString(R.string.app_started, name)
                                : a.getString(R.string.app_failed, name), Toast.LENGTH_SHORT).show(),
                        "RUN", "i", Integer.toString(index), "name", name));
            }
            Ui.grid(grid, tiles, 3);
        }, "APPS");
    }

    static void tint(ImageView iv, int color) {
        iv.setImageTintList(ColorStateList.valueOf(color));
    }
}
