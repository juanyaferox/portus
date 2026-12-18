plugins {
    alias(libs.plugins.portus.android.library)
}

android {
    namespace = "sh.portus.adapter.crypto.keystore"
}

dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
