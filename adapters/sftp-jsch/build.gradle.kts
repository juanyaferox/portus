plugins {
    alias(libs.plugins.portus.kotlin.jvm)
}

dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.jsch)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.sshd.core)
    testImplementation(libs.sshd.sftp)
    testRuntimeOnly(libs.slf4j.simple)
}
