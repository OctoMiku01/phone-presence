# phone-presence

Android app that shows on [mikubeam.de](https://mikubeam.de) what I'm watching on my phone: the
"Watching" row in the "Right now" box, the same as [pc-presence](https://github.com/OctoMiku01/pc-presence)
does for the PC.

It follows the media sessions of the video apps (YouTube, Netflix, Twitch, Crunchyroll, …) and sends
title, channel, thumbnail and the position in the video to the website (`POST /api/watching`,
device `phone`) – once a video has played 20 seconds, then every minute (paused too), and right away when it is
paused, plays again, jumps or stops. The website shows "Watching · 12:34 / 45:00", Discord a
progress bar (through discord-presence). Music apps are left out: songs
come from the scrobbler (Pano Scrobbler), and the website hides a video that is the song playing
right now.

Java with Material 3 (Google's Material Components), no other libraries; Android 8.0 or newer.

## Install

1. Download `phone-presence.apk` from the [latest release](../../releases/latest) on the phone and
   install it (allow installing apps from the browser when asked).
2. Open **Phone Presence** and work through the **Setup** list: notification access (Android only
   shows other apps' playback to apps with it; the app reads no notifications), the website's
   `PRESENCE_TOKEN` (Settings → Website, **Test** checks it), battery unrestricted. The status
   notification and the Quick Settings tile are optional.
3. The top card shows what is reported right now, with the position in the video, and when the
   website last took an update.

## Using it

- **Sharing** (switch in the app, or the Quick Settings tile): off = nothing is sent.
- **Settings → Video apps**: installed video apps and every app seen playing something, by name;
  **Add app** for any other. Music apps stay off.
- **Settings → Hide**: a video whose title or channel contains one of these words is never sent.
- The app looks on GitHub for a newer release (at most every 6 hours, only the public release list)
  and shows a card with a download link.

## Staying alive

The app runs as a foreground service (like a music player), comes back after a reboot or an update
of the app, and checks every 15 minutes that Android still has it connected – so clearing the
recent apps (Xiaomi's clean-up) or a reboot doesn't stop it for long. Its status notification stays
hidden unless notifications are allowed for the app in Android's settings; then it shows what is
reported ("Watching: …").

Some phones stop background apps aggressively. If the row still stops updating, set Phone Presence
to "unrestricted" in the app's battery settings and, on Xiaomi, allow **Autostart**.

## What counts

- A video shows up after 20 seconds of playing (no previews or quick looks).
- A paused video stays on the website as "Paused" for as long as chosen in Settings (1 minute to
  1 hour, or always; 10 minutes at first). Swiping the player notification away or closing the app
  ends it after a minute either way.
- Anything shorter than 90 seconds is left out: Shorts, ads.
- Only the apps in the list count; their package names can be changed in the app.
- **Pause** sends nothing until switched off again.

## Building

GitHub Actions builds the APK on every push (artifact) and publishes it as a release for every tag
`v*`. Locally: `gradlew assembleRelease` with an Android SDK.

Releases are signed with a fixed key so new versions install over old ones. The build takes it from
the repository secrets `SIGNING_KEYSTORE` (the keystore, base64), `SIGNING_STORE_PASSWORD`,
`SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD`. Without them the APK comes out unsigned.
