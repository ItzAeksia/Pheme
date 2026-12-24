import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The speech engine isn't on Maven, so it comes from its own release page and must match this checksum.
val engineVersion = "2.0.4"
val engineSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
val engineFile = layout.projectDirectory.file("libs/sherpa-onnx-$engineVersion.aar").asFile

val fetchEngine by tasks.registering {
    val target = engineFile
    val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$engineVersion/sherpa-onnx-$engineVersion.aar"
    val expected = engineSha256
    outputs.file(target)
    doLast {
        fun sha(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        if (!target.exists() || sha(target) != expected) {
            target.parentFile.mkdirs()
            URI(url).toURL().openStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        val actual = sha(target)
        if (actual != expected) {
            target.delete()
            throw GradleException("The speech engine download doesn't match its checksum: $actual")
        }
    }
}

android {
    namespace = "io.github.itzaeksia.pheme.modeltest"
    compileSdk = 36

    defaultConfig {
        // Different from the real app's, so both can be installed together.
        applicationId = "io.github.itzaeksia.pheme.modeltest"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Set by the build workflow. Without them the release is left unsigned.
    val keystore = System.getenv("PHEME_KEYSTORE")
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging {
        // Only the Kotlin side of the engine is used.
        jniLibs.excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { abortOnError = false }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// EngineTest runs the real models on a computer. It is skipped unless these are set.
tasks.withType<Test>().configureEach {
    System.getenv("PHEME_NATIVE")?.let { systemProperty("java.library.path", it) }
    maxHeapSize = "2g"
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
}

dependencies {
    implementation(files(engineFile).builtBy(fetchEngine))
    implementation(platform("androidx.compose:compose-bom:2025.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.apache.commons:commons-compress:1.28.0")

    testImplementation(platform("androidx.compose:compose-bom:2025.12.01"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // Android's own is only a stub outside a phone
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
