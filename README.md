# Q TV

A small, fast Xtream Codes player for Android tablets: live TV, films and series from an IPTV panel, with
favourites, search, and a player that copes with flaky servers and old video formats. Designed to be easy for anyone
to use on a budget tablet (large text, few buttons, plain error messages), in plain Java with no framework beyond
AndroidX and Media3.

## Install it with your AI agent

Clone this repository, connect your Android device by USB, open a coding agent (Claude Code, Codex, Gemini CLI,
Cursor…) in the cloned folder and ask:

> Read AGENTS.md and install this app on my device.

The agent checks your computer and the device, builds the app and installs it, asking before anything that needs
your agreement. [AGENTS.md](AGENTS.md) has the exact steps, if you prefer to run them yourself.

## Build by hand

Requirements: JDK 17 and the Android SDK (platform 36, build-tools 36+).

```bash
./gradlew testDebugUnitTest lintRelease installRelease
```

The APK is about 4 MB, mostly the FFmpeg audio and video decoders for 32- and 64-bit ARM.

## How it works

| File | What it does |
|---|---|
| `Xtream.java` | The Xtream Codes API: addresses (`player_api.php`, `/live/`, `/movie/`, `/series/`), downloads, login with User-Agent fallback, and streaming JSON parsers for very large lists. No Android code, so it is unit-tested on the JVM. Throws typed errors (`HttpStatus`, `NotJson`, `LoginRefused`, `NoAgentAccepted`). |
| `Catalog.java` | One section of one profile (categories + items), kept in memory and in a disk cache; `Refresh` downloads it again. Also the series episode lists. All on background threads. |
| `Store.java` | Servers, profiles, favourites and options in SharedPreferences. |
| `Secret.java` | Encrypts the saved passwords with a key in the Android Keystore. |
| `Errors.java` | Turns any error into a sentence in the user's language. The only place error wording lives. |
| `MainActivity.java` | The three-column main screen: menu, categories, items (channel list or poster grid), search, favourites. |
| `SeriesActivity.java` | Seasons and episodes of one series. |
| `PlayerActivity.java` | Media3/ExoPlayer: queue and channel zapping (vertical swipe), back arrow with the controls, fallbacks (other live format → other saved servers → reconnects), clear error messages without ever showing the login, a notice for video formats the device cannot decode. |
| `FourCcFix.java` | Old XviD/DivX rips in MKV ("VFW FourCC") would play as sound over a black screen: it recognises the codec from the first frame. It only touches tracks Media3 labels `video/x-unknown`; everything else passes through unchanged. |
| `SystemBars.java` | Keeps the screens clear of the system bars on Android 15 and later. |
| `res/values/strings.xml` | Every text, in English; `res/values-pt/` is the Portuguese translation. |

Unit tests (`app/src/test`): `XtreamTest` (addresses, and the JSON variants different Xtream Codes panels send, login included) and `FourCcFixTest`
(codec recognition).

### Things worth knowing

- **Servers.** Providers often give a main address and backups. Add them all in Settings: a profile uses one, and the
  player tries the others when a stream fails (an HTTP 5xx, a refused connection…).
- **User-Agent.** Panels drop clients they do not recognise. The default is OkHttp's, which they accept; if a panel
  refuses it, the login tries a few other common ones and keeps the first that works.
- **Decoding.** The device's hardware decoders come first. The FFmpeg extension (Jellyfin's prebuilt
  `org.jellyfin.media3:media3-ffmpeg-decoder`) covers audio budget tablets often lack: AC3, E-AC3, DTS.
- **Privacy.** Stream addresses contain the username and password (that is how Xtream works), so the app never shows
  or logs a full address: errors show only the HTTP code and the host.

## Signing a release

No key is ever in this repository. To build for the Play Store:

1. Create an upload key once, and keep it outside the repository (and backed up):
   `keytool -genkeypair -keystore ../upload-key.jks -alias upload -keyalg RSA -keysize 2048 -validity 10000`
