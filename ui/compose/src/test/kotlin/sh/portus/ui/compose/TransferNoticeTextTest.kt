package sh.portus.ui.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.portus.presentation.common.UiMessage
import sh.portus.designsystem.compose.components.ToastTone
import sh.portus.ui.compose.common.toSpanishText
import sh.portus.ui.compose.common.toastTone

/** What a finished (or big, still running) transfer says, and in which tone. */
class TransferNoticeTextTest {

    private fun up(done: Int, failed: Int = 0, name: String? = null, folder: Boolean = false, skipped: Int = 0) =
        UiMessage.TransfersFinished(isUpload = true, done = done, failed = failed, destination = "/srv/fotos", name = name, isFolder = folder, skipped = skipped)

    private fun down(done: Int, failed: Int = 0, name: String? = null) =
        UiMessage.TransfersFinished(isUpload = false, done = done, failed = failed, destination = "Descargas/Portus", name = name)

    @Test
    fun finishedUploadsSayWhatArrivedAndWhere() {
        assertEquals("«foto.jpg» subido a /srv/fotos", up(1, name = "foto.jpg").toSpanishText())
        assertEquals("5 archivos subidos a /srv/fotos", up(5).toSpanishText())
        assertEquals("«new.txt» subido a /srv/fotos · 2 omitidos: ya existían", up(1, name = "new.txt", skipped = 2).toSpanishText())
        assertEquals("3 archivos subidos a /srv/fotos · 1 omitido: ya existía", up(3, skipped = 1).toSpanishText())
        assertEquals("3 de 5 archivos subidos a /srv/fotos; 2 fallaron", up(3, failed = 2).toSpanishText())
        assertEquals("No se pudo subir ninguno de los 5 archivos a /srv/fotos", up(0, failed = 5).toSpanishText())
    }

    @Test
    fun filesThePhoneDoesNotLetReadAreCounted() {
        assertEquals("No se pudo leer 1 archivo del móvil", UiMessage.FilesUnreadable(1).toSpanishText())
        assertEquals("No se pudieron leer 3 archivos del móvil", UiMessage.FilesUnreadable(3).toSpanishText())
        assertEquals(ToastTone.WARNING, UiMessage.FilesUnreadable(3).toastTone())
    }

    @Test
    fun aPhoneFolderIsToldAsTheFolder() {
        assertEquals("Carpeta «vacaciones» subida a /srv/fotos: 12 archivos", up(12, name = "vacaciones", folder = true).toSpanishText())
        assertEquals("Carpeta «vacaciones» subida a /srv/fotos: 1 archivo", up(1, name = "vacaciones", folder = true).toSpanishText())
        assertEquals(
            "Carpeta «vacaciones» subida a medias a /srv/fotos: 10 de 12 archivos; 2 fallaron",
            up(10, failed = 2, name = "vacaciones", folder = true).toSpanishText(),
        )
        assertEquals(
            "No se pudo subir ningún archivo de «vacaciones» a /srv/fotos",
            up(0, failed = 3, name = "vacaciones", folder = true).toSpanishText(),
        )
    }

    @Test
    fun finishedDownloadsSayWhereTheyAre() {
        assertEquals("«movie.mkv» descargado en Descargas/Portus", down(1, name = "movie.mkv").toSpanishText())
        assertEquals("«conf.d.zip» descargado en Descargas/Portus", down(1, name = "conf.d.zip").toSpanishText())
        assertEquals("4 archivos descargados en Descargas/Portus", down(4).toSpanishText())
        assertEquals("3 de 4 archivos descargados en Descargas/Portus; 1 falló", down(3, failed = 1).toSpanishText())
        assertEquals("No se pudo descargar ninguno de los 4 archivos", down(0, failed = 4).toSpanishText())
    }

    @Test
    fun aBigDownloadSaysWhatIsComingAndThatItWillTell() {
        fun underway(name: String?, folder: Boolean, files: Int, folders: Int) =
            UiMessage.DownloadUnderway(name, folder, files, folders, "Descargas/Portus").toSpanishText()
        assertEquals("Descargando «movie.mkv» → Descargas/Portus. Tardará un poco: te aviso al terminar", underway("movie.mkv", false, 1, 0))
        assertEquals("Descargando «conf.d» en .zip → Descargas/Portus. Tardará un poco: te aviso al terminar", underway("conf.d", true, 0, 1))
        assertEquals(
            "Descargando 2 archivos y 1 carpeta en .zip → Descargas/Portus. Tardará un poco: te aviso al terminar",
            underway(null, false, 2, 1),
        )
        assertEquals("Descargando 3 carpetas en .zip → Descargas/Portus. Tardará un poco: te aviso al terminar", underway(null, false, 0, 3))
    }

    @Test
    fun allWentWellIsAConfirmationSomeFailingAWarningNoneAnError() {
        assertEquals(ToastTone.SUCCESS, up(5).toastTone())
        assertEquals(ToastTone.SUCCESS, down(1, name = "a").toastTone())
        assertEquals(ToastTone.WARNING, up(3, failed = 2).toastTone())
        assertEquals(ToastTone.ERROR, down(0, failed = 4).toastTone())
        assertEquals(ToastTone.INFO, UiMessage.DownloadUnderway("a", false, 1, 0, "Descargas/Portus").toastTone())
    }

    @Test
    fun longNamesStillFitTheToast() {
        val long = up(10, failed = 2, name = "Fotos del viaje a Japón 2026", folder = true)
            .copy(destination = "/home/ferox/compartido/familia")
        // Three toast lines at 340 dp hold about 120 characters.
        assertTrue(long.toSpanishText(), long.toSpanishText().length <= 120)
    }
}
