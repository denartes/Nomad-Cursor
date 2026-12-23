plugins {
    id("com.android.application")
}

android {
    namespace = "com.denartes.nomad.cursor"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.denartes.nomad.cursor"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.trinadhthatakula:wadb:1.0.2")
    testImplementation("junit:junit:4.13.2")
}
