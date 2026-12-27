package sh.portus.adapter.sftp.jsch

import sh.portus.domain.model.FailureReason
import java.io.IOException

/** A failure whose [reason] is known where it happens and must reach the user as it is, not as a dropped link. */
internal class KnownFailureException(
    val reason: FailureReason,
    cause: Throwable? = null,
) : IOException(reason.name, cause)
