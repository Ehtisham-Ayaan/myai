# Orb, the talking pet (Android)

- Build: `./gradlew :app:assembleRelease -PllamaDir=<llama.cpp checkout>` (built against llama.cpp commit fd36a77, NDK 28.2, SDK 36).
  Add `-Pabi=x86_64` for an emulator build.
- Signing: the key is not in this repository. To sign a release, put `petpal.jks` in `signing/` with a `signing/keystore.properties`
  that sets `storeFile=petpal.jks`, `storePassword`, `keyAlias` and `keyPassword`. Git ignores that folder. Without it the release build is unsigned.
  Updates only install over the old app when signed with the same key.
- `native/` is the chat engine (llama.cpp + JNI), `native/test.cpp` is a command-line check of it (build with -DPETPAL_TEST=ON on Android).
- `Brain.kt` prompt, memory, web search rounds; `Voice.kt` its voice; `Hearing.kt` and `TinyHearing.kt` speech to text; `OrbView.kt` the orb; `ModelStore.kt` and `ModelsPage.kt` models; `Net.kt` Tavily, Wikipedia and Hugging Face.
- Text messages: `SmsPage.kt` the screen, `SmsWords.kt` spots "text Ali tomorrow at 9 saying hi" in the chat and fills in the screen (nothing is sent until the person taps the button),
  `ScheduledSms.kt` sends, schedules and records results with exact alarms, `ScheduledSmsService.kt` keeps waiting texts alive, `ScheduledSmsLocationService.kt` and `PlaceFinder.kt` look up
  the approximate place when a text is due.
- Typing in other apps: a whole keyboard, so nobody has to switch. `OrbKeyboard.kt` is the service, `KeyboardView.kt` draws the keys, emoji and listening orb, `Keys.kt` has the letters of each language,
  `Language.kt` the languages TinyASR can hear, and `LanguagesPage.kt` is where the person picks them. It listens only after a tap on the orb, and never in password boxes. It keeps nothing of what is typed.
  Spelling suggestions come from the phone's spell checker. Languages whose letters `Keys.kt` doesn't have keep English letters and can only be spoken. `assets/keyboard/emoji.txt` lists the emoji by group, from unicode-emoji-json 0.8.0 (MIT).
  The person turns it on under Settings, Orb keyboard. Don't use an accessibility service for this: Google Play Protect blocks installing a downloaded app that has one,
  and does the same for reading texts, receiving texts and reading notifications ([Google's list](https://developers.google.com/android/play-protect/warning-dev-guidance)).
- Speech to text runs on the phone with [TinyASR](https://github.com/dkaraush/tinyasr) by Telegram (Apache 2.0). `SpeechPacks.kt` downloads a pack for each chosen language (30 to 40 MB, and some languages share one),
  `TinyAsr.kt` and `native/tinyasr.cpp` run the engine, and `TinyHearing.kt` records, raises quiet voices and decides when a turn is over. `OrbHearing` picks TinyASR or the phone's own recognition,
  for the main screen and for typing in other apps. `native/tinyasr/build.sh` rebuilds the libraries from a fixed commit (needs Rust). Change that commit and the pack revision in `SpeechPacks.kt` only together.
  Silero VAD (MIT) finds the voice in the sound. Both licenses ship in `assets/licenses`.
- Tests: `./gradlew :app:testDebugUnitTest -PllamaDir=<llama.cpp checkout>`. They use a pretend phone, so no real text is sent.
- `Ui.kt` has the colours and the custom controls. The shared building blocks (page, section, item, toggle, segments) are at the end of `MainActivity.kt`.
- `ScreensTest` opens the screens and checks touch sizes and labels. Set `SHOTS=<folder>` to also save pictures of them.
- Headings use Marcellus by Astigmatic, renamed as its license asks (`licenses/Marcellus-OFL.txt`). The layout follows the UI/UX Pro Max guidelines.
