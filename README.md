# Anoncracy for Android

Native Kotlin and Jetpack Compose client for [Anoncracy](https://anoncracy.com).
Browse public discussions, explore communities and read nested replies. Sign in
to vote, follow communities, write replies and use your inbox. On wider screens
you can keep a discussion beside the feed.

Swipe across the signed-in feed to change tabs. Swipe horizontally in the
thread reading area to return to the list that opened the discussion. Back
to feed goes straight to the feed. Swipe a title to move between posts opened
from the feed. Galleries and scrollable action strips handle their own drags.
Back buttons and Android system Back remain available.

## Build from source

Use a JDK 17 installation, Android SDK platform 36 and Gradle 8.13.
Set ANDROID_HOME to your SDK directory. From the repository root run

    gradle :app:assembleRelease

Release builds use R8 with optimized default rules and resource shrinking.
The unsigned file is app/build/outputs/apk/release/app-release-unsigned.apk.
For local testing run `gradle :app:assembleDebug`. This source distribution
does not include a signing key, wrapper binaries or server software. It
connects to Anoncracy's hosted service. Internet access is required.
See the [privacy policy](https://anoncracy.com/privacy).

## License

Copyright 2026 Anoncracy LLC. The Android client and original artwork are
free software under the GNU General Public License version 3 only. See
[LICENSE](LICENSE). The program comes without warranty.

The share and more icons in app/src/main/res/drawable are based on Material
Design icons by Google under the [Apache License 2.0](LICENSE-Apache-2.0.txt),
adapted for Android vector resources. External dependencies retain their
respective licenses.

Anoncracy LLC reserves its trademark rights. The name and mark may be used
to accurately identify and distribute the unmodified app, including builds
from this source by F-Droid. Please distinguish modified versions from
official releases. No endorsement of third-party builds is implied.

## Network behavior

The Android client uses Anoncracy's hosted API, including for Fediverse
discussions. When discussion view counts are enabled, the app sends the IDs
of visible local posts and comments to Anoncracy after one second in view.
Anoncracy serves Fediverse previews. Tapping a title opens its Anoncracy
discussion. Tapping Play loads YouTube's privacy-enhanced player inline,
which sends a request to YouTube. Scrolling the player out of view stops it.
Choosing Watch on YouTube, an article in a discussion, or the original post
from the discussion menu opens a browser tab in the app. External servers
may retain public replies and votes.
