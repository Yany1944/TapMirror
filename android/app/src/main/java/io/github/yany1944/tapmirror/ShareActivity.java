package io.github.yany1944.tapmirror;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * "Send to PC" in the share menu of other apps: a link opens in the PC's browser,
 * other text goes to the PC's clipboard. No window, only a toast.
 */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent in = getIntent();
        CharSequence text = in != null ? in.getCharSequenceExtra(Intent.EXTRA_TEXT) : null;
        finish();
        Context app = getApplicationContext();
        Remote r = Remote.get(app);
        if (text == null || text.toString().trim().isEmpty()) {
            Toast.makeText(app, R.string.share_nothing, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!r.paired()) {
            Toast.makeText(app, R.string.ctl_not_paired, Toast.LENGTH_LONG).show();
            startActivity(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        String s = text.toString().trim();
        String url = ControlPage.findUrl(s);
        // a shared link usually comes as the link alone or "Title https://..."
        boolean isLink = url != null && s.length() - url.length() < 200;
        if (s.length() > 12000) s = s.substring(0, 12000);
        Remote.Done done = (reply, err) -> Toast.makeText(app,
                err != null ? err : app.getString(isLink ? R.string.share_opened : R.string.share_copied, r.name()),
                Toast.LENGTH_SHORT).show();
        if (isLink) r.async(done, "URL", "u", url);
        else r.async(done, "CLIP", "t", s);
    }
}
