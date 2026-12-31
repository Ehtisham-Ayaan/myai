# Orb, the talking pet (Android)

- Build: `./gradlew :app:assembleRelease -PllamaDir=<llama.cpp checkout>` (built against llama.cpp commit fd36a77, NDK 28.2, SDK 36).
  Add `-Pabi=x86_64` for an emulator build.
- Signing: the key is not in this repository. To sign a release, put `petpal.jks` in `signing/` with a `signing/keystore.properties`
  that sets `storeFile=petpal.jks`, `storePassword`, `keyAlias` and `keyPassword`. Git ignores that folder. Without it the release build is unsigned.
  Updates only install over the old app when signed with the same key.
- `native/` is the chat engine (llama.cpp + JNI), `native/test.cpp` is a command-line check of it (build with -DPETPAL_TEST=ON on Android).
- `Brain.kt` prompt, memory, web search rounds; `Voice.kt` its voice; `Hearing.kt` speech to text; `OrbView.kt` the orb; `ModelStore.kt` and `ModelsPage.kt` models; `Net.kt` Tavily, Wikipedia and Hugging Face.
- Text messages: `SmsPage.kt` the screen, `SmsWords.kt` spots "text Ali tomorrow at 9 saying hi" in the chat and fills in the screen (nothing is sent until the person taps the button),
  `ScheduledSms.kt` sends, schedules and records results with exact alarms, `ScheduledSmsService.kt` keeps waiting texts alive, `ScheduledSmsLocationService.kt` and `PlaceFinder.kt` look up
  the approximate place when a text is due.
- Typing in other apps: `VoiceTyping.kt` is an accessibility service that shows a small orb over other apps while a text box is in use (Android 13 and later). It types through
  Android's accessibility input connection, so it needs no permission to read the screen. It skips password boxes and never presses Send. The person turns it on under Settings, Voice typing.
- Tests: `./gradlew :app:testDebugUnitTest -PllamaDir=<llama.cpp checkout>`. They use a pretend phone, so no real text is sent.
- `Ui.kt` has the colours and the custom controls. The shared building blocks (page, section, item, toggle, segments) are at the end of `MainActivity.kt`.
- `ScreensTest` opens the screens and checks touch sizes and labels. Set `SHOTS=<folder>` to also save pictures of them.
- Headings use Marcellus by Astigmatic, renamed as its license asks (`licenses/Marcellus-OFL.txt`). The layout follows the UI/UX Pro Max guidelines.
