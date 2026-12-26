plugins {
    alias(libs.plugins.portus.kotlin.jvm)
}

dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.jsch)
    // JSch's Ed25519, X25519 and ChaCha20 on Android; without it they are silently not offered.
    runtimeOnly(libs.bouncycastle.bcprov)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.sshd.core)
    testImplementation(libs.sshd.sftp)
    testRuntimeOnly(libs.slf4j.simple)
}

tasks.test {
    // Android ignores the multi-release part of a jar, so JSch and BouncyCastle run there on their
    // plain Java 8 classes. The tests must see those same classes, not the ones for this JDK.
    jvmArgs("-Djdk.util.jar.enableMultiRelease=false")
}
