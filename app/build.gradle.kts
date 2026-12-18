import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: keystore.properties locally (never committed), environment variables on GitHub Actions.
val keystore = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }
fun signing(key: String, env: String): String? = keystore.getProperty(key) ?: System.getenv(env)

android {
    namespace = "dev.poc.nsogc"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.poc.nsogc"
        minSdk = 31 // Android 12+: BLUETOOTH_SCAN/CONNECT permissions, no location permission needed
        targetSdk = 35
        versionName = "1.0.0" // semver; versionCode follows it so updates always install over older builds
        versionCode = versionName!!.split(".").map(String::toInt).let { (a, b, c) -> a * 10000 + b * 100 + c }
    }
    signingConfigs {
        create("release") {
            storeFile = signing("storeFile", "RELEASE_KEYSTORE")?.let(rootProject::file)
            storePassword = signing("password", "RELEASE_KEYSTORE_PASSWORD")
            keyAlias = "release"
            keyPassword = storePassword
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs["release"].takeIf { it.storeFile != null } } // else: unsigned APK
    }
    ndkVersion = "27.0.12077973"
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("jniLibs"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

// libnsogc.so (the uinput bridge) is compiled straight with the NDK's clang: ndk-build (make) breaks on
// the space in this project's path. arm64 only, which is what the Thor runs.
val buildUinput by tasks.registering(Exec::class) {
    val src = file("src/main/jni/uinput.c")
    val out = layout.buildDirectory.file("jniLibs/arm64-v8a/libnsogc.so").get().asFile
    // shortcut: macOS and Linux hosts only; Windows needs windows-x86_64 and clang.exe
    val host = if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
    val clang = android.ndkDirectory.resolve("toolchains/llvm/prebuilt/$host/bin/clang")
    inputs.file(src)
    outputs.file(out)
    doFirst { out.parentFile.mkdirs() }
    commandLine(clang, "--target=aarch64-linux-android31", "-shared", "-fPIC", "-O2", "-s", "-Wall", "-Werror", "-o", out, src)
}
tasks.named("preBuild") { dependsOn(buildUinput) }
