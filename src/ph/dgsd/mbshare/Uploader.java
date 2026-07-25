package ph.dgsd.mbshare;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

// Basically works the same as mb-cli
final class Uploader {

    // Outcome of a submission. On success url holds the short /p/{key} link;
    // otherwise error describes the failure and passwordRejected distinguishes
    // the /incorrect redirect from other faults.
    static final class Result {
        final String url;
        final boolean passwordRejected;
        final String error;

        private Result(String url, boolean rejected, String error) {
            this.url = url;
            this.passwordRejected = rejected;
            this.error = error;
        }

        static Result ok(String url) { return new Result(url, false, null); }
        static Result rejected() { return new Result(null, true, "upload password rejected"); }
        static Result fail(String msg) { return new Result(null, false, msg); }

        boolean isOk() { return url != null; }
    }

    interface Progress {
        // Reports transfer of the request body. total is the full body length
        // including multipart framing; sent monotonically approaches it.
        void onProgress(long sent, long total);
    }

    private Uploader() {}

    // Field ordering mirrors mb-cli upload(). actix parses multipart without
    // regard to order, so the arrangement is for parity rather than necessity.
    private static String[][] fields(String content, String expiration, String privacy,
                                     String burn, String syntax, String password) {
        return new String[][]{
            {"content", content},
            {"expiration", expiration},
            {"burn_after", burn},
            {"privacy", privacy},
            {"syntax_highlight", syntax},
            {"uploader_password", password},
            {"encrypt_client", ""},
            {"plain_key", ""},
            {"random_key", ""},
            {"encrypted_random_key", ""},
        };
    }

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static String newBoundary() {
        byte[] r = new byte[8];
        new SecureRandom().nextBytes(r);
        StringBuilder sb = new StringBuilder("----pls");
        for (byte b : r) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    // Head and tail byte sequences for a text entry. Exposed with package
    // visibility so the layout can be asserted byte-for-byte in tests.
    static byte[][] textParts(String content, String expiration, String privacy,
                              String password, String boundary) {
        StringBuilder h = new StringBuilder();
        for (String[] f : fields(content, expiration, privacy, "0", "none", password)) {
            h.append("--").append(boundary).append("\r\n");
            h.append("Content-Disposition: form-data; name=\"").append(f[0]).append("\"\r\n\r\n");
            h.append(f[1]).append("\r\n");
        }
        byte[] head = utf8(h.toString());
        byte[] tail = utf8("--" + boundary + "--\r\n");
        return new byte[][]{head, tail};
    }

    // Head and tail byte sequences for a file entry. The file bytes are written
    // between head and tail by the caller; the tail is prefixed with CRLF.
    static byte[][] fileParts(String filename, String contentType, String expiration,
                              String privacy, String password, String boundary) {
        // A quote or CR/LF in the filename would terminate the header field
        // prematurely; such characters are replaced to preserve framing.
        String safeName = filename.replaceAll("[\"\\r\\n]", "_");
        StringBuilder h = new StringBuilder();
        for (String[] f : fields("", expiration, privacy, "0", "none", password)) {
            h.append("--").append(boundary).append("\r\n");
            h.append("Content-Disposition: form-data; name=\"").append(f[0]).append("\"\r\n\r\n");
            h.append(f[1]).append("\r\n");
        }
        h.append("--").append(boundary).append("\r\n");
        h.append("Content-Disposition: form-data; name=\"file\"; filename=\"")
         .append(safeName).append("\"\r\n");
        h.append("Content-Type: ").append(contentType).append("\r\n\r\n");
        byte[] head = utf8(h.toString());
        byte[] tail = utf8("\r\n--" + boundary + "--\r\n");
        return new byte[][]{head, tail};
    }

    // Submits a text entry. No file part is present; the password is sent as
    static Result uploadText(String baseUrl, String content, String expiration,
                             String privacy, String password) {
        String boundary = newBoundary();
        byte[][] p = textParts(content, expiration, privacy, password, boundary);
        return send(baseUrl, boundary, p[0], null, 0L, p[1], null);
    }

    // Submits a file entry with the uploader password required by my config.
    static Result uploadFile(String baseUrl, File file, String filename, String contentType,
                             String expiration, String privacy, String password,
                             Progress progress) {
        String boundary = newBoundary();
        byte[][] p = fileParts(filename, contentType, expiration, privacy, password, boundary);
        return send(baseUrl, boundary, p[0], file, file.length(), p[1], progress);
    }

    private static Result send(String baseUrl, String boundary, byte[] head,
                               File file, long fileSize, byte[] tail, Progress progress) {
        long total = (long) head.length + fileSize + tail.length;
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/upload");
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);   // the 302 Location is read directly
            conn.setDoOutput(true);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(0);                    // a large upload must not be aborted mid-send
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            conn.setFixedLengthStreamingMode(total);   // non-chunked body, as the instance expects

            OutputStream out = new BufferedOutputStream(conn.getOutputStream());
            try {
                out.write(head);
                if (file != null) {
                    InputStream in = new FileInputStream(file);
                    try {
                        byte[] buf = new byte[65536];
                        long sent = head.length;
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            sent += n;
                            if (progress != null) progress.onProgress(sent, total);
                        }
                    } finally {
                        in.close();
                    }
                }
                out.write(tail);
                out.flush();
            } finally {
                out.close();
            }

            int code = conn.getResponseCode();
            String location = conn.getHeaderField("Location");
            drain(conn);

            if (location != null) {
                String trimmed = location;
                while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
                if (trimmed.endsWith("/incorrect")) return Result.rejected();
                int slash = trimmed.lastIndexOf('/');
                String key = (slash >= 0) ? trimmed.substring(slash + 1) : trimmed;
                if (key.isEmpty()) return Result.fail("malformed redirect: " + location);
                return Result.ok(baseUrl + "/p/" + key);
            }
            return Result.fail("unexpected response (HTTP " + code + ")");
        } catch (IOException e) {
            return Result.fail(e.getMessage() != null ? e.getMessage() : e.toString());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void drain(HttpURLConnection conn) {
        // The response body is discarded, but the stream is consumed and closed
        // so the underlying socket may be reused rather than leaked.
        InputStream s = null;
        try {
            s = conn.getErrorStream();
            if (s == null) s = conn.getInputStream();
            if (s != null) {
                byte[] b = new byte[4096];
                while (s.read(b) != -1) { /* discard */ }
            }
        } catch (IOException ignored) {
        } finally {
            if (s != null) {
                try { s.close(); } catch (IOException ignored) {}
            }
        }
    }
}
