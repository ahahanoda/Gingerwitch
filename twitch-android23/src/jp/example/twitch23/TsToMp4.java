package jp.example.twitch23;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * MPEG-TS(H.264 + AAC)をMP4に詰め替える。再エンコードはしない。
 * Android 2.3はTSもHLSも再生できないため必要。
 */
public final class TsToMp4 {

    private static final int[] SAMPLE_RATES = {
        96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    };

    private static final class Sample {
        byte[] data;
        long pts;
        long dts;
        boolean key;
    }

    private static final class Pes {
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        boolean open;
    }

    private int pmtPid = -1;
    private int videoPid = -1;
    private int audioPid = -1;
    private final Pes videoPes = new Pes();
    private final Pes audioPes = new Pes();

    private final List<Sample> video = new ArrayList<Sample>();
    private final ByteArrayOutputStream audioStream = new ByteArrayOutputStream();
    private long audioFirstPts = -1;
    private byte[] sps;
    private byte[] pps;
    private boolean videoStopped;

    /** TSセグメントを順番に追加する。 */
    public void add(byte[] ts) {
        for (int off = 0; off + 188 <= ts.length; off += 188) {
            if (ts[off] != 0x47) {
                continue;
            }
            boolean start = (ts[off + 1] & 0x40) != 0;
            int pid = ((ts[off + 1] & 0x1f) << 8) | (ts[off + 2] & 0xff);
            int afc = (ts[off + 3] >> 4) & 3;
            if ((afc & 1) == 0) {
                continue;
            }
            int p = off + 4;
            if ((afc & 2) != 0) {
                p += 1 + (ts[p] & 0xff);
            }
            int end = off + 188;
            if (p >= end) {
                continue;
            }
            if (pid == 0 && start) {
                parsePat(ts, p + 1 + (ts[p] & 0xff), end);
            } else if (pid == pmtPid && start) {
                parsePmt(ts, p + 1 + (ts[p] & 0xff), end);
            } else if (pid == videoPid || pid == audioPid) {
                Pes pes = pid == videoPid ? videoPes : audioPes;
                if (start) {
                    flush(pes);
                    pes.open = true;
                }
                if (pes.open) {
                    pes.data.write(ts, p, end - p);
                }
            }
        }
        flush(videoPes);
        flush(audioPes);
    }

