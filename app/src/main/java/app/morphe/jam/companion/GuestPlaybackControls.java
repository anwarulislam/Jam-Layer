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
  private long since;
  private static final long SETTLE_MS = 750, RESPONSE_MS = 8000;

  void reset() {
    following = sent = waitingForQueue = false;
    candidate = null;
  }

  boolean handle(String hostVideo, boolean hostPlaying, JSONObject row, JSONObject clock,
      JSONArray queue, boolean canQueue, long now, Sender sender) throws JSONException {
    if (sent) {
      if (now - since >= RESPONSE_MS) {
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
          if (!sender.send(new JSONObject().put("k", "jump").put("index", index))) {
            reset();
            return false;
          }
        }
      }
      return true;
    }
    if (hostVideo == null || hostVideo.isEmpty() || row == null || clock == null ||
        !clock.has("position") || !clock.has("playing")) {
      reset();
      return false;
    }
    String localVideo = row.optString("videoId");
    boolean consistent = YtmRoom.isVideo(localVideo) && localVideo.equals(clock.optString("videoId"));
    if (consistent && hostVideo.equals(localVideo) && hostPlaying == clock.getBoolean("playing")) {
      // Local autoplay at the end of a track is not a guest selection.
      long duration = clock.optLong("duration");
      following = duration <= 0 || duration - clock.getLong("position") > 2500;
      candidate = null;
      return false;
    }
    if (!following) return false;
    // The queue row and media-session clock can arrive in different polls.
    String target = consistent ? localVideo : "";
    if (!target.equals(candidate)) {
      candidate = target;
      since = now;
      return true;
    }
    if (now - since < SETTLE_MS) return true;
    if (!consistent) {
      if (now - since < RESPONSE_MS) return true;
      reset();
      return false;
    }
    JSONObject cmd = new JSONObject();
    if (hostVideo.equals(target)) {
      cmd.put("k", "toggle");
    } else {
      int index = indexOf(queue, target);
      if (index >= 0) {
        cmd.put("k", "jump").put("index", index);
      } else if (canQueue) {
        cmd.put("k", "next").put("track", new JSONObject().put("id", target)
            .put("title", row.optString("title", target)).put("artists", new JSONArray())
            .put("thumbs", new JSONArray()));
        waitingForQueue = true;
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
