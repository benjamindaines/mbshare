package ph.dgsd.mbshare;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class SettingsActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private EditText baseInput;
    private EditText passwordInput;
    private CheckBox showPassword;
    private Spinner expirationSpinner;
    private Spinner privacySpinner;
    private TextView testResult;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        baseInput = findViewById(R.id.base_url);
        passwordInput = findViewById(R.id.password);
        showPassword = findViewById(R.id.show_password);
        expirationSpinner = findViewById(R.id.expiration);
        privacySpinner = findViewById(R.id.privacy);
        testResult = findViewById(R.id.test_result);
        Button save = findViewById(R.id.save);
        Button test = findViewById(R.id.test);

        Prefs prefs = new Prefs(this);
        baseInput.setText(prefs.baseUrl());
        passwordInput.setText(prefs.password());
        selectValue(expirationSpinner, R.array.expiration_values, prefs.expiration());
        selectValue(privacySpinner, R.array.privacy_values, prefs.privacy());

        showPassword.setOnCheckedChangeListener((b, checked) -> {
            int variation = checked
                ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_PASSWORD;
            passwordInput.setInputType(InputType.TYPE_CLASS_TEXT | variation);
            passwordInput.setSelection(passwordInput.getText().length());
        });

        save.setOnClickListener(v -> {
            String base = normalize(baseInput.getText().toString());
            new Prefs(this).save(
                base,
                passwordInput.getText().toString(),
                String.valueOf(expirationSpinner.getSelectedItem()),
                String.valueOf(privacySpinner.getSelectedItem()));
            baseInput.setText(base);
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        });

        test.setOnClickListener(v -> runTest(normalize(baseInput.getText().toString())));
    }

    private static String normalize(String base) {
        String v = base.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private void selectValue(Spinner spinner, int arrayRes, String value) {
        String[] values = getResources().getStringArray(arrayRes);
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(value)) {
                spinner.setSelection(i);
                return;
            }
        }
    }

    private void runTest(String url) {
        if (url.isEmpty()) {
            testResult.setText("Enter an instance URL first.");
            return;
        }
        testResult.setText("Testing\u2026");
        new Thread(() -> {
            String out;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url + "/").openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestMethod("GET");
                int code = conn.getResponseCode();
                InputStream in = (code >= 400) ? conn.getErrorStream() : conn.getInputStream();
                boolean pw = false;
                if (in != null) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] b = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(b)) != -1 && total < 262144) {
                        buf.write(b, 0, n);
                        total += n;
                    }
                    in.close();
                    pw = buf.toString("UTF-8").contains("name=\"uploader_password\"");
                }
                out = "Reachable (HTTP " + code + "). File password field "
                    + (pw ? "present." : "not detected.");
            } catch (Exception e) {
                out = "Unreachable: " + (e.getMessage() != null ? e.getMessage() : e.toString());
            } finally {
                if (conn != null) conn.disconnect();
            }
            final String result = out;
            ui.post(() -> testResult.setText(result));
        }).start();
    }
}
