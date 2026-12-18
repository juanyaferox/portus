plugins {
    alias(libs.plugins.portus.android.library)
}

android {
    namespace = "sh.portus.adapter.prefs.datastore"
}

dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.datastore.preferences)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
