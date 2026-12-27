plugins {
    alias(libs.plugins.portus.android.library)
}

android {
    namespace = "sh.portus.adapter.documents"
}

dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
}
