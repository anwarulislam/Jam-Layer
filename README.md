# Jam Layer for ytm-rs

Morphe phones and ytm-rs desktops can host or join the same internet room on Wi-Fi or mobile data. Each device streams its own audio. The Cloudflare Worker shares playback state, queue information and room membership.

## Install and pair

1. Install or update [the Jam Layer APK](https://github.com/anwarulislam/Jam-Layer/releases/latest/download/jam-layer-morphe-default.apk). Its Android package is `app.morphe.jam.companion`. Updates from this fork's default-package build use the same signing key. Android requires uninstalling a differently signed upstream companion before switching to this fork.
2. Use the official Morphe Music patches with **Jam queue sharing** enabled. Pair Jam Layer if prompted. Start a song locally on each phone to initialize its player.

## Listen over the internet

1. Open **Invite people** in an Android-hosted Jam, or **Listen together** in the updated desktop fork. Share the displayed code (for example, **JMAB-C234**).
2. Enter it in the official Music **Join with code** dialog, the companion, or the updated desktop app. All use the same Cloudflare room. For an older desktop or the optional 1.4.0 custom Music patch, use the six-character short code (**ABC234** in this example). Jam Layer also shows it in the room status. To join an older desktop host from official Music, prepend **JM** to its six characters. The hyphen is optional.
3. Android hosts can grant or revoke guest controls from **Allow guest controls and queue edits** in Jam Layer. With controls enabled, guests using official Morphe Music can pause, resume, or switch songs in the player after playback has synced. Selecting a song outside the shared queue also requires permission to add songs. The optional [1.4.0 Music patch](https://github.com/anwarulislam/Jam-Layer/releases/download/ytmrs-1.4.0/jam-layer-music-1.4.0.mpp) adds controls inside the Music player for internet guests.
4. Use **Leave** or **End** when finished. If your Music patch does not show the internet guest controls, manage the session in Jam Layer.

Anyone with the code can join an open room. Both clients default to the stock ytm-rs Cloudflare relay. For a self-hosted relay, set **Relay address** on the phones and launch desktop ytm-rs with `YTM_JAM_SERVER` set to the same `wss://` origin.

## Upstream nearby Jam Layer


Jam Layer provides pairing, nearby discovery, encrypted transport and session lifetime for native YouTube Music queue sharing. Host and guest devices keep using YouTube Music's own queue; Jam Layer does not stream audio.

The matching optional YouTube Music patch targets **9.15.51**. The patch is available in [the Jam queue sharing patch source](https://github.com/AgentKosticka/Jam-Patches/releases). The upstream contribution is tracked in [Morphe patches](https://github.com/MorpheApp/morphe-patches/pull/3014).

## Original nearby companion installation

Download the latest signed `app-release.apk` from [Releases](https://github.com/AgentKosticka/Jam-Layer/releases). Install it, then install a compatible YTM 9.15.51 ARM64 build with the Jam queue sharing patch. Pair from the Jam row embedded in YTM.

## Build

Requires JDK 25 and Android SDK 37. Run `./gradlew :app:testDebugUnitTest :app:assembleDebug` for local development. Release builds are signed in GitHub Actions using repository Actions secrets; no signing key belongs in source control.

Companion forks may use their own signing keys. Pairing authorizes the selected
package with a locally generated capability token.

## Scope and security

This is an experimental development project for YouTube Music 9.15.51 and Android API 26+. Invitations are bearer credentials. The transport authenticates and encrypts session traffic. The implementation has not received an independent security audit.


## Bridge compatibility

The authenticated local Binder bridge advertises protocol version 1, with queue
revision, stable item ID and stale edit rejection capabilities. Legacy peers
without an envelope remain compatible with v1. A present but malformed envelope,
an unsupported required version, or missing required capabilities is rejected
before dispatch. This addition does not change the encrypted network framing.

Pairing records the selected music app package and capability token. Re-pair after
changing either selected package.

Version 1.0.2 forwards participant next/previous requests through the authenticated
host command path. Use it with the matching Jam patch update on both devices.
These controls respect the host's guest-edit permission; they never request
local playback on the participant.

Release acceptance requires manual tests on two real devices with the exact patch
build: pairing, queue revision convergence, stale edits, reconnect, Aware and LAN
connections, package rejection and invitation expiry. Unit tests and APK installation
alone do not satisfy this gate. The published custom source must also pass a clean
Morphe Manager consumer test before the coordinated release is considered complete.

## VPNs and local networking

Local joins race direct invitation hints, NSD, IPv4 directed broadcast and IPv6
link-local multicast. A delayed, bounded UDP subnet probe recovers when other
discovery is filtered. Auto can keep an authenticated LAN/Aware backup and promote
it when the primary fails. Every candidate still passes SecureChannel authentication.
Invitations include local IPv4 and IPv6 hints. Network changes can prepare an
authenticated replacement before the active connection fails. Reconnect ordering
uses measured latency and recent failures; structured lifecycle states and
Aware/BLE failure categories are available in local diagnostics.
Short-code joins also use broadcast, IPv6 multicast and bounded probing, then
authenticate with PAKE and reuse that connection. Without a shared LAN, keep
Wi-Fi enabled on both devices for direct Wi-Fi Aware discovery. Aware short-code
discovery requires both devices to run the updated `morphepair-v2` protocol.
See [transport architecture](docs/TRANSPORT_ARCHITECTURE.md) and the
[device validation matrix](docs/TRANSPORT_TEST_MATRIX.md).

Jam Layer never process-binds the app away from a VPN. On Android versions that
support it, it discovers services and opens LAN sockets on the physical Wi-Fi or
Ethernet network explicitly; system routing is only a fallback for a VPN's own
split-route policy.

For phone hotspots, LAN discovery also probes the Wi-Fi gateway and announces
client-hosted Jams to it over UDP port 39547. This supports either device hosting
when hotspot mDNS is unavailable. Both devices need a build with this fallback.
Discovery carries only the service name, session ID and TCP port; the invitation
secret or short code still authenticates the encrypted connection. Wi-Fi Aware
may be unavailable while the hotspot is active; Auto can use LAN in that case.

BLE is a low-priority fallback on Android 10 and newer. Auto gives LAN and Wi-Fi
Aware a 1.5-second head start (none when Wi-Fi is off), uses low-power scanning and ultra-low-power
advertising, and upgrades an authenticated BLE session when LAN or Aware becomes
available. LE L2CAP carries the same encrypted records and short-code PAKE as LAN.
No invitation secret or short-code hash is advertised.

Android has no reliable public advertising/audio concurrency capability flag.
Jam therefore conservatively stops BLE advertising, scanning and connections
while any Bluetooth audio output is connected, and resumes when that route is
removed. This includes A2DP, SCO, LE Audio and hearing aids. Unsupported hardware,
disabled Bluetooth and missing permissions leave the other transports available.
The automated `DeviceScenario` roles `blePolicy`, `recovery` with `transport=BLE`,
and `bleUpgrade` cover policy teardown/resume, BLE reconnection and promotion to
LAN. The audio-policy test injects the busy signal; it is not a headphone playback
quality measurement.

No special setup should normally be needed with a partial-tunnel VPN. If an
exit-node or lockdown VPN blocks LAN access, enable that VPN's LAN-access option
or exclude Jam Layer through its app split-tunneling controls. A non-bypassable
Android VPN can intentionally prohibit local networking; Jam Layer reports that
case rather than trying to defeat the policy.

## Session lifecycle update

Host, join and end responses include current session state for immediate player
feedback. Leaving, cancelling a code lookup, expiry and failed hosting remove the
foreground notification and release session resources. A bound idle bridge can
remain available for the next tap, without a foreground notification or wake lock.
Cancelling closes discovery promptly; delayed snapshots and transport callbacks
cannot revive the ended session. Socket closure also interrupts blocked writes.

Use the matching Jam patch update for pausing participant audio on join, leaving
local audio paused on exit, Wi-Fi-off entry, BLE status, and translatable rejection
of unsupported playlist/downloaded enqueue actions.

Companion-only device tests live in `LayerScenario` (roles `layerLifecycle`,
`layerHost`, `layerGuest`) and use a synthetic bridge, leaving YTM queues alone.
They require a wiped, permission-granted debug companion and its separate test APK.