    private void parsePat(byte[] b, int p, int end) {
        for (int i = p + 8; i + 4 <= end - 4; i += 4) {
            int program = ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff);
            if (program != 0) {
                pmtPid = ((b[i + 2] & 0x1f) << 8) | (b[i + 3] & 0xff);
                return;
            }
        }
    }

    private void parsePmt(byte[] b, int p, int end) {
        int sectionEnd = Math.min(end, p + 3 + (((b[p + 1] & 0x0f) << 8) | (b[p + 2] & 0xff)) - 4);
        int i = p + 12 + (((b[p + 10] & 0x0f) << 8) | (b[p + 11] & 0xff));
        while (i + 5 <= sectionEnd) {
            int type = b[i] & 0xff;
            int pid = ((b[i + 1] & 0x1f) << 8) | (b[i + 2] & 0xff);
            if (type == 0x1b) {
                videoPid = pid;
            } else if (type == 0x0f) {
                audioPid = pid;
            }
            i += 5 + (((b[i + 3] & 0x0f) << 8) | (b[i + 4] & 0xff));
        }
    }

    private void flush(Pes pes) {
        if (!pes.open) {
            return;
        }
        byte[] d = pes.data.toByteArray();
        pes.data.reset();
        pes.open = false;
        if (d.length < 9 || d[0] != 0 || d[1] != 0 || d[2] != 1) {
            return;
        }
        int flags = d[7] & 0xff;
        int header = 9 + (d[8] & 0xff);
        if (header > d.length) {
            return;
        }
        long pts = (flags & 0x80) != 0 ? timestamp(d, 9) : -1;
        long dts = (flags & 0x40) != 0 ? timestamp(d, 14) : pts;
        if (pes == videoPes) {
            addVideo(d, header, pts, dts);
        } else {
            if (audioFirstPts < 0) {
                audioFirstPts = pts;
            }
            audioStream.write(d, header, d.length - header);
        }
    }

    private static long timestamp(byte[] d, int i) {
        return ((long) (d[i] & 0x0e) << 29) | ((d[i + 1] & 0xff) << 22)
                | ((d[i + 2] & 0xfe) << 14) | ((d[i + 3] & 0xff) << 7) | ((d[i + 4] & 0xfe) >> 1);
    }

    /** Annex B(スタートコード区切り)を長さ付きNALに変換する。 */
    private void addVideo(byte[] d, int from, long pts, long dts) {
        if (videoStopped || pts < 0) {
            return;
        }
        ByteArrayOutputStream au = new ByteArrayOutputStream();
        boolean key = false;
        int i = nextStartCode(d, from);
        while (i < d.length) {
            int begin = i + 3;
            int next = nextStartCode(d, begin);
            int end = next;
            while (end > begin && d[end - 1] == 0) {
                end--;
            }
            if (end > begin) {
                int type = d[begin] & 0x1f;
                if (type == 7) {
                    byte[] n = Arrays.copyOfRange(d, begin, end);
                    if (sps == null) {
                        sps = n;
                    } else if (!Arrays.equals(sps, n)) {
                        // 途中で解像度などが変わった(広告の切れ目)。以降は捨てる
                        videoStopped = true;
                        return;
                    }
                } else if (type == 8) {
                    if (pps == null) {
                        pps = Arrays.copyOfRange(d, begin, end);
                    }
                } else if (type != 9) {
                    key |= type == 5;
                    int len = end - begin;
                    au.write(len >>> 24);
                    au.write(len >>> 16);
                    au.write(len >>> 8);
                    au.write(len);
                    au.write(d, begin, len);
                }
            }
            i = next;
        }
        if (au.size() == 0 || (video.isEmpty() && (!key || sps == null || pps == null))) {
            return;
        }
        Sample s = new Sample();
        s.data = au.toByteArray();
        s.pts = pts;
        s.dts = dts;
        s.key = key;
        video.add(s);
    }

    private static int nextStartCode(byte[] d, int i) {
        for (; i + 3 <= d.length; i++) {
            if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) {
                return i;
            }
        }
        return d.length;
    }

    /** MP4を書き出す。ftyp, moov, mdat の順。 */
    public void write(OutputStream out) throws IOException {
        byte[] a = audioStream.toByteArray();
        List<int[]> frames = new ArrayList<int[]>(); // {offset, length}
        int profile = 2;
        int rateIndex = 3;
        int channels = 2;
        // 映像の開始より前の音声は捨てて、音ズレを抑える
        long skip = 0;
        int i = 0;
        while (i + 7 <= a.length) {
            if ((a[i] & 0xff) != 0xff || (a[i + 1] & 0xf0) != 0xf0) {
                i++;
                continue;
            }
            int header = (a[i + 1] & 1) != 0 ? 7 : 9;
            int len = ((a[i + 3] & 3) << 11) | ((a[i + 4] & 0xff) << 3) | ((a[i + 5] & 0xff) >> 5);
            if (len <= header || i + len > a.length) {
                i++;
                continue;
            }
            if (frames.isEmpty() && skip == 0) {
                profile = ((a[i + 2] >> 6) & 3) + 1;
                rateIndex = (a[i + 2] >> 2) & 15;
                channels = ((a[i + 2] & 1) << 2) | ((a[i + 3] >> 6) & 3);
                if (rateIndex >= SAMPLE_RATES.length) {
                    throw new IOException("不正なAACヘッダ");
                }
                if (!video.isEmpty() && audioFirstPts >= 0 && video.get(0).pts > audioFirstPts) {
                    skip = (video.get(0).pts - audioFirstPts) * SAMPLE_RATES[rateIndex]
                            / 90000 / 1024;
                }
            }
            if (skip > 0) {
                skip--;
                if (skip == 0) {
                    audioFirstPts = -1;
                }
            } else {
                frames.add(new int[] {i + header, len - header});
            }
            i += len;
        }
        if (video.isEmpty() && frames.isEmpty()) {
            throw new IOException("映像も音声も取り出せませんでした");
        }

        int videoBytes = 0;
        for (Sample s : video) {
            videoBytes += s.data.length;
        }
        int audioBytes = 0;
        for (int[] f : frames) {
            audioBytes += f[1];
        }

        byte[] ftyp = box("ftyp", str("isom"), u32(512), str("isomiso2avc1mp41"));
        int rate = SAMPLE_RATES[rateIndex];
        byte[] moov = moov(0, 0, frames, profile, rateIndex, channels, rate);
        int videoOffset = ftyp.length + moov.length + 8;
        moov = moov(videoOffset, videoOffset + videoBytes, frames,
                profile, rateIndex, channels, rate);

        out.write(ftyp);
        out.write(moov);
        out.write(u32(8 + videoBytes + audioBytes));
        out.write(str("mdat"));
        for (Sample s : video) {
            out.write(s.data);
        }
        for (int[] f : frames) {
            out.write(a, f[0], f[1]);
        }
    }

    private byte[] moov(int videoOffset, int audioOffset, List<int[]> frames,
            int profile, int rateIndex, int channels, int rate) throws IOException {
        long videoDuration = 0; // 90kHz
        long[] deltas = new long[video.size()];
        for (int i = 0; i < video.size(); i++) {
            long delta = i + 1 < video.size()
                    ? video.get(i + 1).dts - video.get(i).dts
                    : (i > 0 ? deltas[i - 1] : 3000);
            if (delta <= 0 || delta > 90000) {
                delta = 3000;
            }
            deltas[i] = delta;
            videoDuration += delta;
        }
        long audioDuration = frames.size() * 1024L;
        long movieDuration = Math.max(videoDuration / 90, audioDuration * 1000 / rate);

        ByteArrayOutputStream moov = new ByteArrayOutputStream();
        moov.write(box("mvhd", u32(0), u32(0), u32(0), u32(1000), u32((int) movieDuration),
                u32(0x00010000), u16(0x0100), new byte[10], matrix(), new byte[24], u32(3)));
        if (!video.isEmpty()) {
            int[] size = spsSize(sps);
            byte[] avcC = box("avcC",
                    new byte[] {1, sps[1], sps[2], sps[3], (byte) 0xff, (byte) 0xe1},
                    u16(sps.length), sps, new byte[] {1}, u16(pps.length), pps);
            byte[] avc1 = box("avc1", new byte[6], u16(1), new byte[16],
                    u16(size[0]), u16(size[1]), u32(0x00480000), u32(0x00480000), u32(0),
                    u16(1), new byte[32], u16(24), u16(0xffff), avcC);

            ByteArrayOutputStream stts = new ByteArrayOutputStream();
            ByteArrayOutputStream ctts = new ByteArrayOutputStream();
            ByteArrayOutputStream stsz = new ByteArrayOutputStream();
            ByteArrayOutputStream stss = new ByteArrayOutputStream();
            int keys = 0;
            for (int i = 0; i < video.size(); i++) {
                Sample s = video.get(i);
                stts.write(u32(1));
                stts.write(u32((int) deltas[i]));
                ctts.write(u32(1));
                ctts.write(u32((int) Math.max(0, s.pts - s.dts)));
                stsz.write(u32(s.data.length));
                if (s.key) {
                    stss.write(u32(i + 1));
                    keys++;
                }
            }
            int n = video.size();
            byte[] stbl = box("stbl",
                    box("stsd", u32(0), u32(1), avc1),
                    box("stts", u32(0), u32(n), stts.toByteArray()),
                    box("ctts", u32(0), u32(n), ctts.toByteArray()),
                    box("stss", u32(0), u32(keys), stss.toByteArray()),
                    box("stsc", u32(0), u32(1), u32(1), u32(n), u32(1)),
                    box("stsz", u32(0), u32(0), u32(n), stsz.toByteArray()),
                    box("stco", u32(0), u32(1), u32(videoOffset)));
            moov.write(trak(1, 90000, videoDuration, movieDuration, "vide",
                    box("vmhd", u32(1), new byte[8]), stbl, size[0], size[1]));
        }
        if (!frames.isEmpty()) {
            byte[] asc = {
                (byte) ((profile << 3) | (rateIndex >> 1)),
                (byte) (((rateIndex & 1) << 7) | (channels << 3))
            };
            byte[] esds = box("esds", u32(0),
                    new byte[] {3, 25, 0, 0, 0, 4, 17, 0x40, 0x15, 0, 0x06, 0},
                    u32(128000), u32(128000), new byte[] {5, 2}, asc, new byte[] {6, 1, 2});
            byte[] mp4a = box("mp4a", new byte[6], u16(1), new byte[8], u16(channels), u16(16),
                    u32(0), u32(rate << 16), esds);
            ByteArrayOutputStream stsz = new ByteArrayOutputStream();
            for (int[] f : frames) {
                stsz.write(u32(f[1]));
            }
            int n = frames.size();
            byte[] stbl = box("stbl",
                    box("stsd", u32(0), u32(1), mp4a),
                    box("stts", u32(0), u32(1), u32(n), u32(1024)),
                    box("stsc", u32(0), u32(1), u32(1), u32(n), u32(1)),
                    box("stsz", u32(0), u32(0), u32(n), stsz.toByteArray()),
                    box("stco", u32(0), u32(1), u32(audioOffset)));
            moov.write(trak(2, rate, audioDuration, movieDuration, "soun",
                    box("smhd", u32(0), u32(0)), stbl, 0, 0));
        }
        return box("moov", moov.toByteArray());
    }

    private static byte[] trak(int id, int timescale, long duration, long movieDuration,
            String handler, byte[] mediaHeader, byte[] stbl, int width, int height)
            throws IOException {
        byte[] tkhd = box("tkhd", u32(7), u32(0), u32(0), u32(id), u32(0),
                u32((int) movieDuration), new byte[8], u16(0), u16(0),
                u16(width == 0 ? 0x0100 : 0), u16(0), matrix(),
                u32(width << 16), u32(height << 16));
        byte[] mdhd = box("mdhd", u32(0), u32(0), u32(0), u32(timescale), u32((int) duration),
                u16(0x55c4), u16(0));
        byte[] hdlr = box("hdlr", u32(0), u32(0), str(handler), new byte[13]);
        byte[] dinf = box("dinf", box("dref", u32(0), u32(1), box("url ", u32(1))));
        return box("trak", tkhd,
                box("mdia", mdhd, hdlr, box("minf", mediaHeader, dinf, stbl)));
    }

    /** SPSから映像の幅と高さを読む。 */
    private static int[] spsSize(byte[] nal) {
        ByteArrayOutputStream rbsp = new ByteArrayOutputStream();
        for (int i = 1; i < nal.length; i++) {
            if (i >= 3 && nal[i] == 3 && nal[i - 1] == 0 && nal[i - 2] == 0) {
                continue;
            }
            rbsp.write(nal[i]);
        }
        Bits b = new Bits(rbsp.toByteArray());
        int profile = b.read(8);
        b.read(16);
        b.ue();
        int chroma = 1;
        if (profile >= 100) {
            chroma = b.ue();
            if (chroma == 3) {
                b.read(1);
            }
            b.ue();
            b.ue();
            b.read(1);
            if (b.read(1) == 1) {
                for (int i = 0; i < (chroma == 3 ? 12 : 8); i++) {
                    if (b.read(1) == 1) {
                        int last = 8;
                        int next = 8;
                        for (int j = 0; j < (i < 6 ? 16 : 64); j++) {
                            if (next != 0) {
                                next = (last + b.se() + 256) % 256;
                            }
                            last = next == 0 ? last : next;
                        }
                    }
                }
            }
        }
        b.ue();
        int pocType = b.ue();
        if (pocType == 0) {
            b.ue();
        } else if (pocType == 1) {
            b.read(1);
            b.se();
            b.se();
            int n = b.ue();
            for (int i = 0; i < n; i++) {
                b.se();
            }
        }
        b.ue();
        b.read(1);
        int width = (b.ue() + 1) * 16;
        int heightUnits = b.ue() + 1;
        int frameOnly = b.read(1);
        int height = (2 - frameOnly) * heightUnits * 16;
        if (frameOnly == 0) {
            b.read(1);
        }
        b.read(1);
        if (b.read(1) == 1) {
            int cropX = chroma == 1 || chroma == 2 ? 2 : 1;
            int cropY = (chroma == 1 ? 2 : 1) * (2 - frameOnly);
            width -= (b.ue() + b.ue()) * cropX;
            height -= (b.ue() + b.ue()) * cropY;
        }
        return new int[] {width, height};
    }

    private static final class Bits {
        private final byte[] d;
        private int pos;

        Bits(byte[] d) {
            this.d = d;
        }

        int read(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int bit = pos < d.length * 8 ? (d[pos >> 3] >> (7 - (pos & 7))) & 1 : 1;
                v = (v << 1) | bit;
                pos++;
            }
            return v;
        }

        int ue() {
            int zeros = 0;
            while (read(1) == 0 && zeros < 31) {
                zeros++;
            }
            return (1 << zeros) - 1 + read(zeros);
        }

        int se() {
            int v = ue();
            return (v & 1) == 1 ? (v + 1) / 2 : -(v / 2);
        }
    }

    private static byte[] box(String type, byte[]... parts) throws IOException {
        int size = 8;
        for (byte[] p : parts) {
            size += p.length;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(size);
        out.write(u32(size));
        out.write(str(type));
        for (byte[] p : parts) {
            out.write(p);
        }
        return out.toByteArray();
    }

    private static byte[] matrix() throws IOException {
        ByteArrayOutputStream m = new ByteArrayOutputStream();
        int[] v = {0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000};
        for (int x : v) {
            m.write(u32(x));
        }
        return m.toByteArray();
    }

    private static byte[] u32(int v) {
        return new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    private static byte[] u16(int v) {
        return new byte[] {(byte) (v >>> 8), (byte) v};
    }

    private static byte[] str(String s) throws IOException {
        return s.getBytes("US-ASCII");
    }
}
