plugins {
    id("com.android.application")
}

val hiddenApiStubsClasses = layout.buildDirectory.dir("intermediates/hidden-api-stubs/classes")
val compileHiddenApiStubs = tasks.register<JavaCompile>("compileHiddenApiStubs") {
    source(fileTree("src/hiddenApi/java"))
    classpath = files(android.bootClasspath)
    destinationDirectory.set(hiddenApiStubsClasses)
    options.sourceCompatibility = "17"
    options.targetCompatibility = "17"
}
val hiddenApiStubsJar = tasks.register<Jar>("hiddenApiStubsJar") {
    dependsOn(compileHiddenApiStubs)
    archiveFileName.set("nomad-cursor-hidden-api-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("intermediates/hidden-api-stubs"))
    from(hiddenApiStubsClasses)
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
    compileOnly(files(hiddenApiStubsJar.flatMap { it.archiveFile }))
    implementation("com.trinadhthatakula:wadb:1.0.2")
    testImplementation("junit:junit:4.13.2")
}
