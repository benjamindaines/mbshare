package ph.dgsd.mbshare;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class ShareActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView resultView;
    private ProgressBar bar;
    private Button copyBtn;
    private Button openBtn;
    private Button closeBtn;
    private String clipboardText = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_share);
        setFinishOnTouchOutside(false);

        status = findViewById(R.id.status);
        resultView = findViewById(R.id.result);
        bar = findViewById(R.id.progress);
        copyBtn = findViewById(R.id.copy);
        openBtn = findViewById(R.id.open);
        closeBtn = findViewById(R.id.close);

        closeBtn.setOnClickListener(v -> finish());
        copyBtn.setOnClickListener(v -> { copyToClipboard(clipboardText); toast("Copied"); });
        openBtn.setOnClickListener(v -> openFirst());

        Prefs prefs = new Prefs(this);
        if (prefs.baseUrl().isEmpty()) {
            fail("No instance URL configured. Open the app to set one.");
            offerSettings();
            return;
        }

        List<Uri> uris = extractUris(getIntent());
        CharSequence text = getIntent().getCharSequenceExtra(Intent.EXTRA_TEXT);

        if (!uris.isEmpty()) {
            if (prefs.password().isEmpty()) {
                // A file upload without the configured password is rejected by
                // the instance; the condition is reported before any transfer.
                fail("No file upload password set. Open the app to configure it.");
                offerSettings();
                return;
            }
            startFileUploads(prefs, uris);
        } else if (text != null && text.length() > 0) {
            startTextUpload(prefs, text.toString());
        } else {
            fail("Nothing shareable was received.");
        }
    }

    private List<Uri> extractUris(Intent intent) {
        List<Uri> out = new ArrayList<>();
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = getParcelable(intent, Intent.EXTRA_STREAM);
            if (u != null) out.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = getParcelableList(intent, Intent.EXTRA_STREAM);
            if (list != null) {
                for (Uri u : list) {
                    if (u != null) out.add(u);
                }
            }
        }
        return out;
    }

    @SuppressWarnings("deprecation")
    private Uri getParcelable(Intent intent, String key) {
        if (Build.VERSION.SDK_INT >= 33) return intent.getParcelableExtra(key, Uri.class);
        return intent.getParcelableExtra(key);
    }

    @SuppressWarnings("deprecation")
    private ArrayList<Uri> getParcelableList(Intent intent, String key) {
        if (Build.VERSION.SDK_INT >= 33) return intent.getParcelableArrayListExtra(key, Uri.class);
        return intent.getParcelableArrayListExtra(key);
    }

    private void startTextUpload(Prefs prefs, String text) {
        status.setText("Uploading text\u2026");
        bar.setIndeterminate(true);
        new Thread(() -> {
            // My instance requires no password for text entries.
            Uploader.Result r = Uploader.uploadText(
                prefs.baseUrl(), text, prefs.expiration(), prefs.privacy(), "");
            List<String> links = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            if (r.isOk()) links.add(r.url);
            else errors.add(r.passwordRejected ? "password rejected" : r.error);
            ui.post(() -> presentBatch(links, errors));
        }).start();
    }

    private void startFileUploads(Prefs prefs, List<Uri> uris) {
        final int count = uris.size();
        bar.setIndeterminate(true);
        status.setText(count == 1 ? "Preparing\u2026" : "Preparing 1 of " + count + "\u2026");
        new Thread(() -> {
            List<String> links = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            int index = 0;
            for (Uri uri : uris) {
                index++;
                final int shown = index;
                final String name = queryName(uri);
                File tmp = null;
                try {
                    ui.post(() -> {
                        bar.setIndeterminate(true);
                        status.setText(count == 1 ? "Preparing\u2026"
                            : "Preparing " + shown + " of " + count + "\u2026");
                    });
                    tmp = copyToCache(uri);
                    final long size = tmp.length();
                    final String type = resolveType(uri, name);
                    ui.post(() -> {
                        bar.setIndeterminate(false);
                        bar.setMax(1000);
                        bar.setProgress(0);
                        status.setText(count == 1
                            ? "Uploading " + name + " (" + human(size) + ")\u2026"
                            : "Uploading " + shown + "/" + count + ": " + name);
                    });
                    final int[] lastPermille = {-1};
                    Uploader.Result r = Uploader.uploadFile(
                        prefs.baseUrl(), tmp, name, type,
                        prefs.expiration(), prefs.privacy(), prefs.password(),
                        (sent, tot) -> {
                            int pm = tot > 0 ? (int) (sent * 1000L / tot) : 1000;
                            if (pm != lastPermille[0]) {
                                lastPermille[0] = pm;
                                ui.post(() -> bar.setProgress(pm));
                            }
                        });
                    if (r.isOk()) links.add(r.url);
                    else errors.add(name + ": " + (r.passwordRejected ? "password rejected" : r.error));
                } catch (Exception e) {
                    errors.add(name + ": " + msg(e));
                } finally {
                    if (tmp != null && !tmp.delete()) {
                        tmp.deleteOnExit();
                    }
                }
            }
            final List<String> fLinks = links;
            final List<String> fErrors = errors;
            ui.post(() -> presentBatch(fLinks, fErrors));
        }).start();
    }

    private void presentBatch(List<String> links, List<String> errors) {
        bar.setVisibility(View.GONE);
        if (!links.isEmpty()) {
            clipboardText = join(links, "\n");
            copyToClipboard(clipboardText);
            resultView.setText(clipboardText);
            resultView.setVisibility(View.VISIBLE);
            copyBtn.setVisibility(View.VISIBLE);
            openBtn.setVisibility(View.VISIBLE);
            String head = links.size() == 1
                ? "Uploaded \u2014 link copied"
                : links.size() + " uploaded \u2014 links copied";
            status.setText(errors.isEmpty() ? head : head + "\n" + errors.size() + " failed");
        } else {
            status.setText("Upload failed");
            resultView.setText(errors.isEmpty() ? "Unknown error" : join(errors, "\n"));
            resultView.setVisibility(View.VISIBLE);
        }
        closeBtn.setVisibility(View.VISIBLE);
        setFinishOnTouchOutside(true);
    }

    private String queryName(Uri uri) {
        String name = null;
        if ("content".equals(uri.getScheme())) {
            Cursor c = null;
            try {
                c = getContentResolver().query(
                    uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (i >= 0) name = c.getString(i);
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        if (name == null || name.isEmpty()) {
            String last = uri.getLastPathSegment();
            name = (last != null && !last.isEmpty()) ? last : "upload.bin";
        }
        return name;
    }

    // Determines a MIME type, preferring the resolver's report and otherwise
    // mapping the filename extension. Defaults to application/octet-stream.
    private String resolveType(Uri uri, String name) {
        String type = getContentResolver().getType(uri);
        if (type == null || type.isEmpty() || "application/octet-stream".equals(type)) {
            int dot = name.lastIndexOf('.');
            if (dot >= 0 && dot < name.length() - 1) {
                String ext = name.substring(dot + 1).toLowerCase(Locale.US);
                String guess = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                if (guess != null) type = guess;
            }
        }
        if (type == null || type.isEmpty()) type = "application/octet-stream";
        return type;
    }

    // Copies the shared content to a private cache file, returning it. The
    // caller is responsible for deletion.
    private File copyToCache(Uri uri) throws IOException {
        File tmp = File.createTempFile("mbshare", ".part", getCacheDir());
        InputStream in = null;
        OutputStream out = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) throw new IOException("cannot open shared item");
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
        } catch (IOException e) {
            if (!tmp.delete()) tmp.deleteOnExit();
            throw e;
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
        return tmp;
    }

    private void openFirst() {
        if (clipboardText.isEmpty()) return;
        String first = clipboardText.split("\n", 2)[0];
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(first)));
        } catch (Exception e) {
            toast("No app to open the link");
        }
    }

    private void offerSettings() {
        openBtn.setText("Settings");
        openBtn.setVisibility(View.VISIBLE);
        openBtn.setOnClickListener(v -> {
            startActivity(new Intent(this, SettingsActivity.class));
            finish();
        });
    }

    private void fail(String message) {
        bar.setVisibility(View.GONE);
        status.setText(message);
        resultView.setVisibility(View.GONE);
        copyBtn.setVisibility(View.GONE);
        openBtn.setVisibility(View.GONE);
        closeBtn.setVisibility(View.VISIBLE);
        setFinishOnTouchOutside(true);
    }

    private void copyToClipboard(String text) {
        ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cb != null) cb.setPrimaryClip(ClipData.newPlainText("microbin", text));
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }

    private static String msg(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.toString();
    }

    private static String join(List<String> xs, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < xs.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(xs.get(i));
        }
        return sb.toString();
    }

    private static String human(long n) {
        if (n < 1024) return n + " B";
        double v = n;
        String[] u = {"KB", "MB", "GB", "TB"};
        int i = -1;
        do {
            v /= 1024.0;
            i++;
        } while (v >= 1024 && i < u.length - 1);
        return String.format(Locale.US, "%.1f %s", v, u[i]);
    }
}
