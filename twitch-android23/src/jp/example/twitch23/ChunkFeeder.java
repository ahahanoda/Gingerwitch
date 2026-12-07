package jp.example.twitch23;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** HLSのセグメントを取得し、約10秒ごとのMP4ファイルにして渡すスレッド。 */
public final class ChunkFeeder extends Thread {

    public interface Listener {
        void onChunk(ChunkFeeder source, File mp4);
        void onEnd(ChunkFeeder source, String message);
    }

    private static final double CHUNK_SECONDS = 10;

    private final String playlistUrl;
    private final File dir;
    private final Listener listener;
    private volatile boolean stopped;

    private TsToMp4 muxer = new TsToMp4();
    private double buffered;
    private int index;

    public ChunkFeeder(String playlistUrl, File dir, Listener listener) {
        this.playlistUrl = playlistUrl;
        this.dir = dir;
        this.listener = listener;
    }

    public void shutdown() {
        stopped = true;
        interrupt();
    }

    @Override
    public void run() {
        long next = -1;
        int errors = 0;
        long lastNew = System.currentTimeMillis();
        while (!stopped) {
            try {
                Hls.Media media = Hls.parseMedia(Http.getString(playlistUrl), playlistUrl);
                int count = media.segments.size();
                if (next < 0 && count > 0) {
                    // ライブの先端から少し手前で開始
                    next = media.segments.get(Math.max(0, count - 5)).sequence;
                }
                for (Hls.Segment s : media.segments) {
                    if (stopped) {
                        return;
                    }
                    if (s.sequence < next) {
                        continue;
                    }
                    if (s.discontinuity) {
                        emit();
                    }
                    muxer.add(Http.get(s.url));
                    buffered += s.duration;
                    next = s.sequence + 1;
                    lastNew = System.currentTimeMillis();
                    if (buffered >= CHUNK_SECONDS) {
                        emit();
                    }
                }
                errors = 0;
                if (media.ended || System.currentTimeMillis() - lastNew > 30000) {
                    emit();
                    listener.onEnd(this, "配信が終了しました");
                    return;
                }
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (stopped) {
                    return;
                }
                if (++errors >= 5) {
                    listener.onEnd(this, "受信エラー: " + e.getMessage());
                    return;
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    private void emit() throws IOException {
        if (buffered <= 0) {
            return;
        }
        TsToMp4 done = muxer;
        muxer = new TsToMp4();
        buffered = 0;
        File file = new File(dir, "chunk" + getId() + "_" + (index++) + ".mp4");
        OutputStream out = new BufferedOutputStream(new FileOutputStream(file));
        try {
            done.write(out);
        } finally {
            out.close();
        }
        // Android 2.3の再生プロセス(mediaserver)は別ユーザーなので読み取りを許可する
        file.setReadable(true, false);
        if (stopped) {
            file.delete();
        } else {
            listener.onChunk(this, file);
        }
    }
}
