package link.own;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Connection {
    static final long MAX_FILE = 512L * 1024 * 1024;
    private static volatile Connection cached;
    final String server;
    final String key;
    final String pin;
    private SSLSocketFactory socketFactory;

    private Connection(String server, String key, String pin) {
        this.server = server;
        this.key = key;
        this.pin = pin;
    }

    static Connection parse(String address, String key) throws IOException {
        try {
            URI uri = new URI(address.trim());
            String path = uri.getRawPath();
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null &&
                    uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null &&
                    (path.isEmpty() || path.equals("/"))) {
                key = key.trim().toLowerCase(Locale.ROOT);
                if (!key.matches("[0-9a-f]{64}")) {
                    throw new IOException("Paste the 64-character pairing key from Fedora.");
                }
                return new Connection("https://" + uri.getRawAuthority(), key, "");
            }
        } catch (URISyntaxException ignored) {
            // The same input guidance applies to all invalid addresses.
        }
        throw new IOException("Enter the full HTTPS address shown by Tailscale Serve.");
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("ownlink", Context.MODE_PRIVATE);
    }

    static Connection saved(Context context) {
        SharedPreferences preferences = preferences(context);
        String server = preferences.getString("server", "");
        String key = preferences.getString("key", "");
        String pin = preferences.getString("pin", "");
        Connection old = cached;
        if (old != null && old.server.equals(server) && old.key.equals(key) && old.pin.equals(pin)) return old;
        try {
            Connection previous = parse(server, key);
            Connection saved = new Connection(previous.server, previous.key, pin);
            cached = saved;
            return saved;
        } catch (IOException ignored) {
            return null;
        }
    }

    void save(Context context) {
        SharedPreferences.Editor editor = preferences(context).edit().putString("server", server)
                .putString("key", key).putString("pin", pin);
        if (!sameAs(saved(context)) && !ReplySession.client(context).isEmpty()) {
            editor.putString(ReplySession.CLIENT, ReplySession.newClient());
        }
        editor.apply();
        cached = this;
    }

    boolean sameAs(Connection other) {
        return other != null && server.equals(other.server) && key.equals(other.key) && pin.equals(other.pin);
    }

    static Connection pair(String text, String expectedHost) throws IOException, JSONException {
        Uri qr = Uri.parse(text);
        if (!"ownlink".equals(qr.getScheme()) || !"pair".equals(qr.getAuthority())) {
            throw new IOException("Scan the QR code shown in OwnLink on Fedora.");
        }
        String host = qr.getQueryParameter("host");
        String port = qr.getQueryParameter("port");
        String pin = qr.getQueryParameter("pin");
        String code = qr.getQueryParameter("code");
        if (!localAddress(host) || port == null || !port.matches("[0-9]{1,5}") ||
                Integer.parseInt(port) < 1 || Integer.parseInt(port) > 65535 ||
                pin == null || !pin.matches("[0-9a-f]{64}") || code == null || !code.matches("[0-9a-f]{48}")) {
            throw new IOException("This is not a valid OwnLink QR code.");
        }
        if (expectedHost != null && !expectedHost.equals(host)) {
            throw new IOException("That QR code belongs to a different nearby address. Scan the selected computer’s code.");
        }
        Connection pairing = new Connection("https://" + host + ":" + port, "", pin);
        String key = pairing.post("/v1/pair", new JSONObject().put("code", code)).getString("key");
        if (!key.matches("[0-9a-f]{64}")) throw new IOException("Fedora sent an invalid pairing key.");
        return new Connection(pairing.server, key, pin);
    }

    static boolean localAddress(String host) {
        if (host == null || !host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) return false;
        try {
            return InetAddress.getByName(host).isSiteLocalAddress();
        } catch (IOException ignored) {
            return false;
        }
    }

    private HttpsURLConnection open(String path, String method) throws IOException {
        URL destination = new URL(server + path);
        HttpsURLConnection connection = (HttpsURLConnection) (pin.isEmpty() ? destination.openConnection() :
                destination.openConnection(Proxy.NO_PROXY));
        if (!pin.isEmpty()) {
            connection.setSSLSocketFactory(pairSocketFactory());
            // The QR code authenticates the exact certificate at this selected address.
            connection.setHostnameVerifier((host, session) -> destination.getHost().equals(host));
        }
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(15000);
        connection.setRequestMethod(method);
        if (!key.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + key);
        String model = android.os.Build.MODEL;
        if (model != null && model.matches("[\\x20-\\x7e]{1,100}")) {
            connection.setRequestProperty("X-OwnLink-Device", model);
        }
        return connection;
    }

    private synchronized SSLSocketFactory pairSocketFactory() throws IOException {
        if (socketFactory != null) return socketFactory;
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {new X509TrustManager() {
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                    throw new CertificateException("Client certificate not expected.");
                }
                @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                    if (chain == null || chain.length == 0) throw new CertificateException("Missing Fedora certificate.");
                    chain[0].checkValidity();
                    try {
                        byte[] hash = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                        byte[] expected = new byte[32];
                        for (int i = 0; i < expected.length; i++) expected[i] = (byte) Integer.parseInt(pin.substring(i * 2, i * 2 + 2), 16);
                        if (!MessageDigest.isEqual(hash, expected)) throw new CertificateException("Fedora certificate changed.");
                    } catch (GeneralSecurityException | RuntimeException error) {
                        throw new CertificateException("Could not verify the Fedora QR certificate.", error);
                    }
                }
            }}, null);
            socketFactory = context.getSocketFactory();
            return socketFactory;
        } catch (GeneralSecurityException error) {
            throw new IOException("Could not start a secure nearby connection.", error);
        }
    }

    private static void ensureSuccess(HttpsURLConnection connection) throws IOException {
        int code = connection.getResponseCode();
        if (code >= 200 && code < 300) return;
        try (InputStream error = connection.getErrorStream()) {
            String type = connection.getContentType();
            if (error != null && type != null && type.startsWith("text/plain")) {
                throw new HttpError(code, readText(error, 1024).trim());
            }
        }
        throw new HttpError(code, "Fedora returned HTTP " + code + ". Check the Tailscale Serve URL.");
    }

    private String get(String path, int maxLength) throws IOException {
        HttpsURLConnection connection = open(path, "GET");
        if (path.equals("/v1/status")) {
            connection.setConnectTimeout(3500);
            connection.setReadTimeout(4500);
        }
        try {
            ensureSuccess(connection);
            try (InputStream input = connection.getInputStream()) {
                return readText(input, maxLength);
            }
        } finally {
            connection.disconnect();
        }
    }

    RemoteStatus check() throws IOException, JSONException {
        JSONObject response = new JSONObject(get("/v1/status", 1024));
        if (response.optInt("version") != 1) throw new IOException("The server does not support OwnLink API v1.");
        String name = response.optString("name", "Fedora").trim();
        return new RemoteStatus(name.isEmpty() ? "Fedora" : name, response.optString("bluetooth"),
                response.optBoolean("directoryImported"));
    }

    static final class RemoteStatus {
        final String name;
        final String bluetooth;
        final boolean directoryImported;

        RemoteStatus(String name, String bluetooth, boolean directoryImported) {
            this.name = name;
            this.bluetooth = bluetooth;
            this.directoryImported = directoryImported;
        }
    }

    JSONArray files() throws IOException, JSONException {
        return new JSONArray(get("/v1/outbox", 256 * 1024));
    }

    void notify(JSONObject notice) throws IOException {
        try {
            post("/v1/notifications", notice);
        } catch (JSONException error) {
            throw new IOException("Fedora returned an invalid response.", error);
        }
    }

    void shareDirectory(JSONObject directory) throws IOException, JSONException {
        post("/v1/directory", directory);
    }

    JSONObject nextReply(String client) throws IOException, JSONException {
        HttpsURLConnection connection = open("/v1/replies/next", "GET");
        try {
            connection.setRequestProperty("X-OwnLink-Client", client);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(35000);
            ensureSuccess(connection);
            if (connection.getResponseCode() == 204) return null;
            try (InputStream input = connection.getInputStream()) {
                return new JSONObject(readText(input, 32 * 1024));
            }
        } finally {
            connection.disconnect();
        }
    }

    void replyResult(String client, String id, String result) throws IOException, JSONException {
        if (!id.matches("[a-f0-9]{32}")) throw new IOException("Fedora sent an invalid reply ID.");
        post("/v1/replies/" + id + "/result", new JSONObject().put("status", result), client);
    }

    private JSONObject post(String path, JSONObject data) throws IOException, JSONException {
        return post(path, data, null);
    }

    private JSONObject post(String path, JSONObject data, String client) throws IOException, JSONException {
        byte[] body = data.toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection connection = open(path, "POST");
        try {
            if (client != null) connection.setRequestProperty("X-OwnLink-Client", client);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            ensureSuccess(connection);
            if (connection.getResponseCode() == 204) return null;
            try (InputStream input = connection.getInputStream()) {
                return new JSONObject(readText(input, 4096));
            }
        } finally {
            connection.disconnect();
        }
    }

    void upload(String name, long size, InputStream input) throws IOException {
        if (size > MAX_FILE) throw new IOException("Maximum file size is 512 MiB.");
        HttpsURLConnection connection = open("/v1/inbox", "POST");
        try {
            connection.setDoOutput(true);
            connection.setRequestProperty("X-OwnLink-Filename", URLEncoder.encode(name, "UTF-8").replace("+", "%20"));
            connection.setRequestProperty("Content-Type", "application/octet-stream");
            if (size >= 0) connection.setFixedLengthStreamingMode(size);
            else connection.setChunkedStreamingMode(32 * 1024);
            try (OutputStream output = connection.getOutputStream()) {
                copy(input, output, MAX_FILE);
            }
            ensureSuccess(connection);
        } finally {
            connection.disconnect();
        }
    }

    void download(String id, long size, OutputStream output) throws IOException {
        if (!id.matches("[0-9a-f]{32}") || size < 0 || size > MAX_FILE) {
            throw new IOException("Fedora sent invalid file information.");
        }
        HttpsURLConnection connection = open("/v1/outbox/" + id, "GET");
        try {
            ensureSuccess(connection);
            try (InputStream input = connection.getInputStream()) {
                if (copy(input, output, size) != size) throw new IOException("Download stopped before the file was complete.");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String readText(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        copy(input, output, limit);
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static long copy(InputStream input, OutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[32 * 1024];
        long count = 0;
        for (int read; (read = input.read(buffer)) != -1; ) {
            count += read;
            if (count > limit) throw new IOException("The response or file exceeds its size limit.");
            output.write(buffer, 0, read);
        }
        return count;
    }

    static final class HttpError extends IOException {
        final int code;

        HttpError(int code, String message) {
            super(message);
            this.code = code;
        }
    }
}
