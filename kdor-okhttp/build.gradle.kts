plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.androidLint)
    alias(libs.plugins.dokka)
    alias(libs.plugins.mavenPublish)
}

kotlin {
    explicitApi()

    androidLibrary {
        namespace = "io.github.saifullah.nurani.kdor.okhttp"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
        withHostTestBuilder {}
    }

    sourceSets {
        androidMain.dependencies {
            api(projects.kdorCore)
            api(libs.okhttp)
        }
        getByName("androidHostTest").dependencies {
            implementation(projects.kdorTestkit)
            implementation(libs.kotlin.test)
        }
    }
}
