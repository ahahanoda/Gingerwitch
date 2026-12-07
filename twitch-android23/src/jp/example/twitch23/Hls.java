package jp.example.twitch23;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** 必要最小限のm3u8パーサ。 */
public final class Hls {

    public static final class Segment {
        public long sequence;
        public double duration;
        public boolean discontinuity;
        public String url;
    }

    public static final class Media {
        public final List<Segment> segments = new ArrayList<Segment>();
        public boolean ended;
    }

    private Hls() { }

    /**
     * マスタープレイリストから1本選ぶ。
     * audioOnly: RESOLUTIONを持たないストリーム。それ以外: 帯域が最小の映像。
     */
    public static String pickVariant(String master, String baseUrl, boolean audioOnly)
            throws IOException {
        String best = null;
        long bestBandwidth = Long.MAX_VALUE;
        String info = null;
        for (String raw : master.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                info = line;
            } else if (info != null && line.length() > 0 && !line.startsWith("#")) {
                boolean isAudio = attribute(info, "RESOLUTION") == null;
                if (isAudio == audioOnly) {
                    String bw = attribute(info, "BANDWIDTH");
                    long value = bw == null ? Long.MAX_VALUE - 1 : Long.parseLong(bw);
                    if (value < bestBandwidth) {
                        bestBandwidth = value;
                        best = new URL(new URL(baseUrl), line).toString();
                    }
                }
                info = null;
            }
        }
        if (best == null) {
            throw new IOException(audioOnly
                    ? "音声のみのストリームがありません" : "映像ストリームがありません");
        }
        return best;
    }

    /** 属性値を取り出す。引用符内のカンマに対応。 */
    static String attribute(String line, String name) {
        int i = line.indexOf(':') + 1;
        while (i < line.length()) {
            int eq = line.indexOf('=', i);
            if (eq < 0) {
                break;
            }
            String key = line.substring(i, eq).trim();
            int start = eq + 1;
            int end;
            if (start < line.length() && line.charAt(start) == '"') {
                start++;
                end = line.indexOf('"', start);
                if (end < 0) {
                    break;
                }
                i = line.indexOf(',', end);
            } else {
                end = line.indexOf(',', start);
                i = end;
                if (end < 0) {
                    end = line.length();
                }
            }
            if (key.equals(name)) {
                return line.substring(start, end);
            }
            if (i < 0) {
                break;
            }
            i++;
        }
        return null;
    }

    public static Media parseMedia(String text, String baseUrl) throws IOException {
        Media media = new Media();
        long sequence = 0;
        double duration = -1;
        boolean discontinuity = false;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                sequence = Long.parseLong(line.substring(22));
            } else if (line.startsWith("#EXTINF:")) {
                int comma = line.indexOf(',');
                duration = Double.parseDouble(
                        line.substring(8, comma < 0 ? line.length() : comma));
            } else if (line.equals("#EXT-X-DISCONTINUITY")) {
                discontinuity = true;
            } else if (line.equals("#EXT-X-ENDLIST")) {
                media.ended = true;
            } else if (line.startsWith("#EXT-X-MAP:")) {
                throw new IOException("fMP4形式の配信には未対応です");
            } else if (line.length() > 0 && !line.startsWith("#") && duration >= 0) {
                Segment s = new Segment();
                s.sequence = sequence++;
                s.duration = duration;
                s.discontinuity = discontinuity;
                s.url = new URL(new URL(baseUrl), line).toString();
                media.segments.add(s);
                duration = -1;
                discontinuity = false;
            }
        }
        return media;
    }
}
