plugins {
    alias(libs.plugins.portus.kotlin.jvm)
}

dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(project(":core:domain"))
    testImplementation(testFixtures(project(":core:domain")))
}
