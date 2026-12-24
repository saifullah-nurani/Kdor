// The sample: one Compose screen for Android and iOS. It is not part of the library.
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    androidLibrary {
        namespace = "io.github.saifullah.nurani.example.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
    }

    listOf(iosX64(), iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "ComposeApp"
            binaryOption("bundleId", "io.github.saifullah.nurani.example.composeapp")
            isStatic = true
            // The app delegate in Swift needs BackgroundEvents. Without the second one, Download would be Kdor_coreDownload.
            export(projects.kdor)
            export(projects.kdorCore)
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.kdor)
            api(projects.kdorCore)
            implementation(projects.kdorKtor)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
        }
        androidMain.dependencies {
            implementation(projects.kdorOkhttp)
            implementation(libs.androidx.activity.compose)
            implementation(libs.ktor.client.okhttp)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }
}
