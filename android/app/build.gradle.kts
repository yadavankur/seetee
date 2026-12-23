plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The editor is the web page at the top of the repo. The app bundles that same file.
val pageDir = layout.buildDirectory.dir("generated/page")
val copyPage = tasks.register<Copy>("copyPage") {
    from(rootProject.file("../index.html"))
    into(pageDir)
}

android {
    namespace = "app.seetee"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.seetee"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // A fixed key so every build installs as an update over the last one.
    signingConfigs {
        create("seetee") {
            storeFile = rootProject.file("keystore/seetee.jks")
            storePassword = "seeteeseetee"
            keyAlias = "seetee"
            keyPassword = "seeteeseetee"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("seetee") }
        release { signingConfig = signingConfigs.getByName("seetee") }
    }
    sourceSets.getByName("main").assets.srcDir(pageDir)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
}

tasks.named("preBuild") { dependsOn(copyPage) }

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.media3:media3-transformer:1.4.1")
    implementation("androidx.media3:media3-effect:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("com.google.guava:guava:33.3.0-android")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.6.1")
}
