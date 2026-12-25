# PocketDeck

An Android player for the music apps you already use. It picks up what’s playing and gives you one set of controls, in the app and on the lock screen.

## Features

- Customisable player with themes, visualisers and cover gestures
- Lock screen player and synced lyrics
- Listening stats: artists, songs, habits and months
- Playlists and a mix queue, including playlists that span apps
- Sleep timer with generated sounds
- Mutes ads and can carry on in a second music app
- Per-headphone volume, app and autoplay settings
- Dolby / Headphones app shortcuts

The glass refraction needs Android 13 or newer. Some features depend on what your music app exposes.

## Install

Get an APK from [Releases](../../releases): `modern` for Android 10+, `android9` for Android 9.

On Android 13+ you may need to allow “restricted settings” on the app’s info page before you can turn on accessibility and notification access.

## Permissions

- Notification access: to see and control what’s playing
- Accessibility: draws the lock screen player, and taps settings in other apps (Dolby, DSEE, Amazon Music quality) when you ask
- Microphone: Android requires it for the visualiser. PocketDeck doesn’t record from the mic.
- Internet: lyrics only. The song title and artist are sent to [LRCLIB](https://lrclib.net).

Listening history is kept in a local database. The app doesn’t upload it.

## Building

You need JDK 17, Android SDK 35 and Gradle 8.10.2 (there’s no wrapper in the repo).

    gradle assembleDebug

APKs end up in `app/build/outputs/apk/`. GitHub Actions also builds them on every push.

To sign with your own key, add the repository secrets `KEYSTORE_B64` (a base64 PKCS12 keystore, key alias `deck`) and `KEYSTORE_PASSWORD`. Without them the build uses a temporary debug key.

## Contributing

Bug reports and pull requests are welcome. Please say which phone and Android version you tested on.

## Credits

Lyrics come from LRCLIB. PocketDeck isn’t affiliated with or endorsed by Amazon, Sony, Dolby or any music service. Their names are their own trademarks.

## License

[MIT](LICENSE)
