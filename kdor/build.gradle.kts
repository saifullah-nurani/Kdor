import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.androidLint)
    alias(libs.plugins.dokka)
    alias(libs.plugins.mavenPublish)
}

kotlin {
    explicitApi()

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    androidLibrary {
        namespace = "io.github.saifullah.nurani.kdor"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
        androidResources { enable = true }
        withHostTestBuilder {}
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    iosX64()
    iosArm64()
    iosSimulatorArm64 {
        // The tests can also run as an app, see iosAppTest. For this they need a name and an own start.
        val entitlements = file("src/iosTest/app/Entitlements.plist").path
        binaries.getTest(NativeBuildType.DEBUG).apply {
            linkerOpts("-sectcreate", "__TEXT", "__entitlements", entitlements)
            freeCompilerArgs += listOf("-e", "io.github.saifullah.nurani.kdor.runTests")
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.kdorCore)
        }
        commonTest.dependencies {
            implementation(projects.kdorTestkit)
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            // Its notification builder is part of what apps can override.
            api(libs.androidx.core)
            implementation(libs.androidx.startup.runtime)
            implementation(libs.kotlinx.coroutines.android)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.androidx.testCore)
            implementation(libs.androidx.testExt.junit)
            implementation(libs.androidx.testRunner)
        }
    }
}

val iosTestApp by tasks.registering(Sync::class) {
    from(tasks.named("linkDebugTestIosSimulatorArm64")) {
        include("*.kexe")
        rename { "KdorTests" }
    }
    from("src/iosTest/app/Info.plist")
    into(layout.buildDirectory.dir("iosTestApp/KdorTests.app"))
}

// Downloads in the background and notifications of iOS only work for an app. This puts the tests into one and runs those that
// need it, in the simulator that is running. With several simulators, choose one: -Psimulator=<its id>
tasks.register<Exec>("iosAppTest") {
    group = "verification"
    description = "Runs the tests of iOS that need an app in the simulator."
    val app = iosTestApp.map { it.destinationDir.path }
    dependsOn(iosTestApp)
    environment("SIMULATOR", providers.gradleProperty("simulator").getOrElse("booted"))
    commandLine("sh", file("src/iosTest/app/run.sh").path, app.get())
}
