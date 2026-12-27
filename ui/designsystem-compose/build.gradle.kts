plugins {
    alias(libs.plugins.portus.android.library)
    alias(libs.plugins.portus.android.compose)
}

android {
    namespace = "sh.portus.designsystem.compose"
}

dependencies {
    // Zero internal module dependencies: pure design tokens & UI primitives.
    implementation(libs.androidx.activity.compose)
    testImplementation(libs.junit4)
}
