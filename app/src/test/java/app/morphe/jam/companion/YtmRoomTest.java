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
      assertTrue("Host did not receive a room", status.matches("(?s)Room [A-Z2-9]{6}\n.*"));
      String code = status.substring(5, 11);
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
