plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.tidallyricon"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "io.github.tidallyricon"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "1.2.0"
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            // Personal sideload build: signed with the local debug key so updates install over each other.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("io.github.proify.lyricon:provider:0.1.85")
    testImplementation("junit:junit:4.13.2")
}
