package sh.portus.domain.port.outbound

import sh.portus.domain.model.RemoteDocument

/** Whoever shows the servers to other apps, told when what it shows is out of date. */
interface DocumentsListener {
    fun serversChanged()
    fun folderChanged(folder: RemoteDocument)
}
