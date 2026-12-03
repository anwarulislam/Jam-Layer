package app.morphe.jam.companion;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.json.JSONArray;
import app.morphe.jam.ipc.IJamBridge;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

@RunWith(RobolectricTestRunner.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = 34, manifest = Config.NONE)
public class MusicRoomCommandsTest {
  @Test public void musicHostInviteAndJoinUseOneDesktopCompatibleRoom() throws Exception {
    String relay = System.getenv("YTMRS_SMOKE_RELAY");
    Assume.assumeTrue(relay != null && !relay.isEmpty());
    ServiceController<JamService> host = Robolectric.buildService(JamService.class).create();
    ServiceController<JamService> guest = Robolectric.buildService(JamService.class).create();
    try {
      host.get().getSharedPreferences("pair", 0).edit().putString("relay", relay).commit();
      JSONObject hosted = host.get().dispatch(new JSONObject().put("op", "HOST"));
      assertTrue(hosted.toString(), hosted.getBoolean("ok"));
      assertEquals("Host", hosted.getJSONObject("session").getString("role"));
      JSONObject invite = host.get().dispatch(new JSONObject().put("op", "INVITE"));
      String code = invite.getString("code");
      // The official Music dialog removes dashes and validates eight characters before IPC.
      assertTrue(code.replace("-", "").matches("[A-HJ-NP-Z2-9]{8}"));
      String key = YtmRoom.normalizeCode(invite.getString("invite"));
      assertEquals(YtmRoom.displayCode(key), code);
      assertEquals("morphejam://room/" + key, invite.getString("invite"));
      assertFalse(invite.getString("qr").isEmpty());
      JSONObject joined = guest.get().dispatch(new JSONObject().put("op","JOIN").put("invite",code));
      assertTrue(joined.toString(), joined.getBoolean("ok"));
      assertEquals("Internet listener", joined.getJSONObject("session").getString("role"));
      guest.get().dispatch(new JSONObject().put("op","END"));
      // Original Music validates the prefix before forwarding; patched Music can send just the code.
      JSONObject rejoined = guest.get().dispatch(new JSONObject().put("op","JOIN").put("invite",invite.getString("invite")));
      assertTrue(rejoined.toString(), rejoined.getBoolean("ok"));
      assertEquals(code, host.get().dispatch(new JSONObject().put("op","INVITE")).getString("code"));
    } finally {
      guest.destroy();
      host.destroy();
    }
  }

  @Test public void hostCanGrantUseAndRevokeGuestControlsOnTheRelay() throws Exception {
    String relay = System.getenv("YTMRS_SMOKE_RELAY");
    Assume.assumeTrue(relay != null && !relay.isEmpty());
    ServiceController<JamService> host = Robolectric.buildService(JamService.class).create();
    ServiceController<JamService> guest = Robolectric.buildService(JamService.class).create();
    try {
      JamService h = host.get(), g = guest.get();
      h.getSharedPreferences("pair", 0).edit().putString("relay", relay).commit();
      BlockingQueue<JSONObject> applied = new LinkedBlockingQueue<>();
      String video = "abcdefghijk";
      JSONObject local = new JSONObject().put("ok", true).put("items", new JSONArray()
          .put(new JSONObject().put("id", "245").put("videoId", video).put("current", true)))
          .put("clock", new JSONObject().put("videoId", video).put("playing", false).put("position", 0));
      IJamBridge player = new IJamBridge.Stub() {
        @Override public String call(String cap, String input) {
          try {
            JSONObject cmd = new JSONObject(input);
            if (!"SNAPSHOT".equals(cmd.getString("op"))) applied.add(cmd);
            return local.toString();
          } catch (Exception e) { throw new AssertionError(e); }
        }
      };
      java.lang.reflect.Field bridge = JamService.class.getDeclaredField("bridge");
      bridge.setAccessible(true);
      bridge.set(h, player);

      h.dispatch(new JSONObject().put("op","HOST"));
      String code = h.dispatch(new JSONObject().put("op","INVITE")).getString("code");
      assertFalse(g.dispatch(new JSONObject().put("op","JOIN").put("invite", "ABCDEFGH")).getBoolean("ok"));
      g.dispatch(new JSONObject().put("op","JOIN").put("invite", code));
      JSONObject skip = new JSONObject().put("op", "SKIP_NEXT");
      assertFalse(g.dispatch(skip).getBoolean("ok"));
      JSONObject grant = new JSONObject().put("op","GUEST_EDITS").put("allow",true);
      assertFalse(g.dispatch(grant).getBoolean("ok"));
      assertTrue(h.dispatch(grant).getJSONObject("session").getBoolean("allowGuestEdits"));
      waitForPermission(g, true);
      for (JSONObject edit : new JSONObject[]{skip, new JSONObject().put("op","TOGGLE"),
          new JSONObject().put("op","SEEK").put("position", 3000),
          new JSONObject().put("op","PLAY_NEXT").put("videoId",video)}) {
        assertTrue(g.dispatch(edit).getBoolean("ok"));
        JSONObject actual = applied.poll(8, TimeUnit.SECONDS);
        assertNotNull(edit.toString(), actual);
        if ("TOGGLE".equals(edit.getString("op"))) {
          assertEquals("PLAY", actual.getString("op"));
          assertEquals("245", actual.getString("item"));
          assertTrue(actual.getBoolean("playing"));
        } else assertEquals(edit.getString("op"), actual.getString("op"));
        if (edit.has("position")) assertEquals(3000, actual.getLong("position"));
        if (edit.has("videoId")) assertEquals(video, actual.getString("videoId"));
      }
      h.dispatch(grant.put("allow", false));
      waitForPermission(g, false);
      assertFalse(g.dispatch(skip).getBoolean("ok"));
      assertFalse(g.dispatch(new JSONObject().put("op","ADD").put("videoId",video)).getBoolean("ok"));
      assertEquals("Internet listener", g.state().getString("role"));
      assertNull(applied.poll(700, TimeUnit.MILLISECONDS));
    } finally {
      guest.destroy();
      host.destroy();
    }
  }

  private static void waitForPermission(JamService service, boolean enabled) throws Exception {
    for (int i = 0; i < 150; i++) {
      JSONObject state = service.state();
      if (state.getBoolean("allowGuestEdits") == enabled && state.getBoolean("allowQueueEdits") == enabled) return;
      Thread.sleep(50);
    }
    fail("Guest permission did not update");
  }
}