2. Copy `keystore.properties.example` to `keystore.properties` and fill in the key's path and passwords. Git ignores
   that file, and `*.jks` / `*.keystore` files.
3. `./gradlew bundleRelease` writes `app/build/outputs/bundle/release/app-release.aab`, signed with that key.

Without `keystore.properties`, release builds are signed with the computer's debug key, which is fine for testing
and for installing with `installRelease`, but Google Play refuses it.

## Before publishing on Google Play

The app works as it is; these are what a Play release still needs.

1. **Application id.** `home.qtv` is a placeholder. Choose a permanent reverse-domain id you own (for example
   `com.yourname.qtv`), set it as `applicationId` and `namespace` in `app/build.gradle`, and rename the Java package to
   match. It can never change after the first upload.
2. **Name and icon.** "Q TV" and the icon (`res/drawable/ic_fg.xml`, `ic_bg.xml`, `ic_mono.xml` and `banner.xml`) should become
   your own. Check that the name does not collide with an existing app or trademark.
3. **Target SDK.** Done: `targetSdk 36` (Android 16, Play's rule for new apps and updates since August 2026), still
   running from Android 8.0 (`minSdk 26`). Google raises the rule every year; check it before each release.
4. **16 KB memory pages.** The FFmpeg decoder (`org.jellyfin.media3:media3-ffmpeg-decoder:1.3.1+2`) is built with 4 KB
   alignment, which Play is phasing out for native code. When Play requires it, move to a 16 KB-aligned decoder build
   with its matching Media3 version, and retest playback, in particular `FourCcFix`, which wraps Media3's extractor
   interfaces.
5. **Edge to edge.** Done: from Android 15, apps are drawn under transparent system bars; `SystemBars.pad` keeps the
   main screen, the series screen and Settings clear of them (the player is full screen).
6. **Signing.** Ready: see [Signing a release](#signing-a-release). Enrol in Play App Signing and upload the `.aab`.
7. **Passwords.** Done: profile passwords are encrypted with a key in the Android Keystore (`Secret.java`), in the
   app's private preferences, which are also excluded from backups (`res/xml/*_rules.xml`).
8. **Store policy.** Google reviews IPTV players closely. The listing and the app must make clear that the app plays
   the user's own subscription and ships no channels, links or servers. Do not include any provider's addresses. A
   privacy policy URL is required (the app collects nothing, but it sends the user's login to the server they enter).
9. **Cleartext traffic.** `usesCleartextTraffic="true"` stays: panels are plain http and their addresses are typed in
   at run time. Say so in the review notes if asked.
10. **Layouts.** Every screen is landscape and designed for 10" tablets. Android 16 ignores that lock on tablets for apps
   targeting API 36; the manifest's `PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY` opt-out keeps it for now. Android
   17 removes the opt-out, so add portrait layouts (`res/layout-port/`) before targeting API 37. For phones, add them
   too, or limit the listing to tablets.
11. **Dependencies.** `./gradlew lintRelease` lists newer versions of Media3, RecyclerView, Glide, Gson and the desugaring
    library. Update them together with step 3.
12. **Languages.** English is the default and Portuguese is included. To add another, copy `res/values/strings.xml` into
    `res/values-<code>/` and translate the text.

## Documentation and privacy

[PROJECT.md](PROJECT.md) is the full reference: architecture, the Xtream API as the app uses it, caching, every
screen and setting, the player's fallbacks, and the known limits. Keep it current with every change.

No server, account or channel is part of this repository: the app ships empty and the user types in their own
subscription, which stays on the device.

## Licence

Copyright (C) 2026 the Q TV authors. Q TV is free software under the GNU General Public License, version 3: you may
use, change and share it, and versions you distribute must stay under the same licence. See [LICENSE](LICENSE).
The libraries it uses keep their own licences (Media3, Gson and Glide under Apache 2.0 or BSD; Jellyfin's FFmpeg
decoder under the GPL/LGPL).
