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

  @Test public void officialPlayerPauseWaitsForTheHostAndIsSentOnlyOnce() throws Exception {
    InternetPlayback p = new InternetPlayback();
    JSONArray requests = new JSONArray(), queue = new JSONArray();
    GuestPlaybackControls.Sender send = c -> { requests.put(c); return true; };
    p.update(sample(A, 1000, true, 0), 0, 0);
    assertNull(p.next(local(A, true, 1100, A), 100, queue, true, send));
    JSONObject paused = local(A, false, 1200, A);
    assertNull(p.next(paused, 200, queue, true, send));
    assertNull(p.next(paused, 1200, queue, true, send));
    p.update(sample(A, 2300, true, 1300), 1300, 1300);
    assertNull(p.next(paused, 1400, queue, true, send));
    assertEquals(1, requests.length());
    assertEquals("toggle", requests.getJSONObject(0).getString("k"));
    p.update(sample(A, 1200, false, 1500), 1500, 1500);
    assertNull(p.next(paused, 1550, queue, true, send));

    // An enabled guest can resume after the first request is confirmed.
    assertNull(p.next(local(A, true, 1200, A), 1600, queue, true, send));
    assertNull(p.next(local(A, true, 2000, A), 2450, queue, true, send));
    assertEquals(2, requests.length());
  }

  @Test public void queuesAnOutsideSelectionAndJumpsOnlyAfterHostPublishesItsIndex() throws Exception {
    InternetPlayback p = new InternetPlayback();
    JSONArray requests = new JSONArray(), queue = new JSONArray().put(new JSONObject().put("id", A));
    GuestPlaybackControls.Sender send = c -> { requests.put(c); return true; };
    p.update(sample(A, 100, false, 0), 0, 0);
    p.next(local(A, false, 100, A), 0, queue, true, send);
    JSONObject selected = local(B, true, 0, A, B);
    assertNull(p.next(selected, 400, queue, true, send));
    assertNull(p.next(selected, 1300, queue, true, send));
    assertEquals("next", requests.getJSONObject(0).getString("k"));
    assertEquals(B, requests.getJSONObject(0).getJSONObject("track").getString("id"));
    assertNull(p.next(selected, 1500, queue, true, send));
    queue.put(new JSONObject().put("id", B));
    assertNull(p.next(selected, 1900, queue, true, send));
    assertEquals(1, requests.getJSONObject(1).getInt("index"));
    assertNull(p.next(selected, 2300, queue, true, send));
    assertEquals(2, requests.length());
  }

  @Test public void hostChangesLockAndTransientStallsNeverEchoAsRequests() throws Exception {
    InternetPlayback p = new InternetPlayback();
    JSONArray queue = new JSONArray();
    GuestPlaybackControls.Sender unexpected = c -> { throw new AssertionError(c); };
    p.update(sample(A, 0, true, 0), 0, 0);
    p.next(local(A, true, 0, A), 0, queue, true, unexpected);
    p.next(local(A, false, 100, A), 100, queue, true, unexpected);
    p.next(local(A, true, 500, A), 500, queue, true, unexpected);
    p.update(sample(B, 0, false, 600), 600, 600);
    assertEquals("PLAY", p.next(local(A, true, 700, A, B), 700, queue, true, unexpected).getString("op"));
    p.next(local(B, false, 0, A, B), 1500, queue, true, unexpected);
    p.next(local(A, true, 0, A, B), 1600, queue, false, unexpected);
    assertEquals("PLAY", p.next(local(A, true, 0, A, B), 2900, queue, false, unexpected).getString("op"));
    p.resetControls();
    assertFalse(p.next(local(B, true, 0, A, B), 3000, queue, false, null).getBoolean("playing"));
  }

  @Test public void searchSelectionSurvivesAReplacingQueueAndWaitsForTheNewSong() throws Exception {
    InternetPlayback p = new InternetPlayback();
    JSONArray requests = new JSONArray(), queue = new JSONArray().put(new JSONObject().put("id", A));
    GuestPlaybackControls.Sender send = c -> { requests.put(c); return true; };
    p.update(sample(A, 1000, true, 0), 0, 0);
    p.next(local(A, true, 1000, A), 0, queue, true, send);
    assertNull(p.next(new JSONObject().put("ok", false), 200, queue, true, send));
    JSONObject selected = local(B, true, 50, B);
    selected.getJSONArray("items").getJSONObject(0).put("current", false);
    assertNull(p.next(selected, 1250, queue, true, send));
    assertNull(p.next(selected, 2300, queue, true, send));
    assertEquals("next", requests.getJSONObject(0).getString("k"));
    assertEquals(B, requests.getJSONObject(0).getJSONObject("track").getString("id"));
    p.update(sample(A, 3500, false, 2500), 2500, 2500);
    assertNull(p.next(selected, 13200, queue, true, send));
    queue.put(new JSONObject().put("id", B));
    assertNull(p.next(selected, 14000, queue, true, send));
    assertEquals(2, requests.length());
    assertEquals(1, requests.getJSONObject(1).getInt("index"));
  }

  @Test public void ignoresSmallOrBriefDriftButFollowsSustainedDriftAndHostScrubs() throws Exception {
    InternetPlayback p = new InternetPlayback();
    p.update(sample(A, 20000, true, 0), 0, 0);
    assertNull(p.next(local(A, true, 19100, A), 100, null, false, null));
    assertNull(p.next(local(A, true, 18300, A), 500, null, false, null));
    assertNull(p.next(local(A, true, 21000, A), 1000, null, false, null));
    assertNull(p.next(local(A, true, 19300, A), 1500, null, false, null));
    assertEquals("SEEK", p.next(local(A, true, 21000, A), 3200).getString("op"));
    assertNull(p.next(local(A, true, 19000, A), 4000));
    p.update(sample(A, 61000, true, 4300), 4300, 4300);
    assertEquals(61000, p.next(local(A, true, 24500, A), 4300).getLong("position"));
  }

  @Test public void unansweredToggleTimesOutAndFollowsTheHostWithoutRetrying() throws Exception {
    InternetPlayback p = new InternetPlayback();
    JSONArray requests = new JSONArray(), queue = new JSONArray();
    GuestPlaybackControls.Sender send = c -> { requests.put(c); return true; };
    p.update(sample(A, 0, true, 0), 0, 0);
    p.next(local(A, true, 0, A), 0, queue, true, send);
    JSONObject paused = local(A, false, 100, A);
    p.next(paused, 100, queue, true, send);
    p.next(paused, 1000, queue, true, send);
    assertTrue(p.next(paused, 9100, queue, true, send).getBoolean("playing"));
    p.next(paused, 10000, queue, true, send);
    assertEquals(1, requests.length());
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
