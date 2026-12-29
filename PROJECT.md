# Q TV: how the app works

> **Keep this file current.** Any change to the code, resources, build or tests updates this file in the same
> change, with a line in the [Change log](#change-log) at the end.

This is the deep reference for Q TV. [README.md](README.md) is the short front page (build, overview, Play Store
checklist). This file explains how everything works, so another person or AI can change the app without first
reading all the code. Every statement here comes from the code as of the latest change-log entry.

**No secrets here.** Never write server addresses, usernames, passwords, profile names or anything else from a
user's IPTV subscription into this file, even if you see them in prefs, logs or screenshots. Say "the servers
the user saved" instead.

## Contents

1. [What it is](#1-what-it-is)
2. [Build, test, install](#2-build-test-install)
3. [Architecture](#3-architecture)
4. [The Xtream API](#4-the-xtream-api)
5. [Lists: download, parsing, cache, refresh](#5-lists-download-parsing-cache-refresh)
6. [Storage: preferences and files](#6-storage-preferences-and-files)
7. [Screens and navigation](#7-screens-and-navigation)
8. [The player](#8-the-player)
9. [Decoding](#9-decoding)
10. [Texts and translation](#10-texts-and-translation)
11. [How to add a string, a setting, a screen](#11-how-to-add-a-string-a-setting-a-screen)
12. [Known limits and open items](#12-known-limits-and-open-items)
13. [Change log](#change-log)

---

## 1. What it is

- **Q TV** is an Xtream Codes IPTV player for Android: live TV, films and series from an IPTV panel, with
  favourites, search and a player that copes with flaky servers and old video formats.
- **Package / application id:** `home.qtv` (a placeholder; see the Play Store checklist in the README).
- **Design goals:** easy for anyone to use, on any budget tablet: large text (20–28 sp on most rows), few buttons,
  plain error sentences, and no login screen ever shown during playback.
- **Target devices:** Android 8.0+ (`minSdk 26`) tablets with ARM processors, in landscape; the layouts are designed
  for a 10" screen.
- **Stack:** plain Java 17, `android.app.Activity` (no AppCompat, no Fragments), AndroidX RecyclerView, Media3
  ExoPlayer 1.3.1 with HLS and UI, Jellyfin's prebuilt FFmpeg decoder for Media3, Glide for pictures, Gson's
  streaming `JsonReader` for lists, `org.json` for small saved lists.
- **Permissions** (manifest): `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`. Nothing else.
- **Not in the app:** M3U playlists as a source (a pasted `get.php` link is only reduced to its server address),
  EPG/programme guide, catch-up, film resume position, plot or details screens, portrait layouts.

## 2. Build, test, install

| Item | Value (file) |
|---|---|
| JDK | 17 (`compileOptions` Java 17) |
| Android Gradle plugin | 9.2.1 (`build.gradle`) |
| Gradle | 9.4.1 (`gradle/wrapper/gradle-wrapper.properties`) |
| `compileSdk` / `targetSdk` / `minSdk` | 36 / 36 / 26 (`app/build.gradle`): Android 16 target, runs from Android 8.0 |
| `versionCode` / `versionName` | 1 / `1.0` |
| ABIs | `armeabi-v7a`, `arm64-v8a` only (`ndk.abiFilters`; the FFmpeg decoder is native) |
| Release build | R8 `minifyEnabled true`, `shrinkResources true`, signed with the **debug** key |
| R8 rules | `app/proguard-rules.pro`: keep `androidx.media3.decoder.ffmpeg.**` (reached by reflection/JNI), `-dontwarn org.jellyfin.**` |
| Desugaring | `coreLibraryDesugaringEnabled true` with `desug_jdk_libs 2.0.4` (needed by the FFmpeg library) |
| Lint | `abortOnError true`: an error fails the build, warnings do not |
| `gradle.properties` | `-Xmx2g`, `android.useAndroidX=true`, `android.nonTransitiveRClass=true` |

Dependencies (`app/build.gradle`): `media3-exoplayer`, `media3-exoplayer-hls`, `media3-ui` (all 1.3.1),
`org.jellyfin.media3:media3-ffmpeg-decoder:1.3.1+2`, `recyclerview 1.3.2`, `glide 4.16.0`, `gson 2.11.0`,
`junit 4.13.2` (tests). Media3 is held at 1.3.1 to match this Jellyfin FFmpeg build (4 KB-aligned native code; see
the README's Play checklist on 16 KB pages).

Commands (from `qtv/`):

```bash
# with JAVA_HOME pointing at a JDK 17
./gradlew testDebugUnitTest lintRelease assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release APK is about 4 MB, mostly the FFmpeg native libraries.

### Tests (`app/src/test/java/home/qtv/`, plain JVM JUnit)

| Test class | What it checks |
|---|---|
| `XtreamTest` (15 tests) | The Xtream Codes API in general, not one provider: every sample is made up and comes in the variants different panels send. `base()` cleaning of pasted addresses; `api()` and `streamUrl()` shapes, defaults and URL encoding; categories with numeric or string ids, null names, missing ids, empty or non-list answers; live items with loose types (`null`, `false`, `3.0`, numbers as strings); films keeping `container_extension`; series using `series_id` and `cover`; newer panels' `category_ids` array and `title`; episodes keyed by season, as an array of seasons, with an episode's own `season`, `info` as an empty array, and no episodes; the login answer with numbers or strings, `exp_date` null, missing formats, `auth` as 1, "1" or true, and refused or odd answers. |
| `FourCcFixTest` (2 tests) | `FourCcFix.detect()`: an XviD keyframe is MPEG-4 Part 2 with its header as codec data; MPEG-2, H.264 and a header-less MPEG-4 picture; unknown bytes give `null`. |

All 17 pass. Only `Xtream` and `FourCcFix.detect()` are unit-tested; the activities, `Catalog`
and `Store` are not.

### Privacy and secrets

The source holds no personal data and no secrets: no server, account, channel or provider address. The app ships
empty; the user types in their own subscription, which stays in the app's private storage on the device (excluded
from backups). Examples in code, tests and docs use `example.com`.

`.gitignore` keeps out build output, `local.properties` (the local SDK path), APKs, signing keys and
`secrets.properties`.

## 3. Architecture

All code is in `app/src/main/java/home/qtv/`, one package, no DI, no ViewModels.

| Class | Lines | Role |
|---|---|---|
| `Xtream` | ~490 | The Xtream API with **no Android code**: address building, HTTP download, ping, login with User-Agent fallback, streaming JSON parsers, data classes (`Category`, `Item`, `Episode`, `Account`) and typed errors (`HttpStatus`, `NotJson`, `LoginRefused`, `NoAgentAccepted`). |
| `Catalog` | ~160 | One section (live, films or series) of one profile: categories + items, kept in memory and on disk, loaded on background threads. Also loads a series' episodes. Owns the thread pools. |
| `Store` | ~145 | Everything the user sets up, in SharedPreferences `"qtv"`: servers, profiles, active profile, favourites, live format, User-Agent. Also gives each profile its cache folder. |
| `Errors` | ~30 | Turns any exception into one sentence in the user's language. The only place error wording is chosen. |
| `MainActivity` | ~410 | Launcher activity. Three columns: menu, categories, items. Search, favourites, opens the player or a series. |
| `SeriesActivity` | ~140 | One series: seasons left, episodes right. Builds the episode queue for the player. |
| `PlayerActivity` | ~350 | Full-screen ExoPlayer: queue, zapping, fallbacks (other live format, other servers, reconnects), error box, unsupported-video notice, OSD. |
| `SettingsActivity` | ~390 | Profiles, servers, options. Built in code (no XML layout), rebuilt after each change. |
| `Secret` | ~80 | Encrypts and decrypts the profiles' passwords with an AES-GCM key in the Android Keystore; plain-text values from older versions pass through, for migration. |
| `SystemBars` | ~40 | `pad(root)`: adds the status bar, navigation bar and cutout sizes to a screen's root padding. Needed from Android 15, where apps targeting API 35+ are drawn edge to edge under transparent bars; on older Android the insets are zero and nothing changes. Used by the main screen, the series screen and Settings; the player is full screen. |
| `FourCcFix` | ~150 | A Media3 `ExtractorsFactory` wrapper that names the codec of `video/x-unknown` tracks (old XviD/DivX MKV rips) from the first frame. |

How they connect:

```
MainActivity ──Catalog.load()──▶ Catalog ──Xtream.download()/login()──▶ panel (player_api.php)
     │   │                         │ disk: files/cache/<profile id>/…
     │   └──Store (profiles, favourites, options); "ui" prefs (open section/category)
     ├──▶ SettingsActivity ──Store, Catalog.IO (tests), Xtream.ping()/login()
     ├──▶ SeriesActivity ──Catalog.episodes()──▶ panel (get_series_info)
     └──▶ PlayerActivity.start(queue, index, userAgent, mirrors)   (also from SeriesActivity)
              └── ExoPlayer + DefaultHttpDataSource + FourCcFix + FFmpeg renderers
Errors.text() is called by MainActivity, SeriesActivity and SettingsActivity to show any exception.
```

Threads (`Catalog`):

- `Catalog.IO`: fixed pool of 3 threads. Loading/parsing lists and episodes; also used by Settings for the server
  speed test and the login test.
- `Catalog.NET` (private): cached pool. Runs the categories download in parallel with the items download. Kept
  apart from `IO` because the `IO` task waits on it (one shared pool could deadlock).
- `Catalog.MAIN`: main-thread `Handler`; every `Catalog` callback arrives on the main thread.

## 4. The Xtream API

All requests are HTTP GET with the login in the query string or path. Constants: `Xtream.LIVE = 0`,
`MOVIES = 1`, `SERIES = 2`. They are used as list indexes and in cache file names and pref keys, so never change
their values.

### Server address: `Xtream.base(server)`

Turns whatever the user typed or pasted into `scheme://host[:port]`:

1. Trim; empty gives `""`.
2. No `http://`/`https://` (case-insensitive): prefix `http://`.
3. Cut at the first `?`.
4. Cut at `/player_api.php`, `/get.php`, `/panel_api.php`, `/xmltv.php` or `/c/` if found past position 8 (so a
   host is never cut).
5. Strip trailing `/`.

So an API link or an M3U `get.php` link both become the bare server address.

### URL shapes

`enc()` URL-encodes username and password as UTF-8, with spaces as `%20` (not `+`).

| Purpose | URL (built by) |
|---|---|
| Login / account | `<base>/player_api.php?username=U&password=P` (`api(…, null)`) |
| Live categories / channels | `…&action=get_live_categories` / `get_live_streams` |
| Film categories / films | `…&action=get_vod_categories` / `get_vod_streams` |
| Series categories / series | `…&action=get_series_categories` / `get_series` |
| One series' episodes | `…&action=get_series_info&series_id=<enc id>` (`Catalog.episodes`) |
| Ping | `<base>/player_api.php` with no login (`ping()`) |
| Live stream | `<base>/live/U/P/<stream_id>.<ts or m3u8>` (`streamUrl`) |
| Film | `<base>/movie/U/P/<stream_id>.<container_extension>` |
| Episode | `<base>/series/U/P/<episode id>.<container_extension>` |

In `streamUrl`, a missing extension becomes `ts` for live and `mp4` for films and episodes.

### HTTP details: `Xtream.open()`

- `HttpURLConnection`, redirects followed, headers `User-Agent: <agent>`, `Accept-Encoding: gzip`,
  `Connection: close` (panels close idle sockets; a reused one then fails).
- `body()` wraps the stream in a 64 KB `BufferedInputStream`, and in `GZIPInputStream` when the response says
  `Content-Encoding: gzip`.

| Call | Connect timeout | Read timeout |
|---|---|---|
| `download()` (lists, episodes) | 15 s | 60 s |
| `loginOnce()` | 10 s | 15 s |
| `ping()` | 5 s | 5 s |

### Login and User-Agent fallback: `Xtream.login(server, user, pass, userAgent)`

- `DEFAULT_UA = "okhttp/4.12.0"`. `AGENTS` (in order): the default, a desktop-Chrome-on-Android-tablet string,
  `Dalvik/2.1.0 (Linux; U; Android 11)`, `IPTVSmartersPlayer`.
- The list tried is: the given agent (or the default if empty), then every `AGENTS` entry not already in it.
- For each agent, `loginOnce()`: a non-2xx code throws `HttpStatus`; a `Content-Type` containing `html` throws
  `NotJson`; otherwise the body is parsed by `parseAccount()`.
- The first agent that gets any parsed answer wins, **even a refused login** (`Account.auth == false`). Its agent is
  put in `Account.agent`.
- If every agent throws, `NoAgentAccepted` is thrown. Its `tried` text lists each attempt as
  `\n• <agent, cut to 24 chars + …>: <exception class>[ <HTTP code>]`.
- `login()` does not itself save the agent. Callers do: `Catalog.load()` (after a failed download) and
  `SettingsActivity.testLogin()` call `Store.setUserAgent(a.agent)` when it differs from the stored one.

`parseAccount()` reads only `user_info`: `auth` (`1` = true), `status`, `exp_date` (seconds since 1970, parsed as a
`long`), `max_connections`, `active_cons`, `allowed_output_formats` (array). Anything that is not an object reads
as a refused login. `Account.formats` is parsed but not used anywhere yet.

### Typed errors (bottom of `Xtream.java`)

| Exception | Thrown when |
|---|---|
| `HttpStatus(code)` | The server answered a non-2xx code (download or login). |
| `NotJson` | Login `Content-Type` is HTML, or a downloaded list's first non-blank byte is not `[` or `{`. |
| `LoginRefused` | Thrown by `Catalog.load()` when the fallback login answers `auth == false`. |
| `NoAgentAccepted(tried)` | No User-Agent got a parseable answer. |

## 5. Lists: download, parsing, cache, refresh

### Download: `Xtream.download(url, dest, ua)`

- Writes to `dest.part`, then renames to `dest` only when complete, so a failed refresh keeps the old cache.
- Checks the first chunk: after leading whitespace it must start with `[` or `{`, else `NotJson` (block or
  parking pages).
- One retry on a fresh connection when the first try fails with `EOFException`, `SocketException`, or an
  `IOException` whose message contains `unexpected end of stream`.

### Parsing (streaming, `Xtream.parse*`)

Lists can be huge (the code comments mention 50,000 channels and 200,000 films), so a lenient Gson `JsonReader`
reads them field by field and keeps only what the app uses. The manifest sets `largeHeap="true"` for the parsed
film list.

- `text(reader)` reads any JSON value as text: numbers without a trailing `.0`, `null` and `false` as `""`,
  `true` as `"1"`, objects/arrays skipped as `""`. `number(text)` gives an `int`, `0` if empty or not a number.
- `parseCategories`: array of `{category_id, category_name}`. Entries without an id are dropped; names trimmed.
- `parseItems(reader, kind)`: array of objects. Id is `stream_id` (live, films) or `series_id` (series). Picture
  is the first non-empty value of `stream_icon` or `cover`. Also `name` (trimmed), `category_id`,
  `container_extension`, `num` (panel's channel number, `0` if none). Entries without an id are dropped. Panels
  differ: an empty `name` falls back to `title`, and an empty or missing `category_id` falls back to the first
  entry of a `category_ids` array (newer panels such as XUI.one).
- `parseEpisodes`: from `get_series_info`, reads only `episodes`, which is either an object keyed by season
  number or an array of season arrays (season = position, from 1). Per episode: `id`, `title`, `container_extension`,
  `season` (overrides the key/position when present), `episode_num`, `info.plot` (`info` may be an empty array).
  Returns a `TreeMap`, so seasons come sorted. `plot` is stored but nothing shows it.
- Any top-level value of the wrong type gives an empty result, not an error.
- `byCategory(items)`: `LinkedHashMap` category id → items, in list order.

### Catalog: memory, disk, panel

`Catalog.load(store, profile, kind, force, callback)`:

1. **Memory.** `MEMORY` map keyed `"<profile id>/<kind>"`. If present and not `force`, the callback runs at once
   (synchronously, on the caller's thread).
2. **Disk.** `files/cache/<profile id>/cats_<kind>.json` and `items_<kind>.json`: the panel's raw JSON. Used when
   both exist and not `force`.
3. **Panel.** If `force` or a file is missing: `fetch()` downloads categories (on `NET`) and items (on the `IO`
   thread) at the same time, with the stored User-Agent.
   - If `fetch()` fails for any reason: `Xtream.login()` with the stored agent. A refused login throws
     `LoginRefused`. If the agent that answered is the stored one, the original error is rethrown. Otherwise the
     new agent is saved (`Store.setUserAgent`) and `fetch()` runs once more with it.
4. The files are parsed into a `Catalog` and put in `MEMORY`.
5. On any error the code still tries to read the old files, so the callback can get **both** a catalogue (old
   list) and an error. `ExecutionException` is unwrapped to its cause.

A `Catalog` holds `kind`, `categories`, `items` (both unmodifiable, panel order), `byCategory`, and `updated` (the
items file's last-modified time, shown as "x minutes ago").

`Catalog.forget(profile)` drops that profile's entries from `MEMORY` only; disk files stay.

### Episodes: `Catalog.episodes(store, profile, seriesId, force, cb)`

File `files/cache/<profile id>/series_<seriesId>.json`. Downloaded only if `force` or the file is missing, then
parsed. No User-Agent fallback here, and no "old copy after error" (the callback gets `null` + error).

### When things are refreshed

| Trigger | Effect |
|---|---|
| First open of a section with no cache | Downloads that section. |
| **Refresh** button (main screen) | `load(true)`: downloads the **open section only** (categories + items). Series episode files are not touched. |
| Active profile changed, or its server/user/password changed (detected in `MainActivity.onResume`) | `Catalog.forget(old profile)`, then the section is loaded again: from the **disk cache** if present. |
| Settings → **Clear saved lists** | Deletes every profile's `files/cache/<id>/` folder (lists and episodes) and forgets memory. Next load downloads again. |
| Delete a profile | Deletes its cache folder and forgets memory. |
| Series screen, error with nothing cached, tap the message | `load(true)` for that series. |

There is no automatic, timed refresh.

## 6. Storage: preferences and files

### SharedPreferences `"qtv"` (`Store`)

| Key | Type | Default | Content |
|---|---|---|---|
| `servers` | String (JSON array) | `"[]"` | `[{name, url}]`. `url` is already cleaned by `Xtream.base()` when saved from Settings. |
| `profiles` | String (JSON array) | `"[]"` | `[{id, name, server, user, pass}]`. `server` holds the server **address**, not its name. `pass` is encrypted (`Secret`: `qtv-enc1:` + base64 of IV and AES-GCM ciphertext, key `qtv_passwords` in the Android Keystore); a value without the prefix is a plain-text password from an older version, read as it is and saved again encrypted by `Store.profiles()`. If the Keystore cannot encrypt, the password is kept as it was, so it is never lost. |
| `active` | String | `""` | Id of the active profile. `Store.active()` falls back to the first profile, else `null`. |
| `fav_<profile id>_<kind>` | String set | empty | Favourite keys: `cat:<category id>` and `ch:<item id>` (channel, film or series). |
| `live_format` | String | `"ts"` | `"ts"` or `"m3u8"`. |
| `ua` | String | `Xtream.DEFAULT_UA` (`okhttp/4.12.0`) | User-Agent for the panel and the streams. Blank input saves the default. |

Unreadable JSON in `servers`/`profiles` gives an empty list. A profile id is `Store.newId()`: the first 8
characters of a random UUID; it names the cache folder and the favourite keys.

### SharedPreferences `"ui"` (`MainActivity`)

| Key | Type | Content |
|---|---|---|
| `kind` | int | The open section (`0` live, `1` films, `2` series). Default live. |
| `cat_<profile id>_<kind>` | String | The open category of that section (may be one of the built-in ids below). |

### Files

| Path | Written by | Content |
|---|---|---|
| `files/cache/<profile id>/cats_<kind>.json` | `Catalog` | Raw `get_*_categories` JSON. |
| `files/cache/<profile id>/items_<kind>.json` | `Catalog` | Raw `get_live_streams` / `get_vod_streams` / `get_series` JSON (can be tens of MB). |
| `files/cache/<profile id>/series_<series id>.json` | `Catalog.episodes` | Raw `get_series_info` JSON. |
| `…/*.part` | `Xtream.download` | Download in progress; renamed when complete. |
| Glide's own cache | Glide | Channel logos and posters (Glide defaults; not cleared by "Clear saved lists"). |

### Backup

`android:allowBackup="false"`. `res/xml/backup_rules.xml` (Android 11 and older) and
`res/xml/data_extraction_rules.xml` (12+, cloud and device transfer) exclude all shared prefs, files and
databases, because the prefs hold passwords.

## 7. Screens and navigation

All activities extend plain `Activity`, use `Theme.Qtv` (dark, `android:Theme.Material.NoActionBar`), and are
locked to `sensorLandscape` with `configChanges` set, so turning the device does not recreate them. Colours
(`res/values/colors.xml`): `bg #0E0F13`, `panel #15171D`, `panel2 #1B1E26`, `text #F2F2F5`, `dim #9AA0AE`,
`accent #3D8BFF`. Rows use `drawable/row_bg` (rounded; blue-grey when selected, grey when pressed or focused).

**Launcher icon** (`mipmap-anydpi-v26/ic_launcher.xml`, adaptive): a white Q around a play symbol (`drawable/ic_fg`,
inside the safe zone) on blue broadcast waves (`drawable/ic_bg`); `drawable/ic_mono` is the same Q for themed icons.
**Banner** (`drawable/banner`, 320×180 dp, `android:banner`): the same design as wide artwork for launchers with 16:9
tiles, without text, as launchers name the tile. All are vectors with gradients.

### Main screen: `MainActivity`, `layout/activity_main.xml`

Three columns, left to right:

| Column | Width | Content |
|---|---|---|
| Menu | 200 dp, `panel` | Profile name (22 sp bold); a status line (14 sp, errors); **Live**, **Movies**, **Series** (`NavBig`: 92 dp tall, 24 sp bold, icon); spacer; **Refresh** with the last-download time under it (`NavSmall`); **Settings** (`NavSmall`). |
| Categories | 320 dp | RecyclerView of `item_category` rows (64 dp): name (20 sp, 2 lines), item count, star (56 dp). |
| Items | rest | Search box (60 dp, 20 sp) above a RecyclerView of items, with a progress spinner and an "empty" message on top. |

**Category column order** (`showCategories`): `★ Favourites` (id `"\0fav"`), `All` (id `"\0all"`), the user's
favourite categories, then the other categories, each group in panel order. The two built-in ones hide their star
(the leading `\0` marks them). Counts: `All` = all items; `★ Favourites` = number of `ch:` keys saved; others =
items in that category.

**Which category opens:** the remembered one (`ui` prefs) if it still exists; otherwise `★ Favourites` if there
are favourite items, else the first real category, else `All`.

**Items column:**

- **Live:** a vertical list of `item_channel` rows (76 dp): logo (96×56 dp, Glide at 200 px), the panel's
  channel number (blank if 0), name (21 sp, one line), star (64 dp).
- **Movies and Series:** a poster grid (`item_poster`: 220 dp poster, centre-cropped, Glide at 300 px; title 17 sp,
  two lines). Column count = `max(2, (screen width dp − 520) / 170)`.
- `★ Favourites` shows the section's items whose `ch:` key is saved, in panel order.
- **Search** (`afterTextChanged`, lower-cased, trimmed): when not empty it searches the **whole section**, not
  just the open category, by case-insensitive substring of the name.
- Empty message: `fav_hint` when `★ Favourites` is open with no search, else `empty`.

**Touch actions:**

| Action | Result |
|---|---|
| Tap Live / Movies / Series | `showSection()`: saves `kind`, highlights the button, sets list or grid, loads (memory → disk → panel). |
| Tap Refresh | Downloads the open section again; time line shows `Updating…`. |
| Tap Settings | Opens `SettingsActivity`. |
| Tap a category | Opens it, remembers it, scrolls the items to the top. |
| Tap a category's star | Toggles `cat:<id>`; the column is rebuilt so it moves up or down. |
| Tap a channel row | Opens the player with the **whole visible list** (after search) as the queue, starting at that channel. |
| Tap a channel's star | Toggles `ch:<id>`; refreshes the row (or the list if `★ Favourites` is open) and the favourites count. |
| Tap a film poster | Opens the player with that film alone. |
| Tap a series poster | Opens `SeriesActivity` with the series id and name. |
| Long-press a film or series poster | Toggles it as a favourite, with a toast (`Added to favourites` / `Removed from favourites`). Posters show no star. |

**Status lines** (`updateStatus`): under the profile name, empty when fine; after an error `No data: <error>` (no
list) or `Showing the old list: <error>`. Under Refresh: the relative time of the items file
(`DateUtils.getRelativeTimeSpanString`, in the device's language), or `Failed` when there is no list and an error.
Load errors also show as a long toast `Error: <error>`.

**Lifecycle:** `onCreate` reads `kind` from `ui`. `onResume` re-reads the active profile; with none it shows
`no_profile` and empty columns. It reloads only if the profile or its server/login changed (or nothing is loaded);
otherwise it only updates the time line. A load result for a section the user has already left is ignored.

### Series screen: `SeriesActivity`, `layout/activity_series.xml`

- Title (28 sp bold) = the series name from the intent (`EXTRA_ID = "id"`, `EXTRA_NAME = "name"`).
- Left (220 dp): seasons (`Season N`, rows built in code from `simple_list_item_1`, 21 sp, at least 64 dp).
- Right: episodes of the open season (`<number>.  <title>`, or `Episode N` when the title is empty; 20 sp).
- Opens on the first (lowest) season. Tap a season to switch.
- Tap an episode: plays it with **the rest of the open season** as the queue (the whole season, starting at the
  tapped one). Player titles are `<series> · S<season> E<number>[ · <episode title>]`.
- On error with nothing loaded: `Error: <error>` + `Tap to try again`; a tap downloads again (`force`). With no
  seasons and no error: `No episodes.`
- Uses `store.active()` at open time; finishes at once if there is no profile.

### Player: `PlayerActivity`, `layout/activity_player.xml`

Full screen, black (`Theme.Qtv.Player`). On top of the `PlayerView` (buffering spinner always shown): a round back
button (64 dp, top-left), the OSD banner (28 sp bold, top centre) and the error box (22 sp, centre). Details in
[section 8](#8-the-player).

### Settings: `SettingsActivity` (built in code)

One scrolling column, padding 28 dp, rebuilt by `build()` after every change. Section titles 26 sp bold; rows at
least 72 dp with a 21 sp title and a 15 sp dim line; buttons at the row end; blue `+ …` action lines 20 sp.

| Section | Rows | Actions |
|---|---|---|
| **Profiles** | One per profile: `✓  <name>` when active (also highlighted), sub-line `<server name> · <username>`. Server name is looked up by address; the address shows if the server was deleted. | Tap row: make it active. **Edit**. **Delete** (confirm; also deletes its cache folder). `+  New profile`. |
| **Servers** | One per server: name, sub-line address plus the last speed-test result (`testing…`, `<n> ms` or `no answer`). | Tap row: edit. **Test** (ping). **Delete** (confirm). `+  Add server`. `Test all` (only with 2+ servers). |
| **Options** | `Live channel format`: `TS (starts faster)` or `HLS / m3u8`. `User-Agent`: current value. `Clear saved lists`. | Tap format: toggles ts ⇄ m3u8. Tap User-Agent: dialog with a text field (blank = default). Tap Clear: deletes all list caches, toast `Lists cleared`. |

**Server dialog** (`editServer`): name and address fields. Save keeps the dialog open with `The address is
missing` if `Xtream.base()` gives `""`. An empty name becomes the address without `http(s)://`. Editing an
address moves every profile that used the old address to the new one. After saving, if there are no profiles yet,
the profile dialog opens.

**Profile dialog** (`editProfile`): name, a server dropdown (saved servers by name), username, password (hidden;
`Show password` checkbox), **Test connection** and a result line. Username and password fields allow autofill;
other fields opt out. Save needs a username (`The username is missing`); an empty name becomes the username. A
new profile becomes active; so does any profile when there is no active one or only one profile. Editing forgets
the profile's in-memory lists. Opening it with no servers opens the server dialog instead.

**Test connection** (`testLogin`, on `Catalog.IO`): `Xtream.login()` with the stored agent. If another agent
answered, it is saved and the result starts with `User-Agent changed to: <agent>`. Then `Refused: wrong username
or password`, or `OK · <status>` (status empty → `active`), `· valid until <date>` if an expiry is given, and
`· <active>/<max> connections` if a maximum is given. Errors show `Error: <Errors.text>`.

**First start:** if there are no servers, Settings opens the server dialog by itself; the main screen shows
`No profile yet. Open Settings…` until a profile exists.

### Remote / keyboard

- The main and settings screens have no key handling of their own. Menu buttons, rows and posters are
  `focusable`, and `row_bg` draws the focused state, so Android's default D-pad focus moves between them.
- The player handles keys only for live entries: `CHANNEL_UP` / `DPAD_UP` = next channel, `CHANNEL_DOWN` /
  `DPAD_DOWN` = previous. Other keys (Back, Enter…) go to the default handling.

## 8. The player

### Starting it: `PlayerActivity.start(from, queue, index, userAgent, mirrors)`

A queue can hold tens of thousands of channels, too much for an `Intent`, so it is passed through **static fields**
(`pendingQueue`, `pendingIndex`, `pendingUserAgent`, `pendingMirrors`). Only `index` is saved in
`onSaveInstanceState`. If the process died and the queue is empty, the activity finishes.

`Entry(title, url, altUrl, live)`:

| From | Queue | `url` | `altUrl` |
|---|---|---|---|
| Live channel | Every item visible in the items column, starting at the tapped one | `/live/…/<id>.<live_format>` | Same channel in the other format (`ts` ⇄ `m3u8`) |
| Film | The film alone | `/movie/…/<id>.<ext>` | `null` |
| Episode | The open season, starting at the tapped one | `/series/…/<episode id>.<ext>` | `null` |

`mirrors(store, profile)`: `base(profile.server)` first, then every other saved server's `base(url)`, each once,
blanks skipped.

### ExoPlayer setup (`onStart`; released in `onStop`, so nothing plays in the background)

- `DefaultHttpDataSource.Factory`: stored User-Agent, cross-protocol redirects allowed (panels redirect films to
  http or https hosts), connect 10 s, read 20 s.
- `DefaultRenderersFactory` with `EXTENSION_RENDERER_MODE_ON` (platform decoders first, then extension
  decoders) and decoder fallback on.
- `DefaultMediaSourceFactory(http, new FourCcFix())`.
- `DefaultLoadControl` buffers: min 15 s, max 50 s, **1.5 s to start**, 3 s after a rebuffer (quick zapping).
- Screen kept on (`setKeepScreenOn` + `FLAG_KEEP_SCREEN_ON`); system bars hidden with immersive-sticky flags,
  re-hidden whenever the window regains focus.
- Controller auto-hide after 3 s.

### Controls, gestures, OSD

- One tap on the video shows or hides the controls (a `GestureDetector` on the `PlayerView`; the controls' own
  buttons still get their touches).
- The back button follows the controller's visibility; tapping it closes the player. The system Back also works.
- **Zapping** (live only): a vertical fling faster than 800 px/s and at least 1.5× more vertical than horizontal.
  Swipe up = next, down = previous. The queue wraps around at both ends. Keys: see Remote above.
- **OSD:** on every `play()`, the banner shows `<position in queue>  <name>` for live (the position, not the
  panel's channel number) or the title for films/episodes, for 3.5 s.
- **Next episode:** when an entry that is not live reaches `STATE_ENDED` and there is a next entry, it plays.
- `STATE_READY` resets the reconnect counter and hides the error box.

### Fallbacks: `failed(PlaybackException)`

State per entry: `usingAlt`, `mirror` (index into mirrors), `retries`, `lastProblem` (one line per failure). It is
reset when another entry starts; a retry of the same entry keeps it. Each `play()` rewrites the URL to the current
mirror (`onMirror`: replaces the leading `mirrors[0]` with `mirrors[mirror]`; the path with the login is unchanged)
and uses `altUrl` when `usingAlt`.

On each failure, in order:

1. Append `describe(e)` to `lastProblem`.
2. **Other live format:** live, not yet on `altUrl`, `altUrl` exists and `retries == 0` → switch to `altUrl`, play.
3. **Next server:** the error code is `ERROR_CODE_IO_BAD_HTTP_STATUS`, `IO_NETWORK_CONNECTION_FAILED` or
   `IO_NETWORK_CONNECTION_TIMEOUT`, and another mirror is left → next mirror, `usingAlt = false`, `retries = 0`,
   play (so on a live channel step 2 runs again on the new server).
4. **Reconnect** (live only): up to 3 times, after 1.5 s, 3 s, 4.5 s.
5. **Error box:** `Could not play` + every collected line + `Tap to try again`. `mirror` and `usingAlt` reset,
   `lastProblem` cleared. Tapping the box plays the same entry again.

`describe()` walks the cause chain: `InvalidResponseCodeException` → `HTTP <code> on <host>`; other
`HttpDataSourceException` → `no connection to <host>`; otherwise the Media3 error code name (for example
`ERROR_CODE_DECODING_FAILED`, not translated). **Never** the full URL, because it holds the username and password.

### Unsupported video notice: `checkVideo(Tracks)`

On every track change, each video track's format is logged (`Log.i`, tag `QTV`:
`video track i: <mime>, <codecs>, <w>x<h> support=<…>`, no URL). If the first video group is not supported, the
error box shows `This device cannot show this video (<format>). The sound keeps playing.` for 8 s.

## 9. Decoding

- **Order:** platform (hardware) MediaCodec decoders first, then the FFmpeg extension
  (`EXTENSION_RENDERER_MODE_ON`), with decoder fallback enabled.
- **Audio:** the code comments and README name AC3, E-AC3 and DTS as audio that budget devices often lack and FFmpeg
  covers (`FfmpegAudioRenderer`).
- **Video through FFmpeg:** the Jellyfin AAR (1.3.1+2) also contains `ExperimentalFfmpegVideoRenderer`, and
  Media3 1.3.1's `DefaultRenderersFactory` loads it by reflection in extension mode; the R8 rule keeps the whole
  `decoder.ffmpeg` package. So FFmpeg video decoding may be tried for a video format the hardware lacks. Which
  video codecs that build includes is not documented in this repo. (The code comments only speak of audio.)
- **Native libraries:** only `armeabi-v7a` and `arm64-v8a` are packaged. A device whose Android runs only 32-bit
  apps uses `armeabi-v7a`.
- **Hardware video decoders:** `FourCcFix` exists so that a hardware decoder for MPEG-4 Part 2, MPEG-2 or H.264 can
  take old MKV rips whose codec Media3 cannot name.

### FourCcFix (`FourCcFix.java`)

Problem: old XviD/DivX rips (or MPEG-2/H.264) in MKV use a "VFW FourCC" codec id, which Media3's MKV extractor
labels `video/x-unknown`, so the film plays as sound over a black screen.

How it works:

1. `FourCcFix` implements `ExtractorsFactory` and wraps every extractor from `DefaultExtractorsFactory` in
   `Wrapped`, which passes everything through but wraps each `TrackOutput` in `Fixing`.
2. `Fixing.format()`: a format whose sample MIME type is `video/x-unknown` is **held back**; any other format
   passes through unchanged.
3. On the first sample data after a held format, `resolve()` copies the bytes and calls `detect()`, then sends the
   format with the detected MIME type (and codec data, if any) and logs `unknown FourCC video read as <mime>` (tag
   `QTV`). If nothing is detected, the original format is sent unchanged.
4. `detect(bytes, n)` scans start codes `00 00 01 xx` in the first 4096 bytes:

| Start code | Result |
|---|---|
| `B0` (VOS), `B5` (VO), `20`–`2F` (VOL) | `video/mp4v-es`, with codec data = bytes before the first `00 00 01 B6` (if found at > 0) |
| `B6` (picture, no header first) | `video/mp4v-es`, no codec data |
| `B3` (sequence header) | `video/mpeg2` |
| low 5 bits = 7, 9 or 5 (H.264 SPS, AUD, IDR) | `video/avc` |

The README Play Store checklist warns to retest `FourCcFix` after a Media3 upgrade, because it implements Media3's
extractor interfaces.

## 10. Texts and translation

- Every text the user sees is in `res/values/strings.xml` (English, the default). `res/values-pt/strings.xml` is
  Portuguese (Portugal), picked automatically when the device is set to Portuguese.
- Two strings are `translatable="false"` and exist only in English: `app_name` ("Q TV") and `user_agent`
  ("User-Agent"). Every other string has a Portuguese version.
- Groups in `strings.xml`: main screen, errors (`err_*`, used only by `Errors.java`), player, series, settings.
- `Errors.text(context, throwable)` mapping (an `ExecutionException` is unwrapped first):

| Exception | String |
|---|---|
| `UnknownHostException` | `err_unknown_host` |
| `SocketTimeoutException` | `err_timeout` |
| `ConnectException` | `err_connect` |
| `Xtream.HttpStatus` | `err_http` (with the code) |
| `Xtream.NotJson` | `err_not_json` |
| `Xtream.LoginRefused` | `err_login` |
| `Xtream.NoAgentAccepted` | `err_agents` (with the list of tries) |
| anything else | the exception's own message, else its class name (not translated) |

- Screens wrap errors as `error_prefix` (`Error: %1$s`), `no_data`, `old_list` or `tap_retry`.
- Not translated by design or by omission: the player's Media3 error code names, the `NoAgentAccepted` try list
  (class names), and fallback system messages.
- Dates: `valid until` uses `DateFormat.getDateInstance()`; the Refresh time uses `DateUtils`. Both follow the
  device's locale.

## 11. How to add a string, a setting, a screen

### A string

1. Add it to `res/values/strings.xml` in the right group, in English. Use positional placeholders (`%1$s`,
   `%1$d`).
2. Add the same name, translated, to `res/values-pt/strings.xml` (same placeholders). Mark it
   `translatable="false"` only if it must never change by language.
3. Error wording for a new exception type goes in `Errors.text()` with an `err_*` string, never in the network code.
4. Update [section 10](#10-texts-and-translation) if it is an error mapping.

### A setting

1. `Store`: a getter with a pref key and a default, and a setter (`prefs.edit().put…().apply()`), next to
   `liveFormat()` / `userAgent()`.
2. `SettingsActivity.build()`, Options section: a `row(title, value)` with a click listener that saves and calls
   `build()` (toggle like the live format, or an `AlertDialog` with `field()` like the User-Agent).
3. Strings in both languages.
4. Read the value where it is used (for the player, pass it through `PlayerActivity.start()` or read `Store` in
   the activity).
5. Add the key to the table in [section 6](#6-storage-preferences-and-files).

### A screen

1. A new `Activity` subclass in `home.qtv` (the app uses plain `Activity`, not AppCompat).
2. Register it in `AndroidManifest.xml` with `android:screenOrientation="sensorLandscape"`,
   `android:configChanges="orientation|screenSize|keyboardHidden"` and `tools:ignore="DiscouragedApi"`, like the
   others.
3. A layout in `res/layout/` using the colours in `colors.xml`, `row_bg` for tappable rows, and large text
   (20 sp+).
4. Network or disk work on `Catalog.IO`, results posted to the main thread; errors through `Errors.text()`.
5. Data that has to cross to it in large amounts goes the way `PlayerActivity.start()` does (static fields), not in
   the `Intent`.
6. Describe it in [section 7](#7-screens-and-navigation) and [section 3](#3-architecture).

### After any change

Run `./gradlew testDebugUnitTest lintRelease assembleRelease`, install on a device, and update this file and
the change log.

## 12. Known limits and open items

### By design or not yet built

- Landscape only, laid out for a 10" tablet (two fixed columns of 200 + 320 dp).
- Only the Xtream player API; no M3U, EPG, catch-up, resume position for films, or details/plot screen
  (`Episode.plot` and `Account.formats` are parsed but unused).
- No automatic refresh; the Refresh button covers the open section only.
- Logos and posters are loaded by Glide with its default HTTP client, not with the stored User-Agent.
- The player queue lives in static fields: after the process is killed in the background, the player closes
  instead of resuming.
- The OSD shows the position in the queue, not the panel's channel number.
- Passwords are encrypted with a Keystore key; if the Keystore is reset (or the prefs are copied to another device), they
  read back empty and the user types them again.

### Things in the code that look wrong (not fixed yet)

1. **Tap to try again on a live channel skips most fallbacks.** The error branch of `failed()` resets `mirror`,
   `usingAlt` and `lastProblem` but not `retries` (left at 3), and `play()` on the same entry keeps it. The retry
   therefore skips the other-format step (needs `retries == 0`) and all reconnects; only the server fallback runs.
2. **Changing a profile's server or login shows the old account's lists.** `MainActivity.onResume` forgets the
   memory copy, but the disk cache (same profile id) is read back until the user presses Refresh.
3. **Series episodes are never refreshed.** `series_<id>.json` is downloaded once; Refresh does not touch it, so
   new episodes of a running series stay hidden until "Clear saved lists". `get_series_info` also has no
   User-Agent fallback.
4. **Favourites hint in Movies/Series.** `fav_hint` says to tap a channel's star, but posters have no star (long
   press instead), and nothing marks a favourite poster.
5. **★ Favourites count** counts saved `ch:` keys, including items no longer in the panel's list.
6. **Editing a profile whose server was deleted** pre-selects the first server in the dropdown, and Save silently
   moves the profile to it.
7. **Deleting a profile** leaves its `fav_<id>_<kind>` keys and `ui` `cat_<id>_<kind>` keys in prefs.
8. **Series episode tap** passes `getBindingAdapterPosition()` without checking for `NO_POSITION` (-1), which
   would crash `queue.get(-1)` in the player.
9. **`Catalog.fetch()`** does not wait for or cancel the categories download when the items download fails, so the
   User-Agent retry can write the same `cats_<kind>.json.part` concurrently. `.part` files are not deleted after a
   failed download.
10. **The 8 s "cannot show this video" box** uses the same view as the error box, so tapping it restarts the stream.
11. **D-pad Up/Down always change channel** on live, even when the controller is showing, so a remote cannot move
    focus up or down inside the controls.
12. **A live stream that ends without an error** (`STATE_ENDED`) is not reconnected; only errors trigger
    fallbacks.
13. **`FourCcFix.detect()` edge cases:** `B5` also starts MPEG-2 extension headers, so an MPEG-2 first frame without
    a sequence header (picture start, then `B5`) would be read as MPEG-4 Part 2; and the H.264 test (`code & 0x1F`
    in 5/7/9) also matches MPEG-2 slice codes. Only `video/x-unknown` tracks are affected.
14. **The main screen keeps showing lists after "Clear saved lists"** until a section switch or Refresh, because
    `onResume` sees no profile change and keeps its `catalog` field.

### README differences

- README "Things worth knowing → Servers" says the player tries the other servers on "an HTTP 5xx, a refused
  connection…". The code moves to the next server on **any** bad HTTP status (4xx too), a failed connection or a
  connection timeout.
- README and code comments describe FFmpeg as covering audio; Media3 1.3.1 also loads the FFmpeg video renderer
  from the same library (see [section 9](#9-decoding)). The README's build note does say "audio and
  video decoders".

### Before a Play Store release

The full checklist is in [README.md → Before publishing on Google Play](README.md#before-publishing-on-google-play).
In short: a permanent application id and package; own name and icon; `targetSdk` kept at Play's current rule
(36 now); a 16 KB-aligned FFmpeg build when Play requires it (retest `FourCcFix`); edge-to-edge insets for the main screen and Settings; a real
upload key and an `.aab`; an IPTV-safe listing and a privacy
policy; keep cleartext traffic (explain in review); portrait layouts or a tablet-only listing; update the
dependencies; more languages by copying `strings.xml`.

---

## Change log

Newest last. One line per change: what changed, and which sections of this file were updated.

- First version: the app (9 Java classes, 9 unit tests) and this reference, written from the code.
- Prepared for a public repository: GPL-3.0 `LICENSE`, `AGENTS.md`/`CLAUDE.md`, `.gitignore`, README sections on
  documentation, privacy and licence, doc comments on both test classes. Section 2 (Privacy and secrets).
- Comments, strings, tests and docs no longer tied to one device; test data uses
  neutral channel names. Sections 1, 2, 7, 8, 9, 10 and 12.
- Parser accepts `title` for the name and a `category_ids` array for the category; `XtreamTest` rewritten around
  the general Xtream Codes API with made-up samples in every panel variant (15 tests). Sections 2 and 4.
- Targets Android 16 (`compileSdk`/`targetSdk` 36, `minSdk` still 26): Android Gradle plugin 9.2.1, Gradle 9.4.1.
  Unit tests run as `testDebugUnitTest` (the plugin no longer creates release unit tests). Section 2.
- Edge to edge: new `SystemBars.pad` keeps the main screen, series and Settings clear of the system bars on Android
  15+ (no change on older versions). Section 3.
- Landscape kept on tablets under Android 16 with the temporary `PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY` opt-out
  (manifest); portrait layouts are needed before targeting API 37.
- Release signing: `app/build.gradle` signs with the upload key named in `keystore.properties` (never committed;
  `keystore.properties.example` shows the keys) and falls back to the debug key without it. README, "Signing a release".
- Passwords encrypted with a Keystore key (`Secret`); plain-text ones from older versions are re-saved encrypted on first
  read. Sections 3, 6 and 12.
- Lint fails the build on errors (`abortOnError true`); there are none, only warnings. Section 2.
- New launcher icon (a Q around a play symbol) and a 16:9 `banner` that fills a launcher's wide tile. New drawables
  `ic_bg`, `ic_mono` and `banner`, `ic_fg` redrawn. Section 7.
- Docs checked against the code: README names the right SDK platform (36) and lists `Secret` and `SystemBars`; test
  count; the git workflow is in AGENTS.md. Section 2.
