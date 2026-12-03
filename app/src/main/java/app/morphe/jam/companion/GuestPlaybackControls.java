package app.morphe.jam.companion;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Official Music applies internet guests' player gestures locally. Observe a change only
 * after the phone has followed the host, before the next sync would undo that change. */
final class GuestPlaybackControls {
  interface Sender { boolean send(JSONObject command) throws JSONException; }

  private boolean following, sent, waitingForQueue;
  private String candidate;
  private long since, lastObservation, ignorePauseUntil;
  private static final long SETTLE_MS = 750, RESPONSE_MS = 8000;

  // The native enqueue bridge can take 10 s for dispatch and another 9 s for its queue row.
  private static final long QUEUE_RESPONSE_MS = 25000;

  void sought(long now) { ignorePauseUntil = now + 2000; }

  void hostChanged(boolean trackChanged) {
    if (trackChanged || !waitingForQueue) reset();
  }

  void reset() {
    following = sent = waitingForQueue = false;
    candidate = null;
    ignorePauseUntil = 0;
  }

  boolean handle(String hostVideo, boolean hostPlaying, JSONObject row, JSONObject clock,
      JSONArray queue, boolean canQueue, boolean sessionPlayback, long now, Sender sender) throws JSONException {
    if (following && !sent && now - lastObservation > QUEUE_RESPONSE_MS) reset();
    lastObservation = now;
    if (sent) {
      if (now - since >= (waitingForQueue ? QUEUE_RESPONSE_MS : RESPONSE_MS)) {
        reset();
        return false;
      }
      if (waitingForQueue) {
        if (!canQueue) {
          reset();
          return false;
        }
        int index = indexOf(queue, candidate);
        if (index >= 0) {
          waitingForQueue = false;
          since = now;
          if (!sender.send(new JSONObject().put("k", "jump").put("index", index))) {
            reset();
            return false;
          }
        }
      }
      return true;
    }
    if (hostVideo == null || hostVideo.isEmpty()) return false;
    String rowVideo = row == null ? "" : row.optString("videoId");
    String clockVideo = clock == null ? "" : clock.optString("videoId");
    boolean hasState = clock != null && clock.has("playing") && clock.has("position");
    boolean aligned = hasState && hostVideo.equals(rowVideo) && hostVideo.equals(clockVideo);
    if (aligned && hostPlaying == clock.getBoolean("playing")) {
      // Local autoplay at the end of a track is not a guest selection.
      long duration = clock.optLong("duration");
      following = duration <= 0 || duration - clock.getLong("position") > 2500;
      candidate = null;
      return false;
    }
    if (!following) return false;
    // Opening a search result replaces the native queue. The media session may already
    // be playing the selection while the queue has no current row or still shows the old one.
    String target = "";
    if (YtmRoom.isVideo(clockVideo) && !hostVideo.equals(clockVideo)
        && (clockVideo.equals(rowVideo) || (hasState && clock.optBoolean("playing")))) {
      target = clockVideo;
    } else if (aligned && now >= ignorePauseUntil) {
      target = hostVideo;
    }
    if (!target.equals(candidate)) {
      candidate = target;
      since = now;
      return true;
    }
    if (now - since < SETTLE_MS) return true;
    if (target.isEmpty()) {
      if (now - since < QUEUE_RESPONSE_MS) return true;
      reset();
      return false;
    }
    JSONObject cmd = new JSONObject();
    if (hostVideo.equals(target)) {
      cmd.put("k", "toggle");
    } else {
      int index = indexOf(queue, target);
      if (index >= 0 && !(sessionPlayback && canQueue)) {
        cmd.put("k", "jump").put("index", index);
      } else if (canQueue) {
        cmd.put("k", sessionPlayback ? "song" : "next").put("track", new JSONObject().put("id", target)
            .put("title", target.equals(rowVideo) ? row.optString("title", target) : target).put("artists", new JSONArray())
            .put("thumbs", new JSONArray()));
        waitingForQueue = !sessionPlayback;
      } else {
        reset();
        return false;
      }
    }
    sent = sender.send(cmd);
    since = now;
    if (!sent) reset();
    return sent;
  }

  private static int indexOf(JSONArray queue, String video) {
    for (int i = 0; i < queue.length(); i++) {
      JSONObject row = queue.optJSONObject(i);
      if (row != null && video.equals(row.optString("id"))) return i;
    }
    return -1;
  }
}
