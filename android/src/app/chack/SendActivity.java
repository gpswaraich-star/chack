package app.chack;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/** Invisible. Sends selected text, a shared text or picture, or the clipboard when started without text, then closes. */
public final class SendActivity extends Activity {
    private boolean fromClipboard;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        App app = App.get(this);
        if (app.engine == null) { startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); return; }
        Intent i = getIntent();
        @SuppressWarnings("deprecation") Uri image = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (image != null) { app.sendImage(image, ok -> done(ok, "That picture couldn't be sent")); return; }
        CharSequence text = i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        if (text == null) text = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (text != null) done(app.engine.add(text.toString()), "That text is empty or too long to send");
        else fromClipboard = true;  // readable only once we have focus
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        if (!focus || !fromClipboard) return;
        fromClipboard = false;
        App.get(this).sendClipboard(true, ok -> done(ok, "Nothing to send. Hidden items like passwords are skipped."));
    }

    private void done(boolean sent, String problem) {
        if (sent) SyncService.start(this);
        Toast.makeText(this, sent ? "Sent to your devices" : problem, Toast.LENGTH_SHORT).show();
        finish();
    }
}
