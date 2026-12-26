package sh.portus.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FileKind
import sh.portus.domain.model.FileKindClassifier
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.PermissionBit
import sh.portus.domain.model.PermissionScope
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.service.ByteSizeFormatter
import sh.portus.domain.service.NameTruncator
import sh.portus.domain.service.NodeSorter

class DomainValueObjectsTest {

    @Test
    fun `RemotePath normalizes slashes, dot and parent segments`() {
        assertEquals(RemotePath.ROOT, RemotePath.of(""))
        assertEquals(RemotePath.ROOT, RemotePath.of("///"))
        assertEquals("/srv/docker/nginx", RemotePath.of("/srv//docker/./other/../nginx/").value)
        assertEquals(RemotePath.of("/srv/docker"), RemotePath.of("/srv/docker/nginx").parent())
        assertEquals(RemotePath.ROOT, RemotePath.of("/srv").parent())
        assertEquals(RemotePath.ROOT, RemotePath.ROOT.parent())
        assertEquals("/srv/docker/nginx/conf.d", RemotePath.of("/srv/docker/nginx").resolve("conf.d").value)

        val segs = RemotePath.of("/srv/docker/nginx").segments()
        assertEquals(listOf("/", "srv", "docker", "nginx"), segs.map { it.label })
        assertEquals(RemotePath.of("/srv/docker"), segs[2].fullPath)
    }

    @Test
    fun `RemotePath keeps the spaces of a name, and only a path typed by the user is trimmed`() {
        for (raw in listOf("/srv/notas.txt ", "/srv/ notas.txt", "/srv/   ", "/srv/.. ", "/srv/carpeta /a\nb\t")) {
            assertEquals(raw, RemotePath.of(raw).value)
            assertEquals(raw, RemotePath.of(raw).parent().resolve(RemotePath.of(raw).name).value)
            assertEquals(raw, RemotePath.of(raw).segments().last().fullPath.value)
        }
        assertEquals(DomainResult.ok(RemotePath.of("/srv/notas.txt")), RemotePath.parseOrError("  /srv/notas.txt \n"))
    }

    @Test
    fun `An entry of a listing stays inside its folder whatever the server calls it`() {
        val folder = RemotePath.of("/srv/fotos")
        for (name in listOf("notas.txt ", "   ", ".. ", "...", "a\\b", "*")) {
            assertEquals("/srv/fotos/$name", folder.entry(name)?.value)
        }
        assertEquals("/etc", RemotePath.ROOT.entry("etc")?.value)
        for (name in listOf("", ".", "..", "/etc", "../otra", "a/b", "a\u0000b")) {
            assertNull(folder.entry(name), "«$name» is not the name of one entry")
        }
    }

    @Test
    fun `PosixPermissions converts octal, rwx and toggles bits accurately`() {
        val p755 = PosixPermissions.fromOctal("755")!!
        assertEquals("0755", p755.toOctalString())
        assertEquals("755", p755.toCompactOctal())
        assertEquals("rwxr-xr-x", p755.toRwxString())
        assertTrue(p755.has(PermissionScope.OWNER, PermissionBit.EXECUTE))
        assertFalse(p755.has(PermissionScope.GROUP, PermissionBit.WRITE))

        val p775 = p755.toggle(PermissionScope.GROUP, PermissionBit.WRITE)
        assertEquals("0775", p775.toOctalString())
        assertEquals("rwxrwxr-x", p775.toRwxString())
        assertNull(PosixPermissions.fromOctal("899"))
    }

    @Test
    fun `GridColumns defaults to 1 (list) and clamps between 1 and 6`() {
        assertEquals(1, GridColumns.DEFAULT.value)
        assertEquals(1, GridColumns.of(0).value)
        assertEquals(6, GridColumns.of(99).value)
        assertEquals(1, GridColumns.DEFAULT.stepIn().value)
        assertEquals(2, GridColumns.DEFAULT.stepOut().value)
        assertEquals(3, GridColumns(4).stepIn().value)
        assertEquals(5, GridColumns(4).stepOut().value)
    }

    @Test
    fun `NameTruncator preserves full name in list mode and preserves extension on dense grids`() {
        assertEquals(
            "docker-compose.override.yml",
            NameTruncator.truncate("docker-compose.override.yml", GridColumns(1)),
        )
        val truncated4 = NameTruncator.truncate("docker-compose.override.yml", GridColumns(4))
        assertTrue(truncated4.endsWith(".yml"), "Expected .yml suffix in $truncated4")
        assertTrue(truncated4.length <= 16)

        val tgz = NameTruncator.truncate("prod-backup-2026-12.tar.gz", GridColumns(4))
        assertTrue(tgz.endsWith(".tar.gz"), "Expected .tar.gz suffix in $tgz")
    }

