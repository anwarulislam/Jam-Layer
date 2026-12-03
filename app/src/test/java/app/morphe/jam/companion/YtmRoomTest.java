package app.morphe.jam.companion;

import static org.junit.Assert.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;

public class YtmRoomTest {
  private static final String VIDEO = "abcdefghijk";

  private static JSONObject snapshot(String vid, long pos, boolean playing) throws Exception {
    JSONObject row = new JSONObject().put("videoId", vid).put("title", "Test song")
        .put("artist", "Test artist");
    return new JSONObject().put("ok", true)
        .put("clock", new JSONObject().put("videoId", vid).put("position", pos)
            .put("playing", playing).put("sampledAt", 5000))
        .put("items", new JSONArray().put(new JSONObject().put("videoId", "invalid"))
            .put(new JSONObject(row.toString())).put(row.put("current", true)));
  }

  @Test public void preservesDuplicateQueueRowsAndTranslatesClockToMilliseconds() throws Exception {
    JSONObject state = YtmRoom.state(snapshot(VIDEO, 1400, true), 5050);
    assertEquals(1450, state.getLong("pos"));
    assertEquals(1, state.getInt("index"));
    assertEquals(2, state.getJSONArray("queue").length());
    JSONObject current = state.getJSONArray("queue").getJSONObject(1);
    assertEquals(VIDEO, current.getString("id"));
    assertEquals("Test artist", current.getJSONArray("artists").getJSONObject(0).getString("name"));
    assertEquals(1400, YtmRoom.state(snapshot(VIDEO, 1400, false), 6000).getLong("pos"));
  }

  @Test public void waitsForQueueAndClockToAgree() throws Exception {
    JSONObject sample = snapshot(VIDEO, 0, true);
    sample.getJSONObject("clock").put("videoId", "0123456789a");
    assertNull(YtmRoom.state(sample, 5000));
    sample.getJSONObject("clock").remove("position");
    assertNull(YtmRoom.state(sample, 5000));
  }

  @Test public void acceptsOnlySecureRelayOrigins() {
    assertEquals("wss://example.com:8443", YtmRoom.relayBase("wss://example.com:8443/"));
    for (String bad : new String[]{"ws://example.com", "wss://user@example.com",
        "wss://example.com/jam", "wss://example.com?code=foo"}) {
      assertThrows(IllegalArgumentException.class, () -> YtmRoom.relayBase(bad));
    }
  }

  private static YtmRoom observed(BlockingQueue<String> notices) {
    return new YtmRoom(new YtmRoom.Listener() {
      public void status(YtmRoom source, String text) { notices.offer(text); }
      public void ended(YtmRoom source, String why) { notices.offer(why); }
    });
  }

