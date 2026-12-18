plugins {
    alias(libs.plugins.portus.android.library)
    alias(libs.plugins.portus.android.compose)
}

android {
    namespace = "sh.portus.ui.compose"
}

dependencies {
    implementation(project(":core:presentation"))
    implementation(project(":ui:designsystem-compose"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.koin.androidx.compose)

    // Headless render tests (Robolectric native graphics) for every screen + PNG captures
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
