package io.github.yany1944.tapmirror;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.TextView;

/** The PC screen over the whole phone, in landscape. The picture runs only while this is open. */
public class ScreenActivity extends Activity {
    private ScreenClient client;
    private ScreenView view;
    private TouchpadView pad;
    private ScreenPanel panel;
    private android.widget.EditText field;
    private KeyboardField typer;
    private boolean imeOpen;
    private TextView state;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_screen);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = findViewById(R.id.screenView);
        state = findViewById(R.id.tvScreenState);
        Prefs p = new Prefs(this);
        // the finger works as a touchpad over the picture; a pinch zooms the picture
        pad = findViewById(R.id.screenPad);
        pad.setSink(PadSink.of(Remote.get(this)));
        pad.setPinch(view::zoomBy);
        ControlPage.applyPad(pad, p);
        findViewById(R.id.btnClose).setOnClickListener(v -> finish());

        field = findViewById(R.id.etType);
        typer = new KeyboardField(field, Remote.get(this));
        panel = new ScreenPanel(this, findViewById(R.id.screenPanel), Remote.get(this), p, pad, true, new ScreenPanel.Host() {
            @Override
            public void openKeyboard() {
                android.view.inputmethod.InputMethodManager imm = getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (field.getVisibility() == View.VISIBLE) {
                    imm.hideSoftInputFromWindow(field.getWindowToken(), 0);
                    return;
                }
                field.setVisibility(View.VISIBLE);
                field.requestFocus();
                imm.showSoftInput(field, 0);
            }

            @Override
            public void restart() {
                client.stop();
                startPicture();
            }
        });
        // full screen doesn't resize for the keyboard: lift the bar above it; empty the field when it closes
        View bar = findViewById(R.id.bottomBar);
        findViewById(android.R.id.content).setOnApplyWindowInsetsListener((v, insets) -> {
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            bar.setTranslationY(-ime);
            boolean open = insets.isVisible(WindowInsets.Type.ime());
            if (!open && imeOpen) {
                typer.clear();
                field.clearFocus();
                field.setVisibility(View.GONE);
            }
            imeOpen = open;
            return v.onApplyWindowInsets(insets);
        });
        client = new ScreenClient(this);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus) return;
        // edge to edge: no status or navigation bar; a swipe from the edge shows them for a moment
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        startPicture();
    }

    private void startPicture() {
        state.setText(R.string.scr_connecting);
        state.setVisibility(View.VISIBLE);
        ScreenClient.matchRefresh(this, new Prefs(this).screenFps());
        client.start(new Prefs(this).screenWidth(1600), new Prefs(this).screenFps(), new Prefs(this).screenMonitor(), new ScreenClient.Listener() {
            @Override
            public void monitors(String[] labels, boolean[] main, int shown) {
                panel.setMonitors(labels, main, shown);
            }

            @Override
            public void frame(Bitmap bmp, int sw, int sh, int cx, int cy) {
                state.setVisibility(View.GONE);
                view.setFrame(bmp, sw, sh, cx, cy);
            }

            @Override
            public void state(String error) {
                if (error == null) return;
                view.clear();
                state.setText(error);
                state.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        client.stop();
        pad.stop();
    }
}