  @Test public void twoInternetCompanionsJoinFollowAndLeaveOverThePublicRelay() throws Exception {
    String relay = System.getenv("YTMRS_SMOKE_RELAY");
    Assume.assumeTrue(relay != null && !relay.isEmpty());
    BlockingQueue<String> hosts = new LinkedBlockingQueue<>(), guests = new LinkedBlockingQueue<>();
    YtmRoom host = observed(hosts), guest = observed(guests);
    try {
      host.connect(relay);
      String welcome = hosts.poll(15, TimeUnit.SECONDS);
      assertNotNull(welcome);
      String code = welcome.split("\\n")[0].substring("Room ".length());
      host.publish(snapshot(VIDEO, 20000, false), 5000);
      assertNull(guest.membershipLabel());
      guest.join(relay, code);
      String joined = guests.poll(15, TimeUnit.SECONDS);
      assertNotNull(joined);
      assertTrue(joined, joined.startsWith("Joined Jam " + code));
      assertEquals("Joined Jam " + code, guest.describe(new JSONObject(), "").getString("membership"));
      JSONObject local = InternetPlaybackTest.local(VIDEO, false, 0, VIDEO);
      JSONObject action = null;
      for (int i = 0; i < 50 && action == null; i++) {
        action = guest.follow(local, TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
        if (action == null) Thread.sleep(100);
      }
      assertNotNull(action);
      assertEquals("SEEK", action.getString("op"));
      assertEquals(20000, action.getLong("position"));
      guest.end();
      assertNull(guest.membershipLabel());

      // A second join succeeds after the first guest leaves. The host still owns the room.
      guests.clear();
      YtmRoom second = observed(guests);
      try {
        second.join(relay, code);
        String again = guests.poll(15, TimeUnit.SECONDS);
        assertNotNull(again);
        assertTrue(again, again.contains("Connected"));
        host.end();
        assertEquals("The room has ended.", guests.poll(15, TimeUnit.SECONDS));
      } finally { second.end(); }
    } finally {
      guest.end();
      host.end();
    }
  }

  @Test public void phoneFollowsDesktopProtocolHostAcrossTrackChanges() throws Exception {
    String relay = System.getenv("YTMRS_SMOKE_RELAY");
    Assume.assumeTrue(relay != null && !relay.isEmpty());
    java.security.SecureRandom random = new java.security.SecureRandom();
    String alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    StringBuilder code = new StringBuilder();
    for (int i = 0; i < 6; i++) code.append(alphabet.charAt(random.nextInt(alphabet.length())));
    OkHttpClient client = new OkHttpClient();
    BlockingQueue<String> frames = new LinkedBlockingQueue<>(), notices = new LinkedBlockingQueue<>();
    WebSocket host = client.newWebSocket(new Request.Builder().url(YtmRoom.relayBase(relay) +
        "/jam/" + code + "?create=1&name=DesktopTest&v=1").build(), new WebSocketListener() {
      @Override public void onMessage(WebSocket ws, String text) { frames.offer(text); }
    });
    YtmRoom phone = observed(notices);
    try {
      assertEquals("welcome", new JSONObject(frames.poll(20, TimeUnit.SECONDS)).getString("t"));
      JSONObject state = new JSONObject().put("t", "state").put("vid", VIDEO)
          .put("queue", new JSONArray().put(new JSONObject().put("id", VIDEO)
              .put("title", "Desktop track").put("artists", new JSONArray()).put("thumbs", new JSONArray())))
          .put("index", 0).put("pos", 32000).put("playing", false).put("by", new JSONObject());
      host.send(state.toString());
      phone.join(relay, YtmRoom.displayCode(code.toString()));
      String welcome = notices.poll(20, TimeUnit.SECONDS);
      assertNotNull(welcome);
      assertTrue(welcome, welcome.contains("Connected"));
      JSONObject local = InternetPlaybackTest.local(VIDEO, false, 0, VIDEO);
      JSONObject seek = awaitAction(phone, local, "SEEK");
      assertEquals(32000, seek.getLong("position"));
      // Drive the same SNAPSHOT/follow path as an official Morphe guest with no custom patch.
      host.send("{\"t\":\"control\",\"on\":true,\"queue\":true}");
      String next = InternetPlaybackTest.B;
      state.getJSONArray("queue").put(new JSONObject().put("id", next)
          .put("title", "Next").put("artists", new JSONArray()).put("thumbs", new JSONArray()));
      host.send(state.put("playing", true).toString());
      long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (!phone.describe(new JSONObject(), "").optBoolean("allowGuestEdits") && System.nanoTime() < until)
        Thread.sleep(50);
      awaitAction(phone, local, "PLAY");
      long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
      phone.follow(InternetPlaybackTest.local(VIDEO, true, 32000, VIDEO, next), now);
      JSONObject paused = InternetPlaybackTest.local(VIDEO, false, 32020, VIDEO, next);
      assertNull(phone.follow(paused, now + 20));
      assertNull(phone.follow(paused, now + 1020));
      assertEquals("toggle", nextRequest(frames).getString("k"));
      host.send(state.put("playing", false).toString());
      // A subsequent frame on the same socket confirms the guest received the host pause.
      host.send("{\"t\":\"control\",\"on\":true,\"queue\":false}");
      until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (phone.describe(new JSONObject(), "").optBoolean("allowQueueEdits") && System.nanoTime() < until)
        Thread.sleep(50);
      assertFalse(phone.describe(new JSONObject(), "").optBoolean("allowQueueEdits"));
      phone.follow(paused, now + 1100);
      JSONObject selected = InternetPlaybackTest.local(next, true, 0, VIDEO, next);
      phone.follow(selected, now + 1200);
      phone.follow(selected, now + 2200);
      JSONObject jump = nextRequest(frames);
      assertEquals("jump", jump.getString("k"));
      assertEquals(1, jump.getInt("index"));

      state.getJSONArray("queue").getJSONObject(0).put("id", next);
      host.send(state.put("vid", next).put("playing", true).put("pos", 2000).toString());
      JSONObject load = awaitAction(phone, local, "PLAY_NEXT");
      assertEquals(next, load.getString("videoId"));
    } finally {
      phone.end();
      host.send("{\"t\":\"end\"}");
      host.close(1000, null);
      client.dispatcher().executorService().shutdown();
      client.connectionPool().evictAll();
    }
  }

  @Test public void sessionSelectionsReachTheHostOnlyWithGuestControl() throws Exception {
    String relay = System.getenv("YTMRS_SESSION_RELAY");
    Assume.assumeTrue(relay != null && !relay.isEmpty());
    BlockingQueue<String> hosts = new LinkedBlockingQueue<>(), guests = new LinkedBlockingQueue<>();
    YtmRoom host = observed(hosts), guest = observed(guests);
    JSONObject local = snapshot(VIDEO, 0, true).put("sessionPlayback", true);
    JSONObject song = new JSONObject().put("op", "PLAY_SONG").put("videoId", VIDEO);
    JSONObject album = new JSONObject().put("op", "PLAY_COLLECTION").put("playlistId", "PL_shared");
    try {
      host.connect(relay);
      assertNotNull(hosts.poll(20, TimeUnit.SECONDS));
      host.publish(local, 5000);
      guest.join(relay, host.inviteCode());
      assertNotNull(guests.poll(20, TimeUnit.SECONDS));
      assertNotNull(guest.sendGuestEdit(song));
      assertTrue(host.setPermissions(true));
      for (int i = 0; i < 100; i++) {
        JSONObject state = guest.describe(new JSONObject(), "");
        if (state.optBoolean("allowGuestEdits") && state.optBoolean("sessionPlayback")) break;
        Thread.sleep(100);
      }
      for (JSONObject edit : new JSONObject[]{song, album}) {
        assertNull(guest.sendGuestEdit(edit));
        JSONObject nativeCommand = null;
        for (int i = 0; i < 100 && nativeCommand == null; i++) {
          nativeCommand = host.takePlayerCommand(local);
          if (nativeCommand == null) Thread.sleep(50);
        }
        assertNotNull(nativeCommand);
        String key = edit.has("playlistId") ? "playlistId" : "videoId";
        assertEquals(edit.getString("op"), nativeCommand.getString("op"));
        assertEquals(edit.getString(key), nativeCommand.getString(key));
      }
    } finally {
      guest.end();
      host.end();
    }
  }

  private static JSONObject nextRequest(BlockingQueue<String> frames) throws Exception {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < until) {
      String frame = frames.poll(250, TimeUnit.MILLISECONDS);
      if (frame == null) continue;
      JSONObject message = new JSONObject(frame);
      if ("req".equals(message.optString("t"))) return message.getJSONObject("cmd");
    }
    throw new AssertionError("Host did not receive a guest request");
  }

