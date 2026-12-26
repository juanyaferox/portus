package sh.portus.adapter.documents

import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemoteDocument
import sh.portus.domain.model.RemotePath
import java.io.FileNotFoundException

/**
 * The id Android knows [this] by, «server:/path», or «server:» for the folder the server opens in. Other
 * apps keep it, so it must mean the same in every version of Portus.
 */
internal fun RemoteDocument.toDocumentId(): String = "${hostId.value}:${path?.value.orEmpty()}"

internal fun documentOf(id: String): RemoteDocument {
    // The id of a server has no «:», and a path may.
    val server = id.substringBefore(':')
    val path = id.substringAfter(':', missingDelimiterValue = "?")
    if (server.isBlank() || (path.isNotEmpty() && !path.startsWith('/'))) throw FileNotFoundException("Not a document of Portus: $id")
    return RemoteDocument(HostId(server), path.takeIf { it.isNotEmpty() }?.let(RemotePath::of))
}
