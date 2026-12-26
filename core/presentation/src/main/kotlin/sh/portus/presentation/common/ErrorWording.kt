package sh.portus.presentation.common

import sh.portus.domain.model.SftpError

/**
 * How one kind of failure is told, in its two lengths: a few words for a queue row, and one
 * sentence saying why for a toast or the system notification. The sentence may name only what the
 * user knows (`subject`: a server, file, path or user name), never an exception or server message.
 */
private class Wording(val short: String, val sentence: (subject: String?) -> String)

/** The one table of failure wording: every place that tells the user why something failed reads it. */
private fun ErrorKind.wording(): Wording = when (this) {
    ErrorKind.UNREACHABLE -> Wording("El servidor no responde (¿VPN activa?)") {
        "${it ?: "El servidor"} no responde. Comprueba la VPN o la red."
    }
    ErrorKind.AUTH_FAILED -> Wording("Usuario, contraseña o clave rechazados") {
        "El servidor rechazó el usuario, la contraseña o la clave."
    }
    ErrorKind.HOST_KEY_UNKNOWN -> Wording("Servidor sin verificar") {
        "Hay que verificar la identidad de ${it ?: "este servidor"} antes de conectar."
    }
    ErrorKind.HOST_KEY_CHANGED -> Wording("La identidad del servidor cambió") {
        "La identidad de ${it ?: "este servidor"} ha cambiado. No te conectes si no lo esperabas."
    }
    ErrorKind.PERMISSION_DENIED -> Wording("Sin permiso en esa carpeta") {
        if (it != null) "Tu usuario no tiene permiso sobre «$it»." else "Tu usuario no tiene permiso para hacer eso en el servidor."
    }
    ErrorKind.NOT_FOUND -> Wording("Ya no existe en el servidor") {
        if (it != null) "«$it» ya no existe en el servidor." else "Ya no existe en el servidor."
    }
    ErrorKind.ALREADY_EXISTS -> Wording("Ya existe en el destino") {
        if (it != null) "Ya hay algo llamado «$it» ahí." else "Ya hay algo con ese nombre ahí."
    }
    ErrorKind.NOT_A_DIRECTORY -> Wording("No es una carpeta") {
        if (it != null) "«$it» es un archivo, no una carpeta." else "Eso es un archivo, no una carpeta."
    }
    ErrorKind.INVALID_PATH -> Wording("Ruta no válida") {
        "Esa ruta no es válida. Escríbela como /carpeta/subcarpeta."
    }
    ErrorKind.DISCONNECTED -> Wording("Se perdió la conexión") {
        "Se perdió la conexión con el servidor. Vuelve a intentarlo."
    }
    ErrorKind.TRANSFER_IN_PROGRESS -> Wording("Tiene una transferencia en curso") {
        "${if (it != null) "«$it»" else "Ese elemento"} tiene una transferencia en curso. Cancélala antes."
    }
    ErrorKind.CANCELLED -> Wording("Cancelado") { "Operación cancelada." }
    ErrorKind.LOCAL_FILE_UNREADABLE -> Wording("No se pudo leer del móvil") {
        "No se pudo leer ${if (it != null) "«$it»" else "el archivo"} del móvil. Puede que ya no exista."
    }
    ErrorKind.LOCAL_SAVE_FAILED -> Wording("No se pudo guardar en el móvil") {
        "No se pudo guardar el archivo en el móvil."
    }
    ErrorKind.LOCAL_STORAGE_FULL -> Wording("Sin espacio en el móvil") {
        "No queda espacio en el móvil. Libera algo y vuelve a intentarlo."
    }
    ErrorKind.REMOTE_STORAGE_FULL -> Wording("Sin espacio en el servidor") { "No queda espacio en el servidor." }
    ErrorKind.CHARACTER_NOT_IN_ENCODING -> Wording("Carácter no admitido") {
        "La codificación de este archivo no admite ${if (it != null) "«$it»" else "uno de los caracteres"}."
    }
    ErrorKind.FOLDER_NOT_WRITABLE -> Wording("Sin permiso en esa carpeta") {
        "Para guardar hace falta crear archivos en ${if (it != null) "«$it»" else "esa carpeta"}, y no tienes permiso."
    }
    ErrorKind.REMOTE_FILE_CHANGED -> Wording("Cambió en el servidor al leerlo") {
        "El archivo cambió en el servidor mientras se leía. Vuelve a intentarlo."
    }
    ErrorKind.NOT_RESUMABLE -> Wording("No se puede continuar: reintenta") {
        "Esta descarga no puede continuar donde se quedó. Vuelve a empezarla."
    }
    ErrorKind.NOT_SUPPORTED -> Wording("El servidor no lo admite") { "Este servidor no admite esa operación." }
    ErrorKind.SPECIAL_FILE -> Wording("No es un archivo normal") {
        "${if (it != null) "«$it»" else "Eso"} no es un archivo normal y no se puede copiar."
    }
    ErrorKind.OTHER_DISK -> Wording("Está en otro disco") {
        "${if (it != null) "«$it»" else "Eso"} no se puede mover a otro disco del servidor. Cópialo y borra el original."
    }
    ErrorKind.INTO_ITSELF -> Wording("No cabe dentro de sí misma") {
        "${if (it != null) "«$it»" else "Una carpeta"} no se puede pegar dentro de sí misma."
    }
    ErrorKind.HOST_MISSING -> Wording("Servidor ya no guardado") { "Ese servidor ya no está guardado." }
    ErrorKind.NO_SAVED_CREDENTIALS -> Wording("Sin contraseña guardada") {
        "No hay contraseña guardada para este servidor. Edítalo y vuelve a escribirla."
    }
    ErrorKind.PASSWORD_REQUIRED -> Wording("Pide contraseña o clave") {
        "El servidor no deja entrar sin contraseña. Edítalo y elige contraseña o clave."
    }
    ErrorKind.SECRET_NOT_STORED -> Wording("Contraseña sin guardar") {
        "No se pudo guardar la contraseña o la clave en el móvil. Vuelve a intentarlo."
    }
    ErrorKind.PRIVATE_KEY_INVALID -> Wording("Clave privada no válida") {
        "La clave privada no es válida o está incompleta."
    }
    ErrorKind.KEY_PASSPHRASE_REJECTED -> Wording("Passphrase incorrecta") {
        "La passphrase de la clave falta o no es correcta."
    }
    ErrorKind.INCOMPLETE_HOST -> Wording("Faltan datos del servidor") { "Faltan datos del servidor. Revisa el formulario." }
    ErrorKind.SERVER_TIMED_OUT -> Wording("El servidor no respondió a tiempo") {
        "El servidor tardó demasiado en responder. Vuelve a intentarlo."
    }
    ErrorKind.ENCRYPTION_MISMATCH -> Wording("Cifrado no compatible") {
        "El servidor y el móvil no coinciden en ningún cifrado SSH."
    }
    ErrorKind.UNKNOWN -> Wording("Algo falló: reintenta") { "Algo falló en el servidor. Vuelve a intentarlo." }
}

/** The sentence a toast shows for this failure. */
fun UiMessage.ConnectionError.sentence(): String = when {
    server == null -> kind.wording().sentence(subject)
    kind in ABOUT_THE_SERVER -> kind.wording().sentence(server)
    else -> kind.wording().sentence(subject).saidOf(server)
}

/** The kinds whose sentence names the server itself. */
private val ABOUT_THE_SERVER = setOf(ErrorKind.UNREACHABLE, ErrorKind.HOST_KEY_UNKNOWN, ErrorKind.HOST_KEY_CHANGED)

/** With two servers in play, which of them it is comes first. */
private fun String.saidOf(server: String): String = "$server: ${replaceFirstChar { it.lowercase() }}"

/** The same sentence straight from the domain error, for surfaces outside the screens (notifications). */
fun SftpError.failureSentence(): String = toUiMessage().sentence()

/** The few words a failed transfer shows in its queue row. */
internal fun SftpError.toShortSpanish(): String = toUiMessage().let { message ->
    val short = message.kind.wording().short
    message.server?.let(short::saidOf) ?: short
}
