package app.morphe.jam.companion;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.widget.*;
import app.morphe.jam.ipc.Trust;
import java.util.*;

/** Permission and camera broker. Session and queue controls live inside YouTube Music. */
public class MainActivity extends Activity {

  private final Handler handler = new Handler(Looper.getMainLooper());
  private TextView status, roomStatus;
  private Switch guestControls;
  private boolean scanning;
  private boolean scanStarted;
  private String pendingInvite;
  private boolean finishAfterPermissions;
  private final Runnable refresh = new Runnable() {
    public void run() {
      if (guestControls != null) {
        JamService service = JamService.active;
        org.json.JSONObject room = service == null ? new org.json.JSONObject() : service.state();
        boolean host = "Host".equals(room.optString("role")) && "Internet".equals(room.optString("transport"));
        guestControls.setVisibility(host ? android.view.View.VISIBLE : android.view.View.GONE);
        guestControls.setChecked(host && room.optBoolean("allowGuestEdits"));
      }
      if (roomStatus != null) roomStatus.setText(JamService.desktopStatus);
      if (status != null) {
        JamService s = JamService.active;
        if (s != null && s.inInternetRoom()) status.setText("");
        else if (s == null) status.setText(
          "Ready to connect\nStart or join a Jam from YouTube Music's player."
        );
        else {
          org.json.JSONObject state = s.state();
          status.setText(
            state.optString("role") +
              " · " +
              state.optString("transport") +
              "\n" +
              state.optString("message")
          );
        }
      }
      handler.postDelayed(this, 1500);
    }
  };

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    scanStarted = b != null && b.getBoolean("scanStarted");
    pendingInvite = b == null ? null : b.getString("pendingInvite");
    if ("app.morphe.jam.PAIR".equals(getIntent().getAction())) {
      pair();
      return;
    }
    if ("app.morphe.jam.SCAN".equals(getIntent().getAction())) {
      android.content.SharedPreferences p = getSharedPreferences("pair", 0);
      String caller = getCallingPackage();
      try {
        if (
          caller == null || !caller.equals(p.getString("package", ""))
        ) throw new SecurityException();
        Trust.capability(
          p.getString("cap", null),
          getIntent().getStringExtra("cap")
        );
        scanning = true;
      } catch (Exception e) {
        finish();
        return;
      }
      if (pendingInvite != null) {
        joinWhenReady(pendingInvite, 20);
        return;
      }
      // Android restores the outstanding activity result across recreation.
      if (scanStarted) return;
      joinInternet();
      return;
    }
    LinearLayout body = new LinearLayout(this);
    body.setOrientation(1);
    body.setPadding(40, 40, 40, 24);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(body);
    setContentView(scroll);
    scroll.setOnApplyWindowInsetsListener((view, insets) -> {
      view.setPadding(
        insets.getSystemWindowInsetLeft(),
        insets.getSystemWindowInsetTop(),
        insets.getSystemWindowInsetRight(),
        insets.getSystemWindowInsetBottom()
      );
      return insets;
    });
    scroll.requestApplyInsets();
    TextView title = new TextView(this);
    title.setText("Jam Layer for ytm-rs");
    title.setTextSize(28);
    body.addView(title);
    TextView description = new TextView(this);
    description.setText(
      "Pair in Morphe Music and play a song to initialize the player. Host or join here to listen with Morphe or ytm-rs over the internet."
    );
    description.setTextSize(16);
    description.setPadding(0, 24, 0, 32);
    body.addView(description);
    roomStatus = new TextView(this);
    roomStatus.setTextSize(20);
    roomStatus.setTextIsSelectable(true);
    body.addView(roomStatus);
    guestControls = new Switch(this);
    guestControls.setText("Allow guest controls and queue edits");
    guestControls.setVisibility(android.view.View.GONE);
    guestControls.setOnClickListener(v -> {
      JamService service = JamService.active;
      if (service == null) return;
      try {
        org.json.JSONObject result = service.dispatch(new org.json.JSONObject()
            .put("op", "GUEST_EDITS").put("allow", guestControls.isChecked()));
        if (!result.optBoolean("ok")) Toast.makeText(this, result.optString("error"), Toast.LENGTH_SHORT).show();
      } catch (Exception unavailable) {
        Toast.makeText(this, "Room unavailable.", Toast.LENGTH_SHORT).show();
      }
    });
    body.addView(guestControls);
    button(body, "Host internet room", () -> startInternet(null));
    button(body, "Join internet room", this::joinInternet);
    button(body, "Leave or end internet room", () -> {
      JamService service = JamService.active;
      if (service != null) service.endDesktopRoom();
    });
    button(body, "Relay address", this::chooseRelay);
    status = new TextView(this);
    body.addView(status);
    button(body, "Open YouTube Music", () -> {
      String pkg = getSharedPreferences("pair", 0).getString(
        "package",
        "app.morphe.jam.next.music"
      );
      Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
      if (launch != null) startActivity(launch);
      else Toast.makeText(
        this,
        "Install the Jam-enabled YouTube Music build",
        Toast.LENGTH_LONG
      ).show();
    });
    button(body, "Nearby permissions", this::permissions);
    button(body, "Disconnect", () -> {
      if (JamService.active != null) JamService.active.end();
    });
    if (!Intent.ACTION_MAIN.equals(getIntent().getAction())) permissions();
    handler.post(refresh);
  }

  private boolean startInternet(String code) {
    if (getSharedPreferences("pair", 0).getString("cap", "").isEmpty()) {
      JamService.desktopStatus = "Pair this companion in Morphe Music first.";
      return false;
    }
    JamService service = JamService.active;
    if (service != null && (!"Idle".equals(service.state().optString("role")) ||
        service.inInternetRoom())) {
      Toast.makeText(this, "Leave your current room first.", Toast.LENGTH_SHORT).show();
      return false;
    }
    Intent start = JamService.startIntent(this);
    if (code == null) start.setAction(JamService.HOST_DESKTOP);
    else start.setAction(JamService.JOIN_INTERNET).putExtra("code", code);
    startForegroundService(start);
    return true;
  }

  private void joinInternet() {
    EditText input = new EditText(this);
    input.setSingleLine();
    input.setHint("JMAB-C234 or ABC234");
    AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("Join with a room code")
      .setView(input).setNegativeButton("Cancel", (d, w) -> { if (scanning) finish(); })
      .setPositiveButton("Join", null);
    if (scanning) builder.setNeutralButton("Scan QR", (d, w) -> {
      if (checkSelfPermission("android.permission.CAMERA") != PackageManager.PERMISSION_GRANTED)
        requestPermissions(new String[] { "android.permission.CAMERA" }, 3);
      else scan();
    }).setOnCancelListener(d -> finish());
    AlertDialog dialog = builder.create();
    dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
      .setOnClickListener(v -> {
        String code = YtmRoom.normalizeCode(input.getText().toString());
        if (code == null) {
          input.setError(YtmRoom.CODE_HINT);
          return;
        }
        if (startInternet(code)) {
          dialog.dismiss();
          if (scanning) {
            setResult(RESULT_OK);
            finish();
          }
        }
      }));
    dialog.show();
  }

  private void chooseRelay() {
    EditText address = new EditText(this);
    address.setSingleLine();
    SharedPreferences pair = getSharedPreferences("pair", 0);
    address.setText(pair.getString("relay", YtmRoom.DEFAULT_RELAY));
    AlertDialog dialog = new AlertDialog.Builder(this)
      .setTitle("Relay for the next room").setView(address)
      .setNeutralButton("Original ytm-rs relay", (d, which) -> pair.edit()
          .putString("relay", "wss://ytm-rs-jam.grapedjuice.workers.dev").apply())
      .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
    dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
      .setOnClickListener(v -> {
        try {
          String relay = YtmRoom.relayBase(address.getText().toString());
          pair.edit().putString("relay", relay).apply();
          dialog.dismiss();
        } catch (IllegalArgumentException invalid) {
          address.setError("Enter a secure relay address, such as " + YtmRoom.DEFAULT_RELAY);
        }
      }));
    dialog.show();
  }

  private void pair() {
    String pkg = getCallingPackage(),
      cap = getIntent().getStringExtra("cap");
    if (!validPackage(pkg) || cap == null || cap.length() != 64) {
      finish();
      return;
    }
    new AlertDialog.Builder(this)
      .setTitle("Connect YouTube Music?")
      .setMessage(
        "Allow " +
          pkg +
          " to share the queue and playback with Jam Layer. This approval is bound to the selected package and a local capability token."
      )
      .setNegativeButton("Cancel", (d, w) -> finish())
      .setPositiveButton("Connect", (d, w) -> {
        JamService service = JamService.active;
        if (service != null) service.end();
        getSharedPreferences("pair", 0)
          .edit()
          .putString("package", pkg)
          .remove("cert")
          .putString("cap", cap)
          .commit();
        if (service != null) service.rebindMusic();
        try {
          startForegroundService(JamService.startIntent(this));
        } catch (Exception e) {
          Toast.makeText(
            this,
            "Could not start Jam Layer",
            Toast.LENGTH_LONG
          ).show();
          finish();
          return;
        }
        setResult(RESULT_OK);
        finishAfterPermissions = true;
        if (!permissions()) finish();
      })
      .setOnCancelListener(d -> finish())
      .show();
  }

  private boolean permissions() {
    ArrayList<String> permissions = new ArrayList<>();
    if (Build.VERSION.SDK_INT >= 31) {
      permissions.add("android.permission.BLUETOOTH_SCAN");
      permissions.add("android.permission.BLUETOOTH_CONNECT");
      permissions.add("android.permission.BLUETOOTH_ADVERTISE");
    }
    if (Build.VERSION.SDK_INT >= 33) {
      permissions.add("android.permission.NEARBY_WIFI_DEVICES");
      permissions.add("android.permission.POST_NOTIFICATIONS");
    } else permissions.add("android.permission.ACCESS_FINE_LOCATION");
    if (Build.VERSION.SDK_INT >= 37) permissions.add(
      "android.permission.ACCESS_LOCAL_NETWORK"
    );
    permissions.removeIf(
      p -> checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    );
    if (!permissions.isEmpty()) {
      requestPermissions(permissions.toArray(new String[0]), 2);
      return true;
    }
    return false;
  }

  private static boolean validPackage(String value) {
    return (
      value != null &&
      value.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    );
  }

  private void scan() {
    if (scanStarted || isFinishing()) return;
    scanStarted = true;
    startActivityForResult(new Intent(this, ScanActivity.class), 4);
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    state.putBoolean("scanStarted", scanStarted);
    state.putString("pendingInvite", pendingInvite);
    super.onSaveInstanceState(state);
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] p, int[] grants) {
    super.onRequestPermissionsResult(code, p, grants);
    if (code == 2 && finishAfterPermissions) {
      finish();
      return;
    }
    if (code == 3) {
      if (
        grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED
      ) scan();
      else finish();
    }
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (scanning && request == 4) {
      if (result == RESULT_OK && data != null) {
        String invite = data.getStringExtra("invite");
        try {
          if (YtmRoom.normalizeCode(invite) == null) new Invitation(invite);
          pendingInvite = invite;
          startForegroundService(JamService.startIntent(this));
          joinWhenReady(invite, 20);
        } catch (Exception e) {
          Toast.makeText(
            this,
            "Could not join this Jam",
            Toast.LENGTH_LONG
          ).show();
          finish();
        }
      } else finish();
    }
  }

  private void joinWhenReady(String invite, int attempts) {
    JamService s = JamService.active;
    if (s != null) {
      String code = YtmRoom.normalizeCode(invite);
      if (code == null) s.join(invite, "Auto");
      else if (!startInternet(code)) {
        finish();
        return;
      }
      setResult(RESULT_OK);
      finish();
    } else if (attempts > 0) handler.postDelayed(
      () -> joinWhenReady(invite, attempts - 1),
      100
    );
    else finish();
  }

  private void button(LinearLayout body, String title, Runnable action) {
    Button b = new Button(this);
    b.setText(title);
    b.setOnClickListener(v -> action.run());
    body.addView(b);
  }

  @Override
  protected void onDestroy() {
    handler.removeCallbacksAndMessages(null);
    super.onDestroy();
  }
}
