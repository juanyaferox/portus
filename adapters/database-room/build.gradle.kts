plugins {
    alias(libs.plugins.portus.android.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "sh.portus.adapter.database.room"
}

dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.room.testing)
    testImplementation(libs.kotlinx.coroutines.test)
}
