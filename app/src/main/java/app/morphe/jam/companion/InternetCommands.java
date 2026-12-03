package app.morphe.jam.companion;

import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Translate between the ytm-rs request vocabulary and Morphe's native player bridge. */
final class InternetCommands {
  static boolean sessionPlay(JSONObject cmd) {
    String kind = cmd.optString("k");
    return "song".equals(kind) || "collection".equals(kind);
  }

  private static boolean playlistId(String id) {
    return id.matches("[A-Za-z0-9_-]{1,128}");
  }

  static boolean queueEdit(JSONObject cmd) {
    return "add".equals(cmd.optString("k")) || "next".equals(cmd.optString("k"));
  }

  static JSONObject request(JSONObject edit, JSONArray sharedQueue) throws JSONException {
    JSONObject cmd = new JSONObject();
    switch (edit.optString("op")) {
      case "TOGGLE": return cmd.put("k", "toggle");
      case "SKIP_NEXT": return cmd.put("k", "skip");
      case "SKIP_PREVIOUS": return cmd.put("k", "prev");
      case "SEEK":
        long pos = edit.optLong("position", -1);
        return validPosition(pos) ? cmd.put("k", "seek").put("pos", pos) : null;
      case "PLAY":
        String video = edit.optString("videoId");
        for (int i = 0; i < sharedQueue.length(); i++) {
          JSONObject track = sharedQueue.optJSONObject(i);
          if (track != null && video.equals(track.optString("id"))) return cmd.put("k", "jump").put("index", i);
        }
        return null;
      case "PLAY_COLLECTION":
        String list = edit.optString("playlistId");
        return playlistId(list) ? cmd.put("k", "collection").put("playlist", list) : null;
      case "PLAY_SONG":
      case "ADD":
      case "PLAY_NEXT":
        String id = edit.optString("videoId");
        if (!YtmRoom.isVideo(id)) return null;
        String kind = "PLAY_SONG".equals(edit.getString("op")) ? "song" : ("ADD".equals(edit.getString("op")) ? "add" : "next");
        return cmd.put("k", kind)
            .put("track", new JSONObject().put("id", id).put("title", edit.optString("title", id))
            .put("artists", new JSONArray()).put("thumbs", new JSONArray()));
      default: return null;
    }
  }

  static JSONObject forPlayer(JSONObject cmd, JSONObject local) throws JSONException {
    JSONObject result = new JSONObject().put("id", UUID.randomUUID().toString());
    switch (cmd.optString("k")) {
      case "collection":
        String list = cmd.optString("playlist");
        return playlistId(list) ? result.put("op", "PLAY_COLLECTION").put("playlistId", list) : null;
      case "song":
      case "add":
      case "next":
        JSONObject track = cmd.optJSONObject("track");
        if (track == null || !YtmRoom.isVideo(track.optString("id"))) return null;
        String op = "song".equals(cmd.getString("k")) ? "PLAY_SONG" : ("add".equals(cmd.getString("k")) ? "ADD" : "PLAY_NEXT");
        return result.put("op", op)
            .put("videoId", track.getString("id"));
      case "skip": return result.put("op", "SKIP_NEXT");
      case "prev": return result.put("op", "SKIP_PREVIOUS");
      case "jump":
        // The room captured the native row ID when it received this queue index.
        JSONObject row = cmd.optJSONObject("nativeItem");
        return row == null ? null : result.put("op", "PLAY").put("item", row.getString("id"))
            .put("videoId", row.getString("videoId"));
      case "toggle":
      case "seek":
        JSONObject clock = local.optJSONObject("clock");
        if (!local.optBoolean("ok") || clock == null || !YtmRoom.isVideo(clock.optString("videoId"))) return null;
        String vid = clock.getString("videoId");
        if ("seek".equals(cmd.getString("k"))) {
          long pos = cmd.optLong("pos", -1);
          return validPosition(pos) ? result.put("op", "SEEK").put("videoId", vid).put("position", pos) : null;
        }
        JSONArray items = local.optJSONArray("items");
        if (items == null || !clock.has("playing")) return null;
        for (int i = 0; i < items.length(); i++) {
          JSONObject item = items.getJSONObject(i);
          if (item.optBoolean("current") && vid.equals(item.optString("videoId")))
            return result.put("op", "PLAY").put("item", item.getString("id"))
                .put("videoId", vid).put("playing", !clock.getBoolean("playing"));
        }
        return null;
      default: return null;
    }
  }

  private static boolean validPosition(long pos) { return pos >= 0 && pos <= Integer.MAX_VALUE; }
}
