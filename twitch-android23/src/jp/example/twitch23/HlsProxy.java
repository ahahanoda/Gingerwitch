package jp.example.twitch23;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 外部プレイヤー用の端末内HTTPサーバー。
 * プレイヤーはhttpで接続し、TwitchへのTLS 1.2通信はこのアプリが代行する。
 */
public final class HlsProxy extends Thread {

    private final String playlistUrl;
    private final ServerSocket server;
    /** 配ったセグメントだけを中継する(任意URLの中継はしない)。 */
    private final Map<String, String> segments = new LinkedHashMap<String, String>() {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > 100;
        }
    };

    public HlsProxy(String playlistUrl, int port) throws IOException {
        this.playlistUrl = playlistUrl;
        this.server = new ServerSocket(port, 8,
                InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    }

    public String url() {
        return "http://127.0.0.1:" + server.getLocalPort() + "/live.m3u8";
    }

    public void shutdown() {
        try {
            server.close();
        } catch (IOException ignored) {
            // 閉じるだけ
        }
    }

    @Override
    public void run() {
        while (!server.isClosed()) {
            try {
                final Socket client = server.accept();
                new Thread() {
                    @Override
                    public void run() {
                        handle(client);
                    }
                }.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void handle(Socket client) {
        try {
            client.setSoTimeout(15000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), "US-ASCII"));
            String request = in.readLine();
            String line;
            while ((line = in.readLine()) != null && line.length() > 0) {
                // ヘッダは読み飛ばす
            }
            if (request == null) {
                return;
            }
            String[] parts = request.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            boolean head = parts[0].equals("HEAD");
            OutputStream out = client.getOutputStream();
            try {
                if (path.equals("/live.m3u8")) {
                    respond(out, "200 OK", "application/vnd.apple.mpegurl", playlist(), head);
                } else {
                    String url;
                    synchronized (segments) {
                        url = segments.get(path);
                    }
                    if (url == null) {
                        respond(out, "404 Not Found", "text/plain", new byte[0], head);
                    } else {
                        respond(out, "200 OK", "video/mp2t", Http.get(url), head);
                    }
                }
            } catch (IOException e) {
                respond(out, "502 Bad Gateway", "text/plain", new byte[0], head);
            }
        } catch (IOException ignored) {
            // プレイヤー側の切断
        } finally {
            try {
                client.close();
            } catch (IOException ignored) {
                // 閉じるだけ
            }
        }
    }

    private byte[] playlist() throws IOException {
        Hls.Media media = Hls.parseMedia(Http.getString(playlistUrl), playlistUrl);
        int target = 1;
        for (Hls.Segment s : media.segments) {
            target = Math.max(target, (int) Math.ceil(s.duration));
        }
        StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n");
        b.append("#EXT-X-TARGETDURATION:").append(target).append('\n');
        if (!media.segments.isEmpty()) {
            b.append("#EXT-X-MEDIA-SEQUENCE:")
                    .append(media.segments.get(0).sequence).append('\n');
        }
        for (Hls.Segment s : media.segments) {
            String path = "/seg" + s.sequence + ".ts";
            synchronized (segments) {
                segments.put(path, s.url);
            }
            if (s.discontinuity) {
                b.append("#EXT-X-DISCONTINUITY\n");
            }
            b.append("#EXTINF:").append(s.duration).append(",\n").append(path).append('\n');
        }
        if (media.ended) {
            b.append("#EXT-X-ENDLIST\n");
        }
        return b.toString().getBytes("UTF-8");
    }

    private static void respond(OutputStream out, String status, String type, byte[] body,
            boolean head) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n")
                .getBytes("US-ASCII"));
        if (!head) {
            out.write(body);
        }
        out.flush();
    }
}
