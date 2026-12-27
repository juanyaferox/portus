package sh.portus.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Automated guardrail ensuring Hexagonal Architecture module boundaries
 * stay airtight even as Portus evolves.
 */
class HexagonalArchitectureBoundaryTest {

    private fun projectRoot(): File {
        var dir = File(System.getProperty("user.dir")!!).absoluteFile
        while (!File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile ?: error("Could not locate project root settings.gradle.kts")
        }
        return dir
    }

    private fun readBuildScript(relativePath: String): String =
        File(projectRoot(), relativePath).readText()

    @Test
    fun coreModulesAndSftpAdapterRemainPureKotlinJvm() {
        val domain = readBuildScript("core/domain/build.gradle.kts")
        val presentation = readBuildScript("core/presentation/build.gradle.kts")
        val sftpJsch = readBuildScript("adapters/sftp-jsch/build.gradle.kts")

        assertTrue(domain.contains("portus.kotlin.jvm"))
        assertFalse(domain.contains("project("))
        assertFalse(domain.contains("koin"))

        assertTrue(presentation.contains("portus.kotlin.jvm"))
        assertFalse(presentation.contains("android"))
        assertFalse(presentation.contains("koin"))
        assertFalse(presentation.contains(":adapters:"))

        assertTrue(sftpJsch.contains("portus.kotlin.jvm"))
        assertFalse(sftpJsch.contains("android"))
        assertFalse(sftpJsch.contains(":ui:"))
        assertFalse(sftpJsch.contains(":core:presentation"))
    }

    @Test
    fun uiModulesNeverDependOnDomainOrAdapters() {
        val ds = readBuildScript("ui/designsystem-compose/build.gradle.kts")
        val ui = readBuildScript("ui/compose/build.gradle.kts")

        assertFalse("designsystem-compose must have zero internal project deps", ds.contains("project("))

        assertTrue(ui.contains("project(\":core:presentation\")"))
        assertTrue(ui.contains("project(\":ui:designsystem-compose\")"))
        assertFalse(":ui:compose must NOT depend on :core:domain", ui.contains(":core:domain"))
        assertFalse(":ui:compose must NOT depend on any adapter", ui.contains(":adapters:"))
        assertFalse(
            ":ui:compose must stay free of platform security libs (the Activity injects DeviceAuthenticator)",
            ui.contains("biometric"),
        )
    }

    @Test
    fun everyIncludedModuleIsCoveredByTheBoundaryRules() {
        val settings = readBuildScript("settings.gradle.kts")
        val included = Regex("include\\(\"(:[^\"]+)\"\\)").findAll(settings).map { it.groupValues[1] }.toSet()
        val known = setOf(
            ":app", ":core:domain", ":core:presentation",
            ":adapters:sftp-jsch", ":adapters:database-room", ":adapters:prefs-datastore",
            ":adapters:crypto-keystore", ":adapters:local-files", ":adapters:network-android",
            ":adapters:documents-provider",
            ":ui:designsystem-compose", ":ui:compose",
        )
        assertTrue("Unknown module(s) not covered by architecture rules: ${included - known}", known.containsAll(included))
    }

    @Test
    fun drivenAdaptersRemainIsolatedFromEachOtherAndUi() {
        val adapters = listOf(
            "adapters/sftp-jsch/build.gradle.kts",
            "adapters/database-room/build.gradle.kts",
            "adapters/prefs-datastore/build.gradle.kts",
            "adapters/crypto-keystore/build.gradle.kts",
            "adapters/local-files/build.gradle.kts",
            "adapters/network-android/build.gradle.kts",
            "adapters/documents-provider/build.gradle.kts",
        )
        adapters.forEach { scriptPath ->
            val content = readBuildScript(scriptPath)
            assertTrue("$scriptPath must depend on :core:domain", content.contains("project(\":core:domain\")"))
            assertFalse("$scriptPath must not depend on other adapters", content.contains(":adapters:"))
            assertFalse("$scriptPath must not depend on :core:presentation", content.contains(":core:presentation"))
            assertFalse("$scriptPath must not depend on :ui:", content.contains(":ui:"))
        }
    }
}
