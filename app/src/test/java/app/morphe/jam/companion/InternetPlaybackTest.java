package app.morphe.jam.companion;

import static org.junit.Assert.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class InternetPlaybackTest {
  static final String A = "aaaaaaaaaaa", B = "bbbbbbbbbbb";

  static JSONObject sample(String vid, long pos, boolean playing, long ts) throws Exception {
    return new JSONObject().put("vid", vid).put("playing", playing).put("pos", pos).put("ts", ts);
  }

  static JSONObject local(String active, boolean playing, long pos, String... queue) throws Exception {
    JSONArray rows = new JSONArray();
    for (String vid : queue) rows.put(new JSONObject().put("videoId", vid)
        .put("id", String.valueOf(rows.length() + 1)).put("current", vid.equals(active)));
    return new JSONObject().put("ok", true).put("items", rows).put("clock", new JSONObject()
        .put("videoId", active).put("position", pos).put("playing", playing));
  }

  @Test public void loadsMissingTrackOnceThenUsesNativeItemIdAndSeeksAfterBuffering() throws Exception {
    InternetPlayback p = new InternetPlayback();
    p.update(sample(B, 10000, true, 92000), 100000, 200);
    assertEquals("PLAY_NEXT", p.next(local(A, true, 0, A), 200).getString("op"));
    assertNull(p.next(local(A, true, 0, A), 1000));
    JSONObject play = p.next(local(A, true, 100, A, B), 1200);
    assertEquals("PLAY", play.getString("op"));
    assertEquals("2", play.getString("item"));
    JSONObject seek = p.next(local(B, true, 950, A, B), 2200);
    assertEquals("SEEK", seek.getString("op"));
    assertEquals(20000, seek.getLong("position"));
    assertNull(p.next(local(B, true, 20100, A, B), 2300));
    p.update(sample(B, 23000, false, 105000), 105100, 5300);
    JSONObject pause = p.next(local(B, true, 23000, A, B), 5400);
    assertFalse(pause.getBoolean("playing"));
    assertNull(p.next(local(B, false, 23000, A, B), 9500));
  }

  @Test public void followsHostQueueClearWithoutSelectingUnrelatedTrack() throws Exception {
    InternetPlayback p = new InternetPlayback();
    p.update(sample("", 0, false, 500), 500, 0);
    assertFalse(p.next(local(A, true, 15000, A), 0).getBoolean("playing"));
    assertNull(p.next(local(A, false, 15000, A), 500));
  }

  @Test public void normalizesDesktopCodesAndRejectsNearbyInvitations() {
    assertEquals("ABC234", YtmRoom.normalizeCode(" abc-234 "));
    assertEquals("ABC234", YtmRoom.normalizeCode("morphejam://room/abc234"));
    assertEquals("ABC234", YtmRoom.normalizeCode("ytm-rs://jam/ABC234"));
    assertEquals("ABC234", YtmRoom.normalizeCode("https://grapedjuice.github.io/ytm-rs/jam/?c=ABC234"));
    assertNull(YtmRoom.normalizeCode("morphejam://room/ABC234/path"));
    assertNull(YtmRoom.normalizeCode("morphejam://ABC234"));
    assertNull(YtmRoom.normalizeCode("000000"));
    assertEquals("JMAB-C234", YtmRoom.displayCode("ABC234"));
    for (String invite : new String[]{"jmab-c234", "JMABC234", "morphejam://room/JMAB-C234",
        "https://grapedjuice.github.io/ytm-rs/jam/?c=JMAB-C234"})
      assertEquals("ABC234", YtmRoom.normalizeCode(invite));
    assertEquals("JMAB23", YtmRoom.normalizeCode("JMAB23"));
    assertEquals("JMAB23", YtmRoom.normalizeCode(YtmRoom.displayCode("JMAB23")));
    assertNull(YtmRoom.normalizeCode("XXAB-C234"));
    assertNull(YtmRoom.normalizeCode("JMAB-C23O"));
  }
}
