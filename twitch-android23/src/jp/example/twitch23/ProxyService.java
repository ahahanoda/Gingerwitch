package jp.example.twitch23;

import java.io.IOException;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** 外部プレイヤー再生中もプロキシが終了させられないようにするサービス。 */
public class ProxyService extends Service {

    static final int PORT = 18723;
    static final String EXTRA_URL = "url";

    private HlsProxy proxy;

    static String localUrl() {
        return "http://127.0.0.1:" + PORT + "/live.m3u8";
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        if (url == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (proxy != null) {
            proxy.shutdown();
            proxy = null;
        }
        try {
            Http.init(getResources().openRawResource(R.raw.cacert));
            proxy = new HlsProxy(url, PORT);
            proxy.start();
        } catch (IOException e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification n = new Notification(android.R.drawable.ic_media_play,
                "Twitch23 中継中", System.currentTimeMillis());
        n.setLatestEventInfo(this, "Twitch23", "外部プレイヤーへ中継中",
                PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0));
        startForeground(1, n);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (proxy != null) {
            proxy.shutdown();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
