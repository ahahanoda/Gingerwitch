package jp.example.twitch23;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;

/** 標準の HttpsURLConnection に独自のTLS 1.2ソケットを差し込んで使う。 */
public final class Http {

    public static final class StatusException extends IOException {
        public final int code;

        StatusException(int code, String url) {
            super("HTTP " + code + " " + url);
            this.code = code;
        }
    }

    private static Tls12SocketFactory factory;

    private Http() { }

    public static synchronized void init(InputStream cacert) throws IOException {
        if (factory == null) {
            // Android 2.3の接続プールは独自SSLSocketと相性が悪いので使わない
            System.setProperty("http.keepAlive", "false");
            factory = new Tls12SocketFactory(new PemTrustManager(cacert));
        }
    }

    public static byte[] get(String url) throws IOException {
        return request(url, null, null);
    }

    public static String getString(String url) throws IOException {
        return new String(get(url), "UTF-8");
    }

    public static byte[] request(String url, byte[] body, Map<String, String> headers)
            throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (c instanceof HttpsURLConnection) {
            HttpsURLConnection s = (HttpsURLConnection) c;
            s.setSSLSocketFactory(factory);
            s.setHostnameVerifier(factory.hostnameVerifier);
        }
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 2.3.3) Twitch23/1.0");
        c.setRequestProperty("Connection", "close");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        try {
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestMethod("POST");
                c.setFixedLengthStreamingMode(body.length);
                OutputStream out = c.getOutputStream();
                out.write(body);
                out.close();
            }
            int code = c.getResponseCode();
            if (code != 200) {
                throw new StatusException(code, url.split("\\?")[0]);
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > 16 * 1024 * 1024) {
                    throw new IOException("応答が大きすぎます");
                }
            }
            in.close();
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }
}
