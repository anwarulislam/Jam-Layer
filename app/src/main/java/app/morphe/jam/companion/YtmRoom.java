package app.morphe.jam.companion;

import java.net.URI;
import java.security.SecureRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One phone-hosted ytm-rs v1 session. Morphe remains the source of playback state. */
final class YtmRoom extends WebSocketListener {
  static final String DEFAULT_RELAY = "wss://ytm-rs-jam.grapedjuice.workers.dev";
  private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
  private static final Pattern VIDEO = Pattern.compile("[A-Za-z0-9_-]{11}");
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
      .pingInterval(20, TimeUnit.SECONDS).followRedirects(false).build();

  interface Listener {
    void status(YtmRoom source, String text);
    void ended(YtmRoom source, String reason);
  }

  private final Listener listener;
  private String code;
  private WebSocket socket;
  private boolean ready, closed;
  private String lastQueue, lastVideo, lastStatus;
  private long sentAt, lastPosition, observedPosition;
  private boolean lastPlaying;

  YtmRoom(Listener listener) {
    this.listener = listener;
  }

  static String relayBase(String input) {
    URI uri = URI.create(input.trim());
    if (!"wss".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
        uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null ||
        !(uri.getPath().isEmpty() || "/".equals(uri.getPath())) || uri.getPort() > 65535 ||
        uri.getPort() == 0) throw new IllegalArgumentException("Enter a wss:// relay address");
    return "wss://" + uri.getRawAuthority();
  }

  synchronized void connect(String relay) {
    try {
      StringBuilder value = new StringBuilder(6);
      for (int i = 0; i < 6; i++) value.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
      code = value.toString();
      String url = relayBase(relay) + "/jam/" + code + "?create=1&name=Morphe&v=1";
      socket = CLIENT.newWebSocket(new Request.Builder().url(url).build(), this);
    } catch (IllegalArgumentException e) {
      finish("Invalid relay address. Check the relay in Jam Layer.");
    }
  }

  @Override public synchronized void onMessage(WebSocket ws, String text) {
    if (closed || "pong".equals(text)) return;
    try {
      JSONObject msg = new JSONObject(text);
      switch (msg.getString("t")) {
        case "welcome":
          if (!msg.getString("you").equals(msg.getString("host"))) {
            finish("The relay did not grant hosting. Start another room.");
            return;
          }
          ws.send("{\"t\":\"control\",\"on\":false,\"queue\":false}");
          ready = true;
          show("Play a song in Morphe Music.");
          break;
        case "error":
          finish("Relay: " + msg.optString("code", "error") + ". Start another room.");
          break;
        case "ended":
          finish("The room has ended.");
          break;
        default:
          // Membership notices and guest requests do not change the phone's player.
      }
    } catch (JSONException e) {
      finish("The relay sent an invalid room message.");
    }
  }

  @Override public synchronized void onFailure(WebSocket ws, Throwable error, Response response) {
    finish("Lost the relay connection. Start a new room to host again.");
  }

  @Override public synchronized void onClosing(WebSocket ws, int code, String reason) {
    ws.close(1000, null);
    finish("The relay closed the room. Start another room to reconnect.");
  }

  private void finish(String why) {
    if (closed) return;
    closed = true;
    if (socket != null) socket.close(1000, null);
    listener.ended(this, why);
  }

  synchronized void end() {
    if (closed) return;
    if (ready) socket.send("{\"t\":\"end\"}");
    finish("The room has ended.");
  }

  private void show(String info) {
    String status = "Room " + code + "\n" + info;
    if (!status.equals(lastStatus)) listener.status(this, status);
    lastStatus = status;
  }

  synchronized void unavailable() {
    if (!ready || closed) return;
    if (lastVideo != null && lastPlaying) {
      // Stop guests from running ahead while the phone's player is unavailable.
      try {
        sendTick(lastVideo, observedPosition, false);
      } catch (JSONException ignored) {}
    }
    lastQueue = null;
    lastPlaying = false;
    show("Waiting for local playback in Morphe Music.");
  }

  synchronized void publish(JSONObject snapshot, long now) throws JSONException {
    if (!ready || closed) return;
    JSONObject state = state(snapshot, now);
    if (state == null) {
      unavailable();
      return;
    }
    String vid = state.getString("vid");
    long pos = state.getLong("pos");
    observedPosition = pos;
    boolean playing = state.getBoolean("playing");
    String queue = state.getJSONArray("queue").toString();
    String signature = state.getInt("index") + "|" + queue;
    boolean changed = !signature.equals(lastQueue) || !vid.equals(lastVideo);
    long expected = lastPosition + (lastPlaying ? now - sentAt : 0);
    if (changed) {
      socket.send(state.toString());
    } else if (playing != lastPlaying || Math.abs(pos - expected) > 750 ||
               (playing && now - sentAt >= 15000)) {
      sendTick(vid, pos, playing);
    } else {
      return;
    }
    lastQueue = signature;
    lastVideo = vid;
    lastPosition = pos;
    lastPlaying = playing;
    sentAt = now;
    show("Enter this code in ytm-rs under Listen together.");
  }

  private void sendTick(String vid, long pos, boolean playing) throws JSONException {
    socket.send(new JSONObject().put("t", "tick").put("vid", vid)
        .put("pos", pos).put("playing", playing).toString());
  }

  static JSONObject state(JSONObject snapshot, long now) throws JSONException {
    JSONObject clock = snapshot.optJSONObject("clock");
    JSONArray items = snapshot.optJSONArray("items");
    if (!snapshot.optBoolean("ok") || items == null || clock == null ||
        !clock.has("playing") || !clock.has("position")) return null;
    String vid = clock.optString("videoId");
    if (!VIDEO.matcher(vid).matches()) return null;
    int current = -1;
    for (int i = 0; i < items.length(); i++) {
      if (items.getJSONObject(i).optBoolean("current")) {
        current = i;
        break;
      }
    }
    // Clock and queue update at different times during track transitions.
    if (current < 0 || !vid.equals(items.getJSONObject(current).optString("videoId"))) return null;
    JSONArray queue = new JSONArray();
    int index = 0;
    for (int i = Math.max(0, current - 20); i < Math.min(items.length(), current + 51); i++) {
      JSONObject row = items.getJSONObject(i);
      String id = row.optString("videoId");
      if (!VIDEO.matcher(id).matches()) continue;
      JSONArray artists = new JSONArray();
      String artist = row.optString("artist");
      if (!artist.isEmpty()) artists.put(new JSONObject().put("name", artist));
      if (i == current) index = queue.length();
      queue.put(new JSONObject().put("id", id).put("title", row.optString("title", id))
          .put("artists", artists).put("thumbs", new JSONArray()));
    }
    boolean playing = clock.getBoolean("playing");
    long position = Math.max(0, clock.getLong("position"));
    if (playing) position += (long)(Math.max(0, now - clock.optLong("sampledAt", now)) *
        clock.optDouble("speed", 1));
    long duration = clock.optLong("duration");
    if (duration > 0) position = Math.min(position, duration);
    return new JSONObject().put("t", "state").put("queue", queue).put("index", index)
        .put("by", new JSONObject()).put("vid", vid).put("pos", position).put("playing", playing);
  }
}
