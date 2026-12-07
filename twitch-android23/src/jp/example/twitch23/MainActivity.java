package jp.example.twitch23;

import java.io.File;
import java.util.LinkedList;
import java.util.Locale;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.VideoView;

public class MainActivity extends Activity implements ChunkFeeder.Listener {

    private final Handler ui = new Handler();
    private final LinkedList<File> queue = new LinkedList<File>();

    private EditText loginView;
    private CheckBox audioOnlyView;
    private TextView statusView;
    private VideoView videoView;

    private ChunkFeeder feeder;
    private File playing;
    private String endMessage;
    /** 停止や再実行のたびに増やし、古い非同期処理の結果を捨てる。 */
    private int generation;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        loginView = (EditText) findViewById(R.id.login);
        audioOnlyView = (CheckBox) findViewById(R.id.audio_only);
        statusView = (TextView) findViewById(R.id.status);
        videoView = (VideoView) findViewById(R.id.video);
        loginView.setText(getPreferences(MODE_PRIVATE).getString("login", ""));

        findViewById(R.id.play).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                start(false);
            }
        });
        findViewById(R.id.external).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                start(true);
            }
        });
        findViewById(R.id.stop).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopAll();
                stopService(new Intent(MainActivity.this, ProxyService.class));
                statusView.setText("停止しました");
            }
        });

        videoView.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            public void onCompletion(MediaPlayer mp) {
                playNext();
            }
        });
        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer mp, int what, int extra) {
                playNext();
                statusView.setText("再生エラー " + what + "/" + extra
                        + "（音声のみ、または外部プレイヤーを試してください）");
                return true;
            }
        });

        // 前回の残りを掃除
        File[] old = getCacheDir().listFiles();
        if (old != null) {
            for (File f : old) {
                if (f.getName().startsWith("chunk")) {
                    f.delete();
                }
            }
        }
    }

    private void start(final boolean external) {
        final String login = loginView.getText().toString().trim().toLowerCase(Locale.US);
        if (!login.matches("[a-z0-9_]{1,25}")) {
            statusView.setText("配信者IDは半角英数字と _ で入力してください");
            return;
        }
        getPreferences(MODE_PRIVATE).edit().putString("login", login).commit();
        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(loginView.getWindowToken(), 0);
        stopAll();
        stopService(new Intent(this, ProxyService.class));
        statusView.setText("接続中…（初回は時間がかかります）");

        final int mine = generation;
        final boolean audioOnly = audioOnlyView.isChecked();
        new Thread() {
            @Override
            public void run() {
                String url = null;
                String error = null;
                try {
                    Http.init(getResources().openRawResource(R.raw.cacert));
                    url = TwitchApi.resolve(login, audioOnly);
                } catch (Exception e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final String result = url;
                final String message = error;
                ui.post(new Runnable() {
                    public void run() {
                        if (mine != generation) {
                            return;
                        }
                        if (result == null) {
                            statusView.setText("エラー: " + message);
                        } else if (external) {
                            openExternal(result);
                        } else {
                            startPlayback(result);
                        }
                    }
                });
            }
        }.start();
    }

    private void startPlayback(String url) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        statusView.setText("バッファ中…（約10秒）");
        feeder = new ChunkFeeder(url, getCacheDir(), this);
        feeder.start();
    }

    private void openExternal(String url) {
        Intent service = new Intent(this, ProxyService.class);
        service.putExtra(ProxyService.EXTRA_URL, url);
        startService(service);

        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(Uri.parse(ProxyService.localUrl()), "video/*");
        try {
            startActivity(Intent.createChooser(view, "プレイヤーを選択"));
            statusView.setText("中継中: " + ProxyService.localUrl());
        } catch (ActivityNotFoundException e) {
            statusView.setText("再生できるアプリがありません");
        }
    }

    public void onChunk(final ChunkFeeder source, final File mp4) {
        ui.post(new Runnable() {
            public void run() {
                if (source != feeder) {
                    mp4.delete();
                    return;
                }
                queue.add(mp4);
                // 遅れが溜まったら古いものを捨てて追いつく
                while (queue.size() > 3) {
                    queue.removeFirst().delete();
                }
                if (playing == null) {
                    playNext();
                }
            }
        });
    }

    public void onEnd(final ChunkFeeder source, final String message) {
        ui.post(new Runnable() {
            public void run() {
                if (source == feeder) {
                    endMessage = message;
                    if (playing == null && queue.isEmpty()) {
                        statusView.setText(message);
                    }
                }
            }
        });
    }

    private void playNext() {
        if (playing != null) {
            playing.delete();
        }
        playing = queue.poll();
        if (playing == null) {
            if (feeder != null) {
                statusView.setText(endMessage != null ? endMessage : "バッファ中…");
            }
            return;
        }
        statusView.setText("再生中");
        videoView.setVideoPath(playing.getAbsolutePath());
        videoView.start();
    }

    private void stopAll() {
        generation++;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (feeder != null) {
            feeder.shutdown();
            feeder = null;
        }
        endMessage = null;
        videoView.stopPlayback();
        for (File f : queue) {
            f.delete();
        }
        queue.clear();
        if (playing != null) {
            playing.delete();
            playing = null;
        }
    }

    @Override
    protected void onStop() {
        // アプリ内再生は画面を離れたら止める(外部再生のサービスは継続)
        if (feeder != null) {
            stopAll();
            statusView.setText("停止しました");
        } else {
            generation++; // 接続中に画面を離れた場合は結果を捨てる
        }
        super.onStop();
    }
}
