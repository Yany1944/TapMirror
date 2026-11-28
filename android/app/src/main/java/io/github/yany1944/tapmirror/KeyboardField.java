package io.github.yany1944.tapmirror;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

/**
 * A text field whose typing goes to the PC: new text at the end is sent as text, removed text as
 * backspaces, Enter as Enter. {@link #clear} empties it without sending anything (when the phone
 * keyboard closes), so the next typing starts fresh.
 */
final class KeyboardField {
    private final EditText field;
    private final Remote r;
    private String typed = "";

    KeyboardField(EditText field, Remote r) {
        this.field = field;
        this.r = r;
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence t, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence t, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                sendDiff(e.toString());
            }
        });
        field.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_SEND || id == EditorInfo.IME_ACTION_DONE
                    || (e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.getAction() == KeyEvent.ACTION_DOWN)) {
                key("enter");
                clear();
                return true;
            }
            return false;
        });
        // backspace on an empty field still deletes on the PC
        field.setOnKeyListener((v, code, e) -> {
            if (code == KeyEvent.KEYCODE_DEL && e.getAction() == KeyEvent.ACTION_DOWN && field.length() == 0) {
                key("backspace");
                return true;
            }
            return false;
        });
    }

    private void key(String k) {
        r.ordered("KEY", "k", k, "mods", "");
    }

    private void sendDiff(String now) {
        int common = 0;
        int max = Math.min(now.length(), typed.length());
        while (common < max && now.charAt(common) == typed.charAt(common)) common++;
        int removed = typed.length() - common;
        String added = now.substring(common);
        typed = now;
        for (int i = 0; i < removed; i++) key("backspace");
        if (!added.isEmpty()) r.ordered("TEXT", "t", added);
    }

    /** Empties the field; what was typed stays on the PC. */
    void clear() {
        typed = "";
        field.getText().clear();
        typed = "";
    }
}
