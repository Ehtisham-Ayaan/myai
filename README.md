# Orb, the talking pet (Android)

- Build: `./gradlew :app:assembleRelease -PllamaDir=<llama.cpp checkout>` (built against llama.cpp commit fd36a77, NDK 28.2, SDK 36).
  Add `-Pabi=x86_64` for an emulator build.
- Signing: the key is not in this repository. To sign a release, put `petpal.jks` in `signing/` with a `signing/keystore.properties`
  that sets `storeFile=petpal.jks`, `storePassword`, `keyAlias` and `keyPassword`. Git ignores that folder. Without it the release build is unsigned.
  Updates only install over the old app when signed with the same key.
- `native/` is the chat engine (llama.cpp + JNI), `native/test.cpp` is a command-line check of it (build with -DPETPAL_TEST=ON on Android).
- `Brain.kt` prompt, memory, web search rounds; `Voice.kt` speech; `OrbView.kt` the orb; `ModelStore.kt` and `ModelsPage.kt` models; `Net.kt` Tavily, Wikipedia and Hugging Face.
