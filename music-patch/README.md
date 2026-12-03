# Music's six-character Join dialog

The standard Morphe Music 2.4.0 patch checks the Join input inside the Music app, before calling Jam Layer. This optional patch adds the ytm-rs alphabet, displays the internet code and shows an internet listener's Leave action without activating Morphe's muted nearby-participant mode. An existing Music install can join with the companion APK alone by pasting `morphejam://room/ABC234` into Music's Join dialog, or by choosing Scan QR and entering the six characters there.

[Download the custom Manager patch bundle](https://github.com/anwarulislam/Jam-Layer/releases/download/ytmrs-1.3.0/jam-layer-music-2.4.0.mpp). Select this bundle as a local patch source in Morphe Manager, select **Jam queue sharing**, and patch a YouTube Music version supported by the base bundle. The upstream companion project documents YouTube Music 9.15.51. Use the same signing setup you normally use for your patched Music installation.

## Source

The base is [Morphe Patches v2.4.0](https://github.com/MorpheApp/morphe-patches/tree/d38d9d841a965953751ef1f733e308bcde46a5a7). The complete changes are in `internet-rooms-v2.4.0.patch`. From that exact upstream checkout, apply the diff with `git apply /path/to/internet-rooms-v2.4.0.patch`. The standard upstream build uses `./gradlew :patches:buildAndroid` and requires access to its GitHub Packages build dependencies.

For the distributed bundle, the three changed Java classes were compiled from the patched sources with Java 17 language support, the Android 36 SDK and D8 (minimum API 26). Compilation used the base release's Music and shared extensions as type signatures. Their replacement DEX classes, English Music resources and fork metadata were packaged with the existing upstream patch entries. The upstream input was `patches-2.4.0.mpp`, SHA-256 `880d559a3a09846d729b6801638c84a7de446918198d590fa557b68c27a17cd2`. The distribution retains the upstream GNU GPLv3 license and Section 7 notices.
