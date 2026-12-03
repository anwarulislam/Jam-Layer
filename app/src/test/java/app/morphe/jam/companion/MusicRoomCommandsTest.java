package app.morphe.jam.companion;

import static org.junit.Assert.*;
import org.json.JSONObject;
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
      assertTrue(code.matches("[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{6}"));
      assertEquals(code, YtmRoom.normalizeCode(invite.getString("invite")));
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
}
