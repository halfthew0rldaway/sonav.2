# Sona

A high-fidelity audiophile music player for Android, built with React + Capacitor.

## Features

- **Bit-Perfect Mode** — low-latency AudioTrack path that bypasses the Android software mixer
- **DSP Mode** — 10-band parametric EQ, preamp gain, and M/S stereo widening
- **USB DAC Support** — automatic discovery and permission handling for USB audio devices
- **Lyrics Sync** — time-synced scrolling lyrics with per-song colour themes
- **MediaSession** — lock-screen controls and persistent playback notification

## Stack

- React 19 + TypeScript (UI)
- Capacitor 8 (native bridge)
- Android AudioTrack / MediaCodec (audio engine)

## Run Locally

**Prerequisites:** Node.js, Android SDK, ADB

```bash
npm install
npm run dev
```

## Build & Install

```bash
npm run build
npx cap sync android
cd android && ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
