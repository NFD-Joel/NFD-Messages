package com.xaytag.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;
import java.io.InputStream;

/** Läuft in einem eigenen Prozess ohne Kotlin, deshalb Java. Liest das Bild wirklich, damit auch die Freigabe geprüft ist. */
public class CatchActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent i = getIntent();
        int files = i.getClipData() == null ? 0 : i.getClipData().getItemCount();
        String size;
        Uri uri = i.getParcelableExtra(Intent.EXTRA_STREAM);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            Bitmap b = BitmapFactory.decodeStream(in);
            size = b.getWidth() + "x" + b.getHeight();
        } catch (Exception e) { size = e.toString(); }
        TextView t = new TextView(this);
        t.setPadding(40, 300, 40, 40);
        t.setText("CAUGHT action=" + i.getAction() + " files=" + files + " text=" + i.getStringExtra(Intent.EXTRA_TEXT) + " picture=" + size);
        setContentView(t);
    }
}