  private static JSONObject awaitAction(YtmRoom phone, JSONObject local, String expected) throws Exception {
    for (int i = 0; i < 100; i++) {
      JSONObject action = phone.follow(local, TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
      if (action != null && expected.equals(action.getString("op"))) return action;
      Thread.sleep(50);
    }
    throw new AssertionError("Missing local playback command: " + expected);
  }

  /** Opt-in smoke test with a private, short-lived room on a real ytm-rs relay. */
  @Test public void desktopGuestReceivesStateTicksAndRoomEnd() throws Exception {
    String relay = System.getenv("YTMRS_SMOKE_RELAY");
    Assume.assumeTrue(relay != null && !relay.isEmpty());
    BlockingQueue<String> notices = new LinkedBlockingQueue<>();
    YtmRoom room = new YtmRoom(new YtmRoom.Listener() {
      public void status(YtmRoom source, String text) { notices.offer(text); }
      public void ended(YtmRoom source, String why) { notices.offer(why); }
    });
    WebSocket guest = null;
    OkHttpClient client = new OkHttpClient();
    try {
      room.connect(relay);
      String status = notices.poll(20, TimeUnit.SECONDS);
      assertNotNull("Host welcome timed out", status);
      assertTrue("Host did not receive a room", status.matches("(?s)Room JM[A-Z2-9]{2}-[A-Z2-9]{4}\nShort code: [A-Z2-9]{6}\n.*"));
      String code = room.inviteCode();
      assertTrue(status.contains(YtmRoom.displayCode(code)));
      room.publish(snapshot(VIDEO, 12500, true), 5000);
      BlockingQueue<JSONObject> frames = new LinkedBlockingQueue<>();
      guest = client.newWebSocket(new Request.Builder().url(YtmRoom.relayBase(relay) +
          "/jam/" + code + "?create=0&name=DesktopTest&v=1").build(), new WebSocketListener() {
        @Override public void onMessage(WebSocket ws, String text) {
          try {
            frames.add(new JSONObject(text));
          } catch (org.json.JSONException invalid) {
            throw new AssertionError(invalid);
          }
        }
      });
      JSONObject welcome = frames.poll(20, TimeUnit.SECONDS);
      assertNotNull("Guest welcome timed out", welcome);
      assertEquals("welcome", welcome.getString("t"));
      assertFalse(welcome.getBoolean("queue"));
      assertFalse(welcome.getBoolean("control"));
      JSONObject initial = welcome.optJSONObject("state");
      if (initial == null) initial = frames.poll(10, TimeUnit.SECONDS);
      assertNotNull(initial);
      assertEquals(VIDEO, initial.getString("vid"));
      assertEquals(12500, initial.getLong("pos"));
      room.publish(snapshot(VIDEO, 18000, false), 5000);
      JSONObject pause = frames.poll(10, TimeUnit.SECONDS);
      assertNotNull(pause);
      assertEquals("tick", pause.getString("t"));
      assertFalse(pause.getBoolean("playing"));
      assertEquals(18000, pause.getLong("pos"));
      room.publish(snapshot("0123456789a", 0, true), 5000);
      JSONObject changed = frames.poll(10, TimeUnit.SECONDS);
      assertNotNull(changed);
      assertEquals("state", changed.getString("t"));
      assertEquals("0123456789a", changed.getString("vid"));
      assertTrue(room.setPermissions(true));
      JSONObject permission = frames.poll(10, TimeUnit.SECONDS);
      assertNotNull(permission);
      assertTrue(permission.getBoolean("on"));
      assertTrue(permission.getBoolean("queue"));
      guest.send("{\"t\":\"req\",\"cmd\":{\"k\":\"prev\"}}");
      JSONObject action = null;
      for (int i = 0; i < 100 && action == null; i++) {
        action = room.takePlayerCommand(snapshot(VIDEO, 0, false));
        if (action == null) Thread.sleep(50);
      }
      assertNotNull(action);
      assertEquals("SKIP_PREVIOUS", action.getString("op"));
      assertTrue(room.setPermissions(false));
      permission = frames.poll(10, TimeUnit.SECONDS);
      assertNotNull(permission);
      assertFalse(permission.getBoolean("on"));
      guest.send("{\"t\":\"req\",\"cmd\":{\"k\":\"skip\"}}");
      JSONObject denied = frames.poll(10, TimeUnit.SECONDS);
      assertNotNull(denied);
      assertEquals("denied", denied.getString("code"));
      room.end();
      JSONObject ended = frames.poll(10, TimeUnit.SECONDS);
      assertNotNull(ended);
      assertEquals("ended", ended.getString("t"));
    } finally {
      room.end();
      if (guest != null) guest.cancel();
      client.dispatcher().executorService().shutdown();
      client.connectionPool().evictAll();
    }
  }
}