    @Test
    fun `names are ordered the way a person counts and reads`() {
        val names = listOf("foto10.jpg", "zeta", "foto2.jpg", "Ángel", "foto002.jpg", "ñu", "Foto1.jpg", "oso", "nube", "v1.10", "v1.9")
        val sorted = NodeSorter.filterAndSort(names.map { file(it, 1) }, UserPreferences()).map { it.name }
        assertEquals(
            listOf("Ángel", "Foto1.jpg", "foto2.jpg", "foto002.jpg", "foto10.jpg", "ñu", "nube", "oso", "v1.9", "v1.10", "zeta"),
            sorted,
        )
    }

    @Test
    fun `numbers longer than any integer are still compared`() {
        val names = listOf("99999999999999999999999", "100000000000000000000000", "5")
        assertEquals(
            listOf("5", "99999999999999999999999", "100000000000000000000000"),
            NodeSorter.filterAndSort(names.map { file(it, 1) }, UserPreferences()).map { it.name },
        )
    }

    @Test
    fun `searching ignores accents, however the server composes them`() {
        val decomposed = "Cancio\u0301n.mp3"
        val nodes = listOf("Canción.mp3", decomposed, "otra.mp3").map { file(it, 1) }
        for (query in listOf("cancion", "CANCIÓN", "canción")) {
            assertEquals(setOf("Canción.mp3", decomposed), NodeSorter.filterAndSort(nodes, UserPreferences(), query).map { it.name }.toSet())
        }
    }

    @Test
    fun `by size or type, folders keep their order by name`() {
        val nodes = listOf(
            dir("b.old").copy(sizeBytes = 4096),
            dir("c").copy(sizeBytes = 12288),
            dir("a.zip").copy(sizeBytes = 8192),
            file("z.txt", 1),
            file("y.txt", 9),
        )
        for (field in listOf(SortField.SIZE, SortField.TYPE)) {
            for (direction in SortDirection.entries) {
                val sorted = NodeSorter.filterAndSort(nodes, UserPreferences(sortField = field, sortDirection = direction))
                assertEquals(listOf("a.zip", "b.old", "c"), sorted.take(3).map { it.name }, "$field $direction")
            }
        }
    }

    @Test
    fun `NodeSorter honors foldersFirst, dotfiles and sort criteria`() {
        val nodes = listOf(
            file("zebra.log", 200),
            file(".env", 50),
            dir("conf.d"),
            file("alpha.conf", 900),
        )

        val defaultSorted = NodeSorter.filterAndSort(nodes, UserPreferences())
        assertEquals(listOf("conf.d", ".env", "alpha.conf", "zebra.log"), defaultSorted.map { it.name })

        val noDotsBySize = NodeSorter.filterAndSort(
            nodes,
            UserPreferences(
                showDotfiles = false,
                sortField = SortField.SIZE,
                sortDirection = SortDirection.DESCENDING,
            ),
        )
        assertEquals(listOf("conf.d", "alpha.conf", "zebra.log"), noDotsBySize.map { it.name })
    }

    @Test
    fun `FileKindClassifier and ByteSizeFormatter classify accurately`() {
        assertEquals(FileKind.SECRET, FileKindClassifier.classify(file(".env", 10)))
        assertEquals(FileKind.EXECUTABLE, FileKindClassifier.classify(file("deploy.sh", 10)))
        assertEquals(FileKind.ARCHIVE, FileKindClassifier.classify(file("backup.tar.gz", 10)))
        assertEquals("TGZ", FileKindClassifier.badgeOf(file("backup.tar.gz", 10)))
        assertEquals("512 B", ByteSizeFormatter.format(512))
        assertEquals("1.5 KB", ByteSizeFormatter.format(1536))
    }

    private fun dir(name: String) = RemoteNode.Directory(
        name = name,
        path = RemotePath.of("/$name"),
        sizeBytes = 4096,
        permissions = PosixPermissions.DEFAULT_DIRECTORY,
        owner = "ferox",
        group = "ops",
        modifiedAtEpochMillis = 1000L,
    )

    private fun file(name: String, size: Long) = RemoteNode.File(
        name = name,
        path = RemotePath.of("/$name"),
        sizeBytes = size,
        permissions = PosixPermissions.DEFAULT_FILE,
        owner = "ferox",
        group = "ops",
        modifiedAtEpochMillis = 1000L,
    )

    @Test
    fun `a type badge is only a real short extension, never a truncated word`() {
        assertEquals("YML", FileKindClassifier.badgeOf(file("compose.yml", 10)))
        assertEquals("JSON", FileKindClassifier.badgeOf(file("a.json", 10)))
        assertEquals(null, FileKindClassifier.badgeOf(file("world.zip:Zone.Identifier", 25)))
    }
}
