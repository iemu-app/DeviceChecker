// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowInsets;
import android.widget.TextView;

import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Hashes;
import app.iemu.idroid.devicechecker.util.Screens;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Receives what the person shares from iOS to "Android" → DeviceChecker. It
 * records each file's name, type, size and SHA-256, and the text's length and
 * SHA-256 (never the text itself), for the share check.
 */
public final class ShareReceiverActivity extends Activity {
    private TextView mText;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Screens.edgeToEdge(getWindow());
        setContentView(R.layout.activity_share);
        findViewById(R.id.root).setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            }
        });
        mText = findViewById(R.id.share_text);
        mText.setText(R.string.share_receiving);
        findViewById(R.id.open_app).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ShareReceiverActivity.this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            }
        });
        // Only a new share, not the same one again after a recreation.
        if (state == null) receive(getIntent());
    }

    private void receive(final Intent intent) {
        final List<Uri> uris = streams(intent);
        final CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        // The grants last as long as this activity; read everything now, off the main thread.
        new Thread(new Runnable() {
            @Override
            public void run() {
                final JSONObject receipt = new JSONObject();
                final StringBuilder shown = new StringBuilder();
                try {
                    receipt.put("at", System.currentTimeMillis());
                    receipt.put("action", String.valueOf(intent.getAction()));
                    receipt.put("type", String.valueOf(intent.getType()));
                    JSONArray files = new JSONArray();
                    for (Uri uri : uris) files.put(file(uri, shown));
                    receipt.put("files", files);
                    if (text != null && text.length() > 0) {
                        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
                        receipt.put("text", new JSONObject().put("length", text.length()).put("sha256", Hashes.sha256(bytes)));
                        shown.append(getString(R.string.share_received_text, text.length())).append('\n');
                    }
                    receipt.put("subject", intent.hasExtra(Intent.EXTRA_SUBJECT));
                } catch (JSONException e) {
                    shown.append(e.getMessage());
                }
                Session.get(ShareReceiverActivity.this).onShareReceived(receipt);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        mText.setText(shown.length() == 0 ? getString(R.string.share_received_none)
                                : getString(R.string.share_received) + "\n\n" + shown.toString().trim());
                    }
                });
            }
        }, "DeviceChecker share").start();
    }

    private JSONObject file(Uri uri, StringBuilder shown) throws JSONException {
        ContentResolver resolver = getContentResolver();
        JSONObject file = new JSONObject();
        String name = null;
        try (Cursor cursor = resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException ignored) {
            // The name is optional.
        }
        String mime = resolver.getType(uri);
        file.put("name", name == null ? uri.getLastPathSegment() : name);
        file.put("mime", mime == null ? JSONObject.NULL : mime);
        try {
            InputStream in = resolver.openInputStream(uri);
            if (in == null) throw new java.io.FileNotFoundException(uri.toString());
            Hashes.Digest digest = Hashes.sha256(in);
            file.put("size", digest.size);
            file.put("sha256", digest.sha256);
            shown.append(getString(R.string.share_received_file, file.optString("name"), String.valueOf(mime),
                    Fmt.bytes(digest.size), digest.sha256)).append("\n\n");
        } catch (Exception e) {
            file.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            shown.append(file.optString("name")).append(": ").append(e.getMessage()).append("\n\n");
        }
        return file;
    }

    /** Every stream of an ACTION_SEND or ACTION_SEND_MULTIPLE, from its clip data and its extras. */
    private static List<Uri> streams(Intent intent) {
        Set<Uri> uris = new LinkedHashSet<>();
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        }
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            List<Uri> extra = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class) : legacyStreams(intent);
            if (extra != null) uris.addAll(extra);
        } else {
            Uri extra = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class) : legacyStream(intent);
            if (extra != null) uris.add(extra);
        }
        return new ArrayList<>(uris);
    }

    @SuppressWarnings("deprecation")
    private static List<Uri> legacyStreams(Intent intent) {
        return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
    }

    @SuppressWarnings("deprecation")
    private static Uri legacyStream(Intent intent) {
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }
}
