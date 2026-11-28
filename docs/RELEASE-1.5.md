# SquareDS v1.5 — FIFO queues and experimental multi-device dual-screen support

SquareDS v1.5 brings selected fixes from recent Square releases, more predictable manual queues, and broader dual-screen handling while preserving the AYN Thor experience.

## Versions

- **Original project:** [Lelonio/Square](https://github.com/Lelonio/Square), with selected changes through **2.11.2**. This is not a complete upgrade to upstream 2.11.2.
- **Fork:** [srBenjamin1/SquareDS](https://github.com/srBenjamin1/SquareDS), public version **v1.5**.
- **Android version:** `2.6.2-squareds.2`, `versionCode 61`.
- **Architectures:** ARM64 (`arm64-v8a`), ARMv7 (`armeabi-v7a`), and universal.
- **Updates:** retains the application identity and signing certificate used by previous SquareDS releases.

## Changes

### Selected fixes from recent Square releases

- Updated YouTube Music stream challenge handling and sign-in redirects.
- Improved routing and error handling for YouTube Music song and video downloads.
- Fixed offline library loading when no downloads are available and bounded network waits to avoid indefinite loading.
- Integrated compatible queue and playback fixes while retaining SquareDS playback engines and dual-screen features.

### More predictable music queues

- Manually added tracks play before the remaining original playlist, in first-in, first-out order.
- Both screens now send the same playback and queue commands, preserving track metadata and playback context.
- Local music and YouTube Music use the same manual FIFO policy, bringing their queue behavior into line with the existing Spotify/librespot queue.
- Shuffle preserves the pending manual block, and the visible queue follows the effective playback order.
- Repeated songs retain separate queue-entry identities. Queue editing and undo preserve the intended entry and position.
- Automatic recommendations remain behind manual requests, and adding tracks does not restart the current track.

### Broader dual-screen handling

- Added logical player and browser roles with manual display selection, without relying on a fixed secondary display ID.
- Improved recovery after display topology changes, activity recreation, or a rejected secondary-screen launch, with a usable single-screen fallback.
- Retained AYN Thor dual-screen and lower-screen modes, one shared media session, and physical-controller navigation.
- Added **experimental support** for Retroid Pocket Duo, Anbernic RG DS, Retroid Dual Screen Add-on, and other Android devices exposing independent displays. Secondary activities must be supported by the host and firmware. These devices have not been physically validated.

### Playback stability

- Improved media-controller lifecycle cleanup and handling of display suspension versus disconnection.
- Preserved the existing local file resolver, Bungee effects, and YouTube fades while adapting queue behavior.

## Validation

- **359 JVM tests passed**, with no failures or skipped tests.
- **36 playback integration checks passed** on AYN Thor using the real local and YouTube player pipelines with synthetic WAV audio and two media controllers. These checks did not use authenticated Spotify or YouTube streams.
- Real DisplayManager addition/removal was checked with a temporary portrait display at a different density.
- Dual-screen to lower-screen switching and recreation of both activities preserved the queue, index, position, and playback intent in a paused session. This does not establish uninterrupted authenticated playback during a screen switch.
- Physical device checks were performed on **AYN Thor with Android 13**. Other target devices remain experimental.
- Full lint still reports pre-existing issues: **292 errors versus 329 in the original baseline**, with no new errors identified by the issue comparison. Lint is not a passing check.

The instrumentation checks used development/debug builds. Distribution APKs are built and signed by GitHub Actions; full playback validation of those binaries and extended listening tests remain pending.

## Known limitations

- Queue persistence has not been migrated to retain every manual-priority marker or the complete shuffle snapshot across process restarts.
- Spotify Web Playback SDK queue behavior is unchanged; complete FIFO support is not claimed for that backend.
- The previously documented background PlaybackService startup/restoration issue involving `BackgroundServiceStartNotAllowedException` remains open.
- Extended authenticated-stream, network-change, physical lid/sleep, and additional-device tests remain pending.

## Download and installation

Android version: **`2.6.2-squareds.2`**, `versionCode 61`.

**ARM64 (`arm64-v8a`) is recommended for AYN Thor.** ARMv7 and universal APKs are also provided. Install over an existing SquareDS build signed with the same certificate to retain app data.

Based on [Square](https://github.com/Lelonio/Square), developed by Lelonio. SquareDS is an unofficial community fork.
