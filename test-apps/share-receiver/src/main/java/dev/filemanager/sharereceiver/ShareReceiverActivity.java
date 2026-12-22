package dev.filemanager.sharereceiver;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;

public final class ShareReceiverActivity extends Activity {
    private static final String PROVIDER = "dev.filemanager.downloadprobe.recent";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            view.setPadding(bars.left + 16, bars.top + 16, bars.right + 16, bars.bottom);
            return insets;
        });
        setContentView(page);
        Intent intent = getIntent();
        try {
            List<Uri> files = Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())
                    ? intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class)
                    : Collections.singletonList(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class));
            if (files == null || files.isEmpty()) {
                throw new IOException("No shared files");
            }
            for (Uri uri : files) {
                add(page, read(uri));
            }
            add(page, "PASS: received " + files.size());
        } catch (IOException | SecurityException | NoSuchAlgorithmException error) {
            add(page, "FAIL: " + error);
        }
    }

    private String read(Uri uri) throws IOException, NoSuchAlgorithmException {
        if (uri == null || !"content".equals(uri.getScheme()) || (!PROVIDER.equals(uri.getAuthority()) && !"dev.filemanager.downloadprobe.qa.recent".equals(uri.getAuthority()))) {
            throw new IOException("Expected a granted document from the file-manager prototype");
        }
        String displayName;
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                throw new IOException("Missing file metadata");
            }
            displayName = cursor.getString(0);
        }

        int length = 0;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException("No readable stream");
            }
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) {
                length += read;
                if (length > 16384) {
                    throw new IOException("Expected a small QA fixture");
                }
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder hash = new StringBuilder();
        for (byte value : digest.digest()) {
            hash.append(Character.forDigit((value >> 4) & 15, 16));
            hash.append(Character.forDigit(value & 15, 16));
        }
        return "READ | " + displayName + " | " + length + " | " + hash;
    }

    private void add(LinearLayout page, String message) {
        TextView row = new TextView(this);
        row.setText(message);
        row.setTextSize(16);
        page.addView(row);
    }
}
