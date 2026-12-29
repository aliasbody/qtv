# AGENTS.md

Instructions for coding agents working in this repository: Claude Code, Codex, Gemini CLI, Cursor, Copilot and
others. People should start with [README.md](README.md).

## First: which job are you doing?

| You were asked to | Do this |
|---|---|
| Install or update the app on someone's Android device | Follow [Install on a device](#install-on-a-device) below, exactly. Change no code. |
| Change the app | Read [PROJECT.md](PROJECT.md) first, then follow [Changing the code](#changing-the-code). |

## Install on a device

The person connected an Android device (a tablet, a phone or an Android TV box) to this computer and asked you to install Q TV (`home.qtv`). Work in this order
and tell them, in plain words, what you are doing at each step.

1. **The computer.** You need a JDK 17 (`java -version`) and the Android SDK with `adb`: Gradle finds the SDK
   through `ANDROID_HOME` or a `local.properties` file holding `sdk.dir=<path>` (never commit that file). If one is
   missing, say what and ask before installing anything; installing them is a download the person must agree to.
2. **The device.** On the device: Settings › About › tap "Build number" seven times, then Settings › Developer
   options › USB debugging on. Connect it by USB and accept the "Allow USB debugging?" prompt on its screen.
   `adb devices` must list it as `device` (not `unauthorized`). With several devices listed, ask which one and set
   `ANDROID_SERIAL=<serial>` for every command below. Use USB only; do not set up wireless or network debugging
   unless the person asks.
3. **Check it can run the app.** `adb shell getprop ro.build.version.sdk` must be 26 or more (Android 8.0). If it is
   lower, stop and say so: the app cannot run there, and lowering `minSdk` is not a fix.
4. **Build and install.** From the repository root: `./gradlew installRelease` (`gradlew.bat installRelease` on
   Windows). The release build is signed with this computer's debug key, so no signing setup is needed.
5. **Start it.** `adb shell am start -n home.qtv/.MainActivity`.
6. **Optional, faster first start.** `adb shell cmd package compile -m speed -f home.qtv`.
7. **Tell the person** that the app comes empty: they add their own IPTV subscription in Settings (server address,
   username and password). Never ask for those yourself and never type them in for them.

**If something fails.**
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: a copy built on another computer is installed. Removing it erases its
  data (saved servers, profiles and favourites). Stop, explain, and uninstall (`adb uninstall home.qtv`) only if the person agrees.
- `INSTALL_FAILED_OLDER_SDK`: the device is below Android 8.0; stop.
- A build error: report it as it is. Do not change the code, the SDK levels or the dependencies to get past it.

**Rules on the device.** Install this one app and nothing else. Do not disable, uninstall or change other apps or
system settings, do not root, and do not factory-reset. Leave USB debugging as the person wants it: ask
whether to switch it off when you are done.

## Changing the code

- Read [PROJECT.md](PROJECT.md) before changing anything, and update it in the same change as any code, resource, build or
  tool change, with a line in its Change log.
- English (en-US) is the main language: code, comments, commit messages and docs are in English, and English is
  the default for user-facing text. Other languages are translations of it.
- Never commit personal data or secrets: names, addresses or towns, IP addresses, device serials, account e-mails,
  API keys, server addresses, usernames or passwords. Such values are entered in the app on the device, never
  written in code, tests or docs; examples use `example.com` and `192.0.2.10`.
- Commit messages are short and plain; use an `area:` prefix only when it helps. No co-author or AI attribution
  lines.
- Git: commits go directly on `master`, only when the owner asks, and the owner pushes. Once commits are approved, every
  later change is a new commit on top (no amending, rebasing or force-pushing).
