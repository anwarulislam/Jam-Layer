package app.morphe.jam.companion;

import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Turns the room clock into commands for the paired phone's native Music queue. */
final class InternetPlayback {
  boolean sessionPlayback;
  private final GuestPlaybackControls controls = new GuestPlaybackControls();
  private String video, lastAction = "";
  private boolean playing, insertionRequested;
  private long position, sampledAt, lastActionAt;
  private static final long DRIFT_TOLERANCE_MS = 1500, LARGE_DRIFT_MS = 4000;
  private static final long DRIFT_SETTLE_MS = 1500, SEEK_COOLDOWN_MS = 6000;
  private long driftSince, lastSeekAt = -SEEK_COOLDOWN_MS;
  private int driftDirection;
  private boolean hostSeek;
  private String message = "Waiting for the host to play a song.";

  String message() { return message; }

  void update(JSONObject sample, long serverNow, long now) throws JSONException {
    if (sample == null) return;
    String id = sample.getString("vid");
    if (!id.isEmpty() && !YtmRoom.isVideo(id)) throw new JSONException("Invalid track");
    long pos = sample.getLong("pos");
    if (pos < 0 || pos > Integer.MAX_VALUE) throw new JSONException("Invalid position");
    boolean moving = sample.getBoolean("playing");
    long sampleAt = now - Math.max(0, serverNow - sample.getLong("ts"));
    boolean trackChanged = !id.equals(video);
    if (trackChanged || moving != playing) {
      controls.hostChanged(trackChanged);
      driftDirection = 0;
      lastSeekAt = -SEEK_COOLDOWN_MS;
      hostSeek = false;
    } else if (Math.abs(pos - (position + (playing ? Math.max(0, sampleAt - sampledAt) : 0))) > DRIFT_TOLERANCE_MS) {
      hostSeek = true;
    }
    if (!id.equals(video)) {
      insertionRequested = false;
      lastAction = "";
    }
    video = id;
    playing = moving;
    position = pos;
    sampledAt = sampleAt;
  }

  JSONObject next(JSONObject local, long now) throws JSONException {
    return next(local, now, null, false, null);
  }

  void resetControls() { controls.reset(); }

  JSONObject next(JSONObject local, long now, JSONArray queue, boolean canQueue,
      GuestPlaybackControls.Sender sender) throws JSONException {
    if (video == null) return null;
    JSONArray items = local.optJSONArray("items");
    JSONObject clock = local.optJSONObject("clock");
    JSONObject current = null, match = null;
    boolean available = local.optBoolean("ok") && items != null && clock != null;
    if (available) {
      for (int i = 0; i < items.length(); i++) {
        JSONObject row = items.getJSONObject(i);
        if (row.optBoolean("current")) current = row;
        if (video.equals(row.optString("videoId"))) match = row;
      }
    }
    if (sender != null && controls.handle(video, playing, current, available ? clock : null,
        queue, canQueue, sessionPlayback, now, sender)) {
      driftDirection = 0;
      message = "Waiting for the host to confirm playback…";
      return null;
    }
    if (!available) {
      driftDirection = 0;
      message = "Open Morphe Music and play a song to initialize its player.";
      return null;
    }
    if (video.isEmpty()) {
      message = "Waiting for the host to play a song.";
      if (current != null && clock.optBoolean("playing") &&
          current.optString("videoId").equals(clock.optString("videoId"))) {
        return playState(current, false, now);
      }
      return null;
    }
    if (current == null || !video.equals(current.optString("videoId"))) {
      if (match == null) {
        if (insertionRequested) {
          message = "Waiting for the track in Morphe. If it is unavailable, rejoin to retry.";
          return null;
        }
        // An interrupted insertion may still succeed. Observe the queue before issuing PLAY.
        insertionRequested = true;
        message = "Adding the host's track to the local player…";
        return command("PLAY_NEXT", video);
      }
      message = "Loading the host's track…";
      if (!due("load", now)) return null;
      return command("PLAY", video).put("item", match.getString("id"));
    }
    if (!video.equals(clock.optString("videoId")) || !clock.has("playing") ||
        !clock.has("position")) {
      message = "Waiting for Morphe playback…";
      return null;
    }
    if (clock.getBoolean("playing") != playing) {
      message = playing ? "Resuming playback…" : "Pausing playback…";
      return playState(current, playing, now);
    }
    long target = position + (playing ? Math.max(0, now - sampledAt) : 0);
    if (clock.optLong("duration") > 0) target = Math.min(target, clock.getLong("duration"));
    long actual = clock.getLong("position");
    if (playing) actual += (long)(Math.max(0, now - clock.optLong("sampledAt", now))
        * clock.optDouble("speed", 1));
    if (needsSeek(target - actual, now)) {
      controls.sought(now);
      message = "Syncing playback…";
      return command("SEEK", video).put("position", target);
    }
    message = "Following the host in Morphe Music.";
    return null;
  }

  private boolean needsSeek(long offset, long now) {
    long drift = Math.abs(offset);
    if (drift <= DRIFT_TOLERANCE_MS) {
      driftDirection = 0;
      hostSeek = false;
      return false;
    }
    int direction = Long.signum(offset);
    if (direction != driftDirection) {
      driftDirection = direction;
      driftSince = now;
    }
    if (!hostSeek && (now - lastSeekAt < SEEK_COOLDOWN_MS ||
        (drift < LARGE_DRIFT_MS && now - driftSince < DRIFT_SETTLE_MS))) return false;
    driftDirection = 0;
    hostSeek = false;
    lastSeekAt = now;
    return true;
  }

  private JSONObject playState(JSONObject row, boolean play, long now) throws JSONException {
    if (!due(play ? "resume" : "pause", now)) return null;
    return command("PLAY", row.getString("videoId")).put("item", row.getString("id"))
        .put("playing", play);
  }

  private boolean due(String kind, long now) {
    if (kind.equals(lastAction) && now - lastActionAt < 2000) return false;
    lastAction = kind;
    lastActionAt = now;
    return true;
  }

  private static JSONObject command(String op, String vid) throws JSONException {
    return new JSONObject().put("op", op).put("videoId", vid).put("id", UUID.randomUUID().toString());
  }
}
