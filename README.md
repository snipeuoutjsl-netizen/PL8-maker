# PL8 maker

A music production app (DAW) for Android, built for making EDM on a phone or tablet.

## Install on your phone

1. Open this repository's **Releases** page on your phone.
2. Download the `.apk` from the newest **PL8 maker: latest … build**.
3. Open it. If Android asks, allow your browser to install apps.

Every push to GitHub builds a fresh APK automatically (see `.github/workflows/build.yml`).
New builds install over old ones and keep your track.

### Updating

After the first install, PL8 maker updates itself. It checks this repository's
Releases page twice a day and offers new builds; you can also open the **⋮** menu
and choose **Check for updates**. The first time, Android asks you to allow
PL8 maker to install apps. Builds are numbered; the menu shows yours.

## What's in stage 1

- **Channel tree.** Everything plays through **Master**. Groups hold sub-channels, and a group's
  volume, pan, mute and solo apply to everything inside it. A new track starts with this layout:

  ```
  Master
  ├─ Drums ── Kick · Snare · Hats & Rides · Percussion
  ├─ Main Bass ── Mids · Highs
  ├─ Sustain
  ├─ Sub
  ├─ FX
  └─ Vox
  ```

  Add, rename, recolour, reorder, delete or move channels into other groups as deep as you like
  (long-press a channel, or use the **Channel** tab).
- **Sample browser.** A built-in starter kit (kicks, snares, claps, hats, ride, 808 sub, reese,
  growl, supersaw, risers, impact), **Import files** to copy sounds into the app, and **Add folder**
  to browse any folder on your phone. Tap a sound to hear it.
  Reads WAV, AIFF, MP3, FLAC, OGG and M4A/AAC.
- **Timeline.** Draw, Select and Erase tools, grid snapping (1/16 to bar), zoom, loop a range of bars,
  duplicate clips, per-clip gain, undo/redo.
- **Mixer.** A fader, pan, meter, mute and solo for every channel and group.
- **Export.** WAV at 48 kHz in 24-bit, 32-bit float or 16-bit (dithered).
- **Autosave.** Your track is saved as you work.

## What's in stage 2

- **Instrument tab**: give any channel a **Sampler** or a **Drum Rack**.
  - Sampler: trim the start and end on the waveform, Keys / One-shot / Slices
    (chops a loop at its hits, or equally), root key (read from names like "Growl - D"),
    transpose, attack/decay/sustain/release, mono with glide.
  - Drum Rack: 16 pads, each with volume, pan, tune and a choke group; "Fill with Starter Kit".
  - Multi-touch keys (slide between keys; lower on a key plays louder) and pads.
- **Piano roll**: with an instrument, the Draw tool makes patterns. Tap to add a note,
  tap to delete, drag to move, drag the right end to resize, drag the velocity lane;
  1–8 bar patterns, loop-play and record.
- **MIDI keyboards** over USB or Bluetooth play the selected channel and record into the piano roll.
- **Sidechain** on any channel: ducks to the kick (or any channel or group), with amount and
  release; works from a muted "ghost kick".
- **Starter kit bass sounds** rebuilt heavier, all in D.

### Audio quality and headphones

The engine runs in 32-bit float at 48 kHz. Imported samples at other rates are converted with a
high-quality windowed-sinc resampler. Output uses Google's Oboe library in low-latency mode and
switches over automatically when you plug in or connect headphones.

Wired or USB-C headphones give the tightest timing. Bluetooth headphones (AirPods etc.) work fine
for listening and mixing, but Bluetooth itself adds roughly 150–250 ms of delay.

## Roadmap

1. ✅ Core: engine, channel tree, samples, timeline, mixer, WAV export, in-app updates
2. ✅ Beat making: sampler (keys, one-shot, slices, glide), drum rack, piano roll,
   on-screen keys and pads, USB/Bluetooth MIDI keyboards, sidechain, heavy bass kit in D
3. Foundation (so later features don't need big rewrites):
   - effect chains on every channel, group and Master, with permanent IDs for every knob (for automation)
   - full audio clips: trim, fades, reverse, gain, pitch, and a warp setting
   - multiple songs, each in its own folder with copies of its samples; versioned save files
   - delay compensation for look-ahead effects
4. Mixing: EQ, compressor, OTT-style multiband, distortion, reverb, delay, limiter, automation lanes
5. Routing and recording: warping loops to tempo, sends/returns, resampling a channel into
   another, recording audio from a mic or interface
6. Sound design: built-in wavetable synth (a stand-in for Serum, which doesn't run on Android)
7. Polish: stem export, MP3/FLAC export, presets

## Project layout

| Path | What |
|---|---|
| `engine/` | Portable C++17 audio engine (mixing tree, clips, transport, resampler, WAV export) and its desktop tests |
| `app/src/main/cpp/` | Oboe audio output and the JNI bridge to Kotlin |
| `app/src/main/java/com/pl8maker/` | Kotlin + Jetpack Compose app: model, view model, sample library, UI |

## Building

```sh
# Engine tests on any desktop (optionally -DPL8_SANITIZE=thread)
cmake -S engine -B build/engine && cmake --build build/engine && ctest --test-dir build/engine

# Android APK (needs the Android SDK with NDK 27.2.12479018)
./gradlew assembleDebug
```

`keystore/pl8-dev.keystore` is a development signing key, committed on purpose so that every build
can update the installed app. Create a private key before publishing to the Play Store.
