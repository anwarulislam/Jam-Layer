package app.morphe.jam.companion;

import java.net.URI;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.ArrayDeque;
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
  static final String DEFAULT_RELAY = "wss://ytm-rs-session-playback.anwaarulislaam.workers.dev";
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
  private boolean guest, control, queueEdits, sessionPlayback;
  private String hostMember;
  private JSONArray sharedQueue = new JSONArray(), nativeItems = new JSONArray();
  private final ArrayDeque<JSONObject> requests = new ArrayDeque<>();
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

  static final String CODE_HINT = "Enter the six-character code or its eight-character JM form.";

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
    String value = compactCode(input);
    if (value.length() == 8 && value.startsWith("JM")) value = value.substring(2);
    return validateKey(value);
  }

  static String bareCode(String input) {
    if (input == null) return null;
    return validateKey(compactCode(input));
  }

  private static String compactCode(String input) {
    return input.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
  }

  static String displayCode(String key) {
    return "JM" + key.substring(0, 2) + "-" + key.substring(2);
  }

  private static String validateKey(String value) {
    if (value.length() != 6) return null;
    for (int i = 0; i < 6; i++) if (ALPHABET.indexOf(value.charAt(i)) < 0) return null;
    return value;
  }

  synchronized void join(String relay, String invite) {
    code = normalizeCode(invite);
    if (code == null) {
      finish(CODE_HINT);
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

  synchronized String membershipLabel() {
    if (!ready || closed) return null;
    return (guest ? "Joined Jam " : "Hosting Jam ") + displayCode(code);
  }

  synchronized JSONObject describe(JSONObject session, String status) throws JSONException {
    return session.put("role", guest ? "Internet listener" : "Host")
        .put("transport", "Internet").put("membership", membershipLabel())
        .put("sessionHostPlayback", ready && !closed && !guest && lastVideo != null)
        .put("sessionPlayback", guest && sessionPlayback).put("message", status)
        .put("peers", peers).put("allowGuestEdits", control).put("allowQueueEdits", queueEdits);
  }

  private void countMembers(JSONObject frame) {
    JSONArray members = frame.optJSONArray("members");
    if (members != null) peers = Math.max(0, members.length() - 1);
  }

  synchronized boolean isGuest() { return guest && !closed; }

  static String newCode() {
    StringBuilder value = new StringBuilder(6);
    for (int i = 0; i < 6; i++) value.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
    return value.toString();
  }

  synchronized void connect(String relay) {
    code = newCode();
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
          hostMember = msg.getString("host");
          countMembers(msg);
          if (guest) {
            if (member.equals(msg.getString("host"))) {
              finish("This room no longer has a host.");
              return;
            }
            readPermissions(msg);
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
          setPermissions(false);
          ready = true;
          handshake.countDown();
          show("Play a song in Morphe Music.");
          break;
        case "state":
        case "tick":
          if (guest && ready) receiveClock(msg);
          break;
        case "members":
          if (!msg.getString("host").equals(hostMember)) {
            hostMember = msg.getString("host");
            sessionPlayback = false;
          }
          countMembers(msg);
          if (guest && ready && member.equals(msg.getString("host"))) {
            guest = false;
            setPermissions(false);
            show("The previous host left. This phone now hosts the room.");
          }
          break;
        case "control":
          if (guest) readPermissions(msg);
          break;
        case "req":
          JSONObject cmd = msg.optJSONObject("cmd");
          if (cmd != null && ready && !guest && permits(cmd) && requests.size() < 32) {
            if ("jump".equals(cmd.optString("k"))) {
              JSONObject row = nativeItems.optJSONObject(cmd.optInt("index", -1));
              if (row == null) break;
              cmd.put("nativeItem", row);
            }
            requests.addLast(cmd);
          }
          break;
        case "error":
          if (ready && ("denied".equals(msg.optString("code")) || "rate".equals(msg.optString("code")) ||
              "bad".equals(msg.optString("code")))) {
            show(msg.optString("msg", "The relay declined the request."));
            break;
          }
          finish("Relay: " + msg.optString("code", "error") + ". Start another room.");
          break;
        case "ended":
          finish("The room has ended.");
          break;
        default:
          // Ignore unrecognized protocol extensions.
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
    String status = (guest && ready ? membershipLabel() : "Room " + displayCode(code)) + "\nShort code: " + code + "\n" + info;
    if (!status.equals(lastStatus)) listener.status(this, status);
    lastStatus = status;
  }

  private void readPermissions(JSONObject frame) {
    boolean granted = frame.optBoolean("on", frame.optBoolean("control"));
    if (granted != control) playback.resetControls();
    control = granted;
    queueEdits = frame.optBoolean("queue", true);
  }

  private boolean permits(JSONObject command) {
    if (InternetCommands.sessionPlay(command)) return control && queueEdits && (!guest || sessionPlayback);
    return InternetCommands.queueEdit(command) ? queueEdits : control;
  }

  synchronized boolean setPermissions(boolean allow) throws JSONException {
    if (closed || guest || socket == null || member == null) return false;
    if (!socket.send(new JSONObject().put("t", "control").put("on", allow).put("queue", allow).toString())) return false;
    control = queueEdits = allow;
    if (!allow) requests.clear();
    return true;
  }

  synchronized JSONObject takePlayerCommand(JSONObject local) throws JSONException {
    if (closed || guest || requests.isEmpty()) return null;
    JSONObject cmd = requests.removeFirst();
    return permits(cmd) ? InternetCommands.forPlayer(cmd, local) : null;
  }

  synchronized String sendGuestEdit(JSONObject edit) throws JSONException {
    if (closed || !ready || !guest) return "The internet room is unavailable.";
    JSONObject cmd = InternetCommands.request(edit, sharedQueue);
    if (cmd == null) return "This action is unavailable for the shared queue.";
    if (!permits(cmd)) return "The host has locked this control.";
    return sendRequest(cmd) ? null : "The relay connection closed.";
  }

  private boolean sendRequest(JSONObject cmd) throws JSONException {
    return permits(cmd) && socket.send(new JSONObject().put("t", "req").put("cmd", cmd).toString());
  }

  private void receiveClock(JSONObject sample) throws JSONException {
    if (sample != null && sample.optJSONArray("queue") != null) {
      sharedQueue = sample.getJSONArray("queue");
      sessionPlayback = sample.optBoolean("sessionPlayback");
      playback.sessionPlayback = sessionPlayback;
    }
    long now = monotonic.getAsLong();
    playback.update(sample, now + serverOffset, now);
  }

  synchronized JSONObject follow(JSONObject local, long now) throws JSONException {
    if (!ready || closed || !guest) return null;
    JSONObject action = playback.next(local, now, sharedQueue, queueEdits, control ? this::sendRequest : null);
    show(playback.message());
    return action;
  }

  synchronized void playerError(String reason) {
    if (!closed) show("Morphe Music: " + reason);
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
    JSONArray rows = new JSONArray();
    JSONObject state = state(snapshot, now, rows);
    if (state == null) {
      unavailable();
      return;
    }
    String vid = state.getString("vid");
    long pos = state.getLong("pos");
    observedPosition = pos;
    boolean playing = state.getBoolean("playing");
    String queue = state.getJSONArray("queue").toString();
    String signature = state.getInt("index") + "|" + state.optBoolean("sessionSource") + "|" + queue;
    boolean changed = !signature.equals(lastQueue) || !vid.equals(lastVideo);
    long expected = lastPosition + (lastPlaying ? now - sentAt : 0);
    nativeItems = rows;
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
    return state(snapshot, now, new JSONArray());
  }

  private static JSONObject state(JSONObject snapshot, long now, JSONArray rows) throws JSONException {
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
      rows.put(new JSONObject().put("id", row.optString("id")).put("videoId", id));
      queue.put(new JSONObject().put("id", id).put("title", row.optString("title", id))
          .put("artists", artists).put("thumbs", new JSONArray()));
    }
    boolean playing = clock.getBoolean("playing");
    long position = Math.max(0, clock.getLong("position"));
    if (playing) position += (long)(Math.max(0, now - clock.optLong("sampledAt", now)) *
        clock.optDouble("speed", 1));
    long duration = clock.optLong("duration");
    if (duration > 0) position = Math.min(position, duration);
    return new JSONObject().put("t", "state").put("sessionSource", snapshot.optBoolean("sessionPlayback")).put("queue", queue).put("index", index)
        .put("by", new JSONObject()).put("vid", vid).put("pos", position).put("playing", playing);
  }
}
