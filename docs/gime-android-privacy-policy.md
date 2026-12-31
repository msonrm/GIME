# Privacy Policy — GIME for Android

*Last updated: December 31, 2026*

## Overview

GIME for Android ("the App") is a multilingual text input tool for Android
that uses a game controller. The App functions as a system Input Method
(IME). This privacy policy explains how the App handles user data.

## Data Collection

**The App does not collect, store, or transmit any personal data to the
developer or any third party.**

Specifically:

- **No keystroke logging to external servers** — Game controller inputs are
  processed for real-time text input only. They are not recorded for any
  remote transmission, analytics, or telemetry.
- **No analytics or tracking SDKs** — The App contains no analytics SDKs,
  tracking pixels, or telemetry of any kind.
- **No user accounts** — The App does not require sign-in.

## Network Communication

**The App makes no network communication of any kind.** It opens no sockets
and contains no networking code. (A prior VRChat OSC integration and an
on-device translation feature were removed in July 2026; the App is now a
purely local IME.)

## On-Device Storage

The App stores the following data locally on your device only:

- **User dictionary entries** — Custom words you add to the Japanese user
  dictionary, stored in files in the App's private storage. (Words added in
  versions up to 0.3.0 were kept in a local database. They are moved to the
  new files when you update; words that cannot be moved stay in that database
  until you fix or delete them on the dictionary screen.)
- **Japanese learning history** — Conversions you confirm, kept in files in
  the App's private storage so that your preferred candidates come first.
  Can be reset on the dictionary screen.
- **Chinese learning history (Pinyin / Zhuyin)** — Phrases you confirm, kept
  in separate files in the App's private storage. These can be removed by
  clearing the App's data in Android settings.
- **App settings** — Language mode preferences (which input modes are
  enabled and their cycle order), controller settings, and UI settings.

The App itself never sends this data anywhere. It is deleted from your device
when you uninstall the App.

### Android backup

If backup is turned on in your device's settings, Android itself may include
the App's Japanese user dictionary, Japanese learning history, and settings in
the backup of your device, which is stored in your own Google Account, or copy
them when you set up a new device. This is a feature of Android, controlled by
you in the device settings. The developer has no access to these backups.
Chinese learning history is not included in them.

## Permissions

The App declares **no Android runtime permissions**. It makes no network
communication and requires no storage, camera, microphone, or overlay access.
(IME binding is granted by the system via `BIND_INPUT_METHOD` when the user
enables GIME as a keyboard.)

## Third-Party Services

The App does not integrate with any third-party services for data collection
or transmission. It includes the following local-only third-party
components:

- Mozc (BSD-3-Clause / NAIST License / Public Domain) — On-device Japanese
  kana-to-kanji conversion engine and dictionary, compiled from
  fcitx-contrib/fcitx5-mozc and bundled as a native library
- PinyinIME from the Android Open Source Project (Apache 2.0) — On-device
  Chinese conversion engine for the Pinyin and Zhuyin modes. Its dictionaries
  are built from PinyinIME, HanLP (Apache 2.0), pinyin-data /
  phrase-pinyin-data (MIT), and McBopomofo (MIT)
- AndroidX libraries (Apache 2.0) — Standard Android UI / database /
  lifecycle support, including Jetpack Compose and Room
- kotlinx-serialization-json (Apache 2.0) — Local JSON parsing for
  dictionary files

## Children's Privacy

The App does not knowingly collect personal information from children
under 13.

## Changes to This Policy

We may update this privacy policy from time to time. The "Last updated"
date at the top will indicate the most recent revision.

## Contact

For questions about this policy, please open an issue at the App's
GitHub repository.
