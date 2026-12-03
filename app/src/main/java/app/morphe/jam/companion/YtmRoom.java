package app.morphe.jam.companion;

import java.net.URI;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** An internet room shared by desktop ytm-rs and paired Morphe players. */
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
  private final LongSupplier monotonic;
  private final InternetPlayback playback = new InternetPlayback();
  private boolean guest;
  private String member;
  private int peers;
  private final CountDownLatch handshake = new CountDownLatch(1);
  private String failure;
  private long serverOffset;
  private String code;
  private WebSocket socket;
  private boolean ready, closed;
  private String lastQueue, lastVideo, lastStatus;
  private long sentAt, lastPosition, observedPosition;
  private boolean lastPlaying;

  YtmRoom(Listener listener) {
    this(listener, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
  }

  YtmRoom(Listener listener, LongSupplier monotonic) {
    this.listener = listener;
    this.monotonic = monotonic;
  }

  static String relayBase(String input) {
    URI uri = URI.create(input.trim());
    if (!"wss".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
        uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null ||
        !(uri.getPath().isEmpty() || "/".equals(uri.getPath())) || uri.getPort() > 65535 ||
        uri.getPort() == 0) throw new IllegalArgumentException("Enter a wss:// relay address");
    return "wss://" + uri.getRawAuthority();
  }

  static boolean isVideo(String id) { return VIDEO.matcher(id).matches(); }

  static String normalizeCode(String input) {
    if (input == null) return null;
    input = input.trim();
    for (String prefix : new String[]{"morphejam://room/", "ytm-rs://jam/",
        "https://grapedjuice.github.io/ytm-rs/jam/?c="}) {
      if (input.startsWith(prefix)) {
        input = input.substring(prefix.length());
        break;
      }
    }
    String value = input.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    if (value.length() != 6) return null;
    for (int i = 0; i < 6; i++) if (ALPHABET.indexOf(value.charAt(i)) < 0) return null;
    return value;
  }

  synchronized void join(String relay, String invite) {
    code = normalizeCode(invite);
    if (code == null) {
      finish("Enter a valid six-character internet room code.");
      return;
    }
    guest = true;
    open(relay);
  }

  synchronized String inviteCode() { return ready && !closed && !guest ? code : null; }

  synchronized boolean matches(String requested) {
    return !closed && (requested == null ? !guest : guest && requested.equals(code));
  }

  String awaitWelcome() throws InterruptedException {
    if (!handshake.await(12, TimeUnit.SECONDS)) {
      synchronized (this) {
        if (!ready) finish("The relay timed out. Try again.");
      }
    }
    synchronized (this) { return failure; }
  }

  synchronized JSONObject describe(JSONObject session, String status) throws JSONException {
    return session.put("role", guest ? "Internet listener" : "Host")
        .put("transport", "Internet").put("message", status)
        .put("peers", peers).put("allowGuestEdits", false);
  }

  private void countMembers(JSONObject frame) {
    JSONArray members = frame.optJSONArray("members");
    if (members != null) peers = Math.max(0, members.length() - 1);
  }

  synchronized boolean isGuest() { return guest && !closed; }

  synchronized void connect(String relay) {
    StringBuilder value = new StringBuilder(6);
    for (int i = 0; i < 6; i++) value.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
    code = value.toString();
    open(relay);
  }

  private void open(String relay) {
    try {
      String url = relayBase(relay) + "/jam/" + code + "?create=" + (guest ? "0" : "1") + "&name=Morphe&v=1";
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
          member = msg.getString("you");
          countMembers(msg);
          if (guest) {
            if (member.equals(msg.getString("host"))) {
              finish("This room no longer has a host.");
              return;
            }
            serverOffset = msg.getLong("now") - monotonic.getAsLong();
            receiveClock(msg.optJSONObject("state"));
            receiveClock(msg.optJSONObject("tick"));
            ready = true;
            handshake.countDown();
            show("Connected. Waiting for playback…");
            break;
          }
          if (!member.equals(msg.getString("host"))) {
            finish("The relay did not grant hosting. Start another room.");
            return;
          }
          ws.send("{\"t\":\"control\",\"on\":false,\"queue\":false}");
          ready = true;
          handshake.countDown();
          show("Play a song in Morphe Music.");
          break;
        case "state":
        case "tick":
          if (guest && ready) receiveClock(msg);
          break;
        case "members":
          countMembers(msg);
          if (guest && ready && member.equals(msg.getString("host"))) {
            guest = false;
            ws.send("{\"t\":\"control\",\"on\":false,\"queue\":false}");
            show("The previous host left. This phone now hosts the room.");
          }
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
    failure = why;
    handshake.countDown();
    if (socket != null) socket.close(1000, null);
    listener.ended(this, why);
  }

  synchronized void end() {
    if (closed) return;
    if (ready) socket.send(guest ? "{\"t\":\"bye\"}" : "{\"t\":\"end\"}");
    finish("The room has ended.");
  }

  private void show(String info) {
    String status = "Room " + code + "\n" + info;
    if (!status.equals(lastStatus)) listener.status(this, status);
    lastStatus = status;
  }

  private void receiveClock(JSONObject sample) throws JSONException {
    long now = monotonic.getAsLong();
    playback.update(sample, now + serverOffset, now);
  }

  synchronized JSONObject follow(JSONObject local, long now) throws JSONException {
    if (!ready || closed || !guest) return null;
    JSONObject action = playback.next(local, now);
    show(playback.message());
    return action;
  }

  synchronized void playerError(String reason) {
    if (!closed && guest) show("Morphe Music: " + reason);
  }

  synchronized void unavailable() {
    if (!ready || closed) return;
    if (guest) {
      show("Open the paired Morphe Music player to listen.");
      return;
    }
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
    if (guest) return;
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
    show("Join in Jam Layer or in ytm-rs under Listen together.");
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
