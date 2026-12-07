package jp.example.twitch23;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import org.json.JSONException;
import org.json.JSONObject;

/** ログイン名から、再生する1本のメディアプレイリストURLを求める。 */
public final class TwitchApi {

    private static final String CLIENT_ID = "kimne78kx3ncx6brgo4mv6wki5h1ko";

    private static final String QUERY =
            "query($login: String!) { streamPlaybackAccessToken(channelName: $login, "
            + "params: {platform: \"web\", playerBackend: \"mediaplayer\", "
            + "playerType: \"embed\"}) { value signature } }";

    private TwitchApi() { }

    public static String resolve(String login, boolean audioOnly)
            throws IOException, JSONException {
        JSONObject body = new JSONObject();
        body.put("query", QUERY);
        body.put("variables", new JSONObject().put("login", login));

        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Client-ID", CLIENT_ID);
        headers.put("Content-Type", "application/json");

        JSONObject res = new JSONObject(new String(Http.request(
                "https://gql.twitch.tv/gql",
                body.toString().getBytes("UTF-8"), headers), "UTF-8"));
        if (res.has("errors")) {
            throw new IOException("Twitch API: "
                    + res.getJSONArray("errors").getJSONObject(0).optString("message"));
        }
        JSONObject data = res.getJSONObject("data");
        if (data.isNull("streamPlaybackAccessToken")) {
            throw new IOException("配信者が見つかりません: " + login);
        }
        JSONObject token = data.getJSONObject("streamPlaybackAccessToken");

        String usher = "https://usher.ttvnw.net/api/v2/channel/hls/" + login + ".m3u8"
                + "?platform=web&p=" + new Random().nextInt(999999)
                + "&allow_source=true&allow_audio_only=true"
                + "&playlist_include_framerate=true&supported_codecs=h264"
                + "&sig=" + URLEncoder.encode(token.getString("signature"), "UTF-8")
                + "&token=" + URLEncoder.encode(token.getString("value"), "UTF-8");
        String master;
        try {
            master = Http.getString(usher);
        } catch (Http.StatusException e) {
            if (e.code == 404) {
                throw new IOException("現在配信していません: " + login);
            }
            throw e;
        }
        return Hls.pickVariant(master, usher, audioOnly);
    }
}
