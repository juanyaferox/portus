plugins {
    `kotlin-dsl`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.compose.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("portusKotlinJvm") {
            id = "portus.kotlin.jvm"
            implementationClass = "sh.portus.buildlogic.PortusKotlinJvmPlugin"
        }
        register("portusAndroidLibrary") {
            id = "portus.android.library"
            implementationClass = "sh.portus.buildlogic.PortusAndroidLibraryPlugin"
        }
        register("portusAndroidCompose") {
            id = "portus.android.compose"
            implementationClass = "sh.portus.buildlogic.PortusAndroidComposePlugin"
        }
        register("portusAndroidApplication") {
            id = "portus.android.application"
            implementationClass = "sh.portus.buildlogic.PortusAndroidApplicationPlugin"
        }
    }
}
