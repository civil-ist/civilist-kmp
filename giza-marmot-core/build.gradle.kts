import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinMultiplatform)
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    if (org.gradle.internal.os.OperatingSystem.current().isMacOsX) {
        iosArm64()
        iosSimulatorArm64()
    }

    jvm()

    sourceSets {
        commonMain.dependencies {
            api(libs.vitorpamplona.quartz)
            api(libs.vitorpamplona.marmot)
            api(libs.vitorpamplona.mls)
            api(libs.vitorpamplona.crypto)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutinesTest)
        }
    }
}

// Local Android unit tests run on the JVM. Keep the Android loader and its System.loadLibrary
// fallback off that classpath so quartz loads the custom fork's packaged JVM native library instead.
afterEvaluate {
    configurations.matching { it.name.endsWith("UnitTestImplementation") }.forEach { config ->
        config.exclude(group = "fr.acinq.secp256k1", module = "secp256k1-kmp-jni-android")
        dependencies.add(config.name, "fr.acinq.secp256k1:secp256k1-kmp-jni-jvm:0.24.0")
    }
}

android {
    namespace = "mobi.giza.marmot.core"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    testOptions {
        unitTests {
            // Quartz logs through android.util.Log on malformed-input error paths. Default values
            // let the assertions reach the behavior under test rather than fail on the log call.
            isReturnDefaultValues = true
        }
    }
}
