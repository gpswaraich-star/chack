package app.chack;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** Invisible. Sends selected text, a shared text or picture, or the clipboard when started without text, then closes. */
public final class SendActivity extends Activity {
    private boolean fromClipboard;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        App app = App.get(this);
        if (app.engine == null) { startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); return; }
        Intent i = getIntent();
        List<Uri> images = shared(i);
        if (!images.isEmpty()) { app.sendImages(images, sent -> donePictures(sent, images.size())); return; }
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

    @SuppressWarnings("deprecation")
    private static List<Uri> shared(Intent i) {
        List<Uri> out = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            List<Uri> many = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) for (Uri u : many) if (u != null) out.add(u);
        } else {
            Uri one = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (one != null) out.add(one);
        }
        return out;
    }

    private void donePictures(int sent, int of) {
        if (of > 1 && sent > 0) {
            SyncService.start(this);
            Toast.makeText(this, sent + " of " + of + " pictures sent to your devices", Toast.LENGTH_SHORT).show();
            finish();
        } else done(sent > 0, "That couldn't be sent. Chack sends pictures and text.");
    }

    private void done(boolean sent, String problem) {
        if (sent) SyncService.start(this);
        Toast.makeText(this, sent ? "Sent to your devices" : problem, Toast.LENGTH_SHORT).show();
        finish();
    }
}
