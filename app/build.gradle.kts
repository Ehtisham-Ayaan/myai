import java.util.Properties

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
// The signing key and its passwords live in signing/, which is not in git. See README.md.
val signing = Properties().apply {
    rootProject.file("signing/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val abi = (findProperty("abi") as String?) ?: "arm64-v8a"
android {
    namespace = "com.ehti.petpal"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "com.ehti.petpal"
        minSdk = 30
        targetSdk = 36
        versionCode = 6
        versionName = "1.5"
        ndk { abiFilters += abi }
        externalNativeBuild {
            cmake {
                targets += listOf("petpal", "orbears")
                arguments += listOf(
                    "-DLLAMA_DIR=" + (findProperty("llamaDir") ?: error("pass -PllamaDir=<llama.cpp checkout>")),
                    "-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=ON",
                    "-DGGML_NATIVE=OFF", "-DGGML_BACKEND_DL=ON", "-DGGML_CPU_ALL_VARIANTS=ON",
                    "-DGGML_OPENMP=OFF", "-DGGML_LLAMAFILE=OFF")
                // The CPU back ends are loaded at run time, so nothing links to them by name.
                targets += if (abi == "arm64-v8a")
                    listOf("android_armv8.0_1", "android_armv8.2_1", "android_armv8.2_2", "android_armv8.6_1", "android_armv9.0_1", "android_armv9.2_1", "android_armv9.2_2").map { "ggml-cpu-$it" }
                else listOf("ggml-cpu-x64", "ggml-cpu-haswell", "ggml-cpu-skylakex")
            }
        }
    }
    externalNativeBuild { cmake { path = file("../native/CMakeLists.txt"); version = "3.31.6" } }
    packaging { jniLibs { useLegacyPackaging = true } } // back ends are found by file path
    signingConfigs {
        if (!signing.isEmpty) create("mine") {
            storeFile = rootProject.file("signing/" + signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    // Without the key the release build comes out unsigned.
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.findByName("mine") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
