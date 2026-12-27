plugins {
    alias(libs.plugins.portus.android.application)
}

android {
    namespace = "sh.portus.app"

    defaultConfig {
        applicationId = "sh.portus"
        versionCode = 5
        versionName = "0.5.0"
    }

    buildTypes {
        release {
            // The build that goes on the phone: debug builds run Compose without ART optimisations
            // or baseline profiles and scroll visibly worse. R8 also strips Compose's tracing calls.
            isMinifyEnabled = true
            isShrinkResources = true
            // Personal sideloaded app: signed with the local debug key so it installs over the debug
            // build keeping hosts and settings. Use a real keystore before publishing anywhere.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Every text of the app is Spanish; the libraries bring theirs in some eighty languages.
    androidResources {
        localeFilters += "es"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Messages of BouncyCastle's certificate reviewer, which the app does not have.
            excludes += "/org/bouncycastle/x509/*.properties"
        }
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:presentation"))
    implementation(project(":adapters:sftp-jsch"))
    implementation(project(":adapters:database-room"))
    implementation(project(":adapters:prefs-datastore"))
    implementation(project(":adapters:crypto-keystore"))
    implementation(project(":adapters:local-files"))
    implementation(project(":adapters:network-android"))
    implementation(project(":adapters:documents-provider"))
    implementation(project(":ui:designsystem-compose"))
    implementation(project(":ui:compose"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.koin.test)
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.kotlinx.coroutines.test)
}
