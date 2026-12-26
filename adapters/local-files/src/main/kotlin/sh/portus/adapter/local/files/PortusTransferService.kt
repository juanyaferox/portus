package sh.portus.adapter.local.files

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.RetryReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.outbound.TransferBackgroundBridge
import sh.portus.domain.service.ByteSizeFormatter
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground Service keeping active SFTP downloads & file previews alive
 * when the user switches apps or locks the screen, with live progress notifications.
 *
 * Only the service stops itself: Android kills the app if a service started with
 * startForegroundService() is stopped before it entered the foreground.
 */
class PortusTransferService : Service() {

    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Always satisfy startForegroundService() contract before anything else
        if (enterForeground()) {
            running.set(this)
            stopIfIdle()
        } else {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** False when Android refuses it: the app is in the background, or its daily time limit is spent. */
    private fun enterForeground(): Boolean {
        val notification = buildOngoingNotification(this, currentSummary.get())
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    ONGOING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(ONGOING_NOTIFICATION_ID, notification)
            }
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    /** Android 15 gives data transfers 6 hours a day in the background and kills the app if this goes on. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        running.set(null)
        onAction.get()?.invoke(ACTION_TIME_LIMIT)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        running.compareAndSet(this, null)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    /** Main thread. Stops by start id, so a start already on its way keeps the service up. */
    internal fun stopIfIdle() {
        if (currentSummary.get().activeCount > 0) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    internal data class OngoingSummary(
        val title: String = "Portus SFTP",
        val content: String = "Preparando archivo…",
        val progressPercent: Int = 0,
        val indeterminate: Boolean = true,
        val activeCount: Int = 0,
        val isPreviewOnly: Boolean = false,
        val isUploadOnly: Boolean = false,
        val isWaitingOnly: Boolean = false,
    )

    companion object {
        const val CHANNEL_ONGOING = "portus_transfers_ongoing"
        const val CHANNEL_DONE = "portus_transfers_done"
        const val ONGOING_NOTIFICATION_ID = 4101
        const val PAUSED_NOTIFICATION_ID = 4102

        const val ACTION_UPDATE = "sh.portus.action.TRANSFER_UPDATE"
        const val ACTION_PAUSE = "sh.portus.action.TRANSFER_PAUSE"
        const val ACTION_RESUME = "sh.portus.action.TRANSFER_RESUME"
        const val ACTION_CANCEL = "sh.portus.action.TRANSFER_CANCEL"

        /** Not a button: the service itself, when Android gives it no more time. */
        const val ACTION_TIME_LIMIT = "sh.portus.action.TRANSFER_TIME_LIMIT"

        /** The service, once it has entered the foreground. */
        internal val running = AtomicReference<PortusTransferService?>(null)
        internal val currentSummary = AtomicReference(OngoingSummary())
        internal val openApp = AtomicReference<Intent?>(null)
        internal val onAction = AtomicReference<((action: String?) -> Unit)?>(null)
        private val completionNotificationId = AtomicInteger(4200)

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val ongoing = NotificationChannel(
                CHANNEL_ONGOING,
                "Transferencias SFTP en curso",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Progreso en vivo de descargas, subidas y apertura de archivos SFTP"
                setShowBadge(false)
            }
            val done = NotificationChannel(
                CHANNEL_DONE,
                "Transferencias SFTP completadas",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Avisos cuando termina o falla una transferencia SFTP"
            }
            nm.createNotificationChannel(ongoing)
            nm.createNotificationChannel(done)
        }

        internal fun buildOngoingNotification(context: Context, summary: OngoingSummary): Notification {
            ensureChannels(context)
            val smallIcon = when {
                summary.isWaitingOnly -> R.drawable.ic_portus_notif_retry
                summary.isPreviewOnly -> R.drawable.ic_portus_notif_open
                summary.isUploadOnly -> R.drawable.ic_portus_notif_upload
                else -> R.drawable.ic_portus_notif_download
            }

            val builder = NotificationCompat.Builder(context, CHANNEL_ONGOING)
                .setColor(ContextCompat.getColor(context, R.color.portus_notification_accent))
                .setSmallIcon(smallIcon)
                .setContentTitle(summary.title)
                .setContentText(summary.content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(100, summary.progressPercent, summary.indeterminate)
                .setContentIntent(openAppPendingIntent(context))
            // A file being opened has someone waiting for it: there is nothing to pause.
            if (!summary.isPreviewOnly) builder.addAction(0, "Pausar", buttonPendingIntent(context, ACTION_PAUSE))
            return builder.addAction(0, "Cancelar", buttonPendingIntent(context, ACTION_CANCEL)).build()
        }

        internal fun buttonPendingIntent(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
            context,
            2,
            Intent(context, TransferActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        internal fun openAppPendingIntent(context: Context): PendingIntent? = openApp.get()?.let {
            PendingIntent.getActivity(
                context,
                1,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        internal fun nextCompletionId(): Int = completionNotificationId.getAndIncrement()
    }
}

/** The buttons of the transfer notifications: they work with the service stopped too. */
class TransferActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        PortusTransferService.onAction.get()?.invoke(intent.action)
    }
}

/** Called from the transfer threads and from the main one, so everything it does takes its lock. */
class AndroidTransferBackgroundBridge(
    private val context: Context,
    /** Opens the app from a notification. Names its activity: a launcher alias dies with the icon's colour. */
    openApp: Intent,
    /** Why a transfer failed, in the app's own words (the composition root passes presentation's). */
    private val failureReason: (SftpError) -> String,
) : TransferBackgroundBridge {

    private var activeTasks: List<TransferTask> = emptyList()

    private var pausedTasks: List<TransferTask> = emptyList()

    /** Android stopped the transfers and lets no service start until the app is opened. */
    private var timeLimitReached: Boolean = false

    private var lastNotifyAtMs: Long = 0L

    private var appInForeground: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lateUpdate = Runnable { showLateUpdate() }

    /** The foreground service keeps the process, not the CPU: with the screen off, a retry's wait would stop. */
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Portus:transfers")
        .apply { setReferenceCounted(false) }

    private val completionNotificationIds = HashMap<String, Int>()

    private class Finished(val task: TransferTask, val notifyAlone: () -> Unit)

    /** What ended since the queue was last empty. A retried transfer counts once, as it ended last. */
    private val finished = LinkedHashMap<TransferId, Finished>()

    init {
        PortusTransferService.openApp.set(openApp)
        // The queue lives in memory: what an earlier process left paused can no longer be resumed.
        context.getSystemService(NotificationManager::class.java)?.cancel(PortusTransferService.PAUSED_NOTIFICATION_ID)
    }

    /** What the notification buttons do to each transfer they are about. */
    fun bindActions(pause: (TransferId) -> Unit, resume: (TransferId) -> Unit, cancel: (TransferId) -> Unit) {
        PortusTransferService.onAction.set { action ->
            // Called without the lock: the queue answers through onActiveTransfersChanged.
            val (active, paused) = synchronized(this) {
                if (action == PortusTransferService.ACTION_TIME_LIMIT) timeLimitReached = true
                activeTasks to pausedTasks
            }
            when (action) {
                PortusTransferService.ACTION_TIME_LIMIT -> active.forEach { pause(it.id) }
                PortusTransferService.ACTION_PAUSE ->
                    active.filter { it.purpose != TransferPurpose.OPEN_PREVIEW }.forEach { pause(it.id) }
                PortusTransferService.ACTION_RESUME -> paused.forEach { resume(it.id) }
                PortusTransferService.ACTION_CANCEL -> active.forEach { cancel(it.id) }
            }
        }
    }

    @Synchronized
    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        if (!inForeground) return
        // Android refuses the service in the background or past its time limit; from here it does not.
        if (activeTasks.isNotEmpty() && PortusTransferService.running.get() == null) startService()
        if (timeLimitReached) {
            timeLimitReached = false
            if (activeTasks.isEmpty() && pausedTasks.isNotEmpty()) showPaused()
        }
    }

    @Synchronized
    override fun onActiveTransfersChanged(activeTasks: List<TransferTask>, pausedTasks: List<TransferTask>) {
        val appContext = context.applicationContext
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val newlyPaused = pausedTasks.map { it.id } != this.pausedTasks.map { it.id }
        val wasActive = this.activeTasks.isNotEmpty()
        this.activeTasks = activeTasks
        this.pausedTasks = pausedTasks

        if (activeTasks.isEmpty()) {
            PortusTransferService.currentSummary.set(PortusTransferService.OngoingSummary(activeCount = 0))
            // A service that has not started yet sees for itself that nothing is active.
            PortusTransferService.running.get()?.let { mainHandler.post(it::stopIfIdle) }
            BackgroundTransferJob.finish()
            if (wakeLock.isHeld) wakeLock.release()
            nm?.cancel(PortusTransferService.ONGOING_NOTIFICATION_ID)
            when {
                pausedTasks.isEmpty() -> nm?.cancel(PortusTransferService.PAUSED_NOTIFICATION_ID)
                wasActive || newlyPaused -> showPaused()
            }
            notifyFinished()
            return
        }

        PortusTransferService.currentSummary.set(buildSummary(activeTasks))
        if (!wasActive) {
            timeLimitReached = false
            nm?.cancel(PortusTransferService.PAUSED_NOTIFICATION_ID)
            startService()
        } else {
            // Android drops updates that come too fast, so they are spaced; the last one always shows.
            val wait = lastNotifyAtMs + MIN_UPDATE_GAP_MS - SystemClock.uptimeMillis()
            mainHandler.removeCallbacks(lateUpdate)
            if (wait > 0L) mainHandler.postDelayed(lateUpdate, wait) else showOngoing()
        }
    }

    private fun startService() {
        val appContext = context.applicationContext
        lastNotifyAtMs = SystemClock.uptimeMillis()
        wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        val started = runCatching {
            val start = Intent(appContext, PortusTransferService::class.java).apply {
                action = PortusTransferService.ACTION_UPDATE
            }
            ContextCompat.startForegroundService(appContext, start)
        }.isSuccess
        if (!started) {
            BackgroundTransferJob.schedule(appContext)
            showOngoing()
        }
    }

    @Synchronized
    private fun showLateUpdate() {
        if (activeTasks.isNotEmpty()) showOngoing()
    }

    private fun showOngoing() {
        // Being paused: the notification that says so is next.
        if (timeLimitReached) return
        val appContext = context.applicationContext
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        lastNotifyAtMs = SystemClock.uptimeMillis()
        wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        runCatching {
            nm.notify(
                PortusTransferService.ONGOING_NOTIFICATION_ID,
                PortusTransferService.buildOngoingNotification(appContext, PortusTransferService.currentSummary.get()),
            )
        }
    }

    /**
     * Everything left is paused: the service is gone, so this one waits quietly and can be swiped away.
     * At Android's time limit it is heard, and offers no «Reanudar»: only opening the app gives more time.
     */
    private fun showPaused() {
        val appContext = context.applicationContext
        PortusTransferService.ensureChannels(appContext)
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val single = pausedTasks.singleOrNull()
        val builder = NotificationCompat.Builder(
            appContext,
            if (timeLimitReached) PortusTransferService.CHANNEL_DONE else PortusTransferService.CHANNEL_ONGOING,
        )
            .setColor(ContextCompat.getColor(appContext, R.color.portus_notification_accent))
            .setSmallIcon(R.drawable.ic_portus_notif_pause)
            .setContentTitle(if (single != null) "Transferencia en pausa" else "${pausedTasks.size} transferencias en pausa")
            .setContentIntent(PortusTransferService.openAppPendingIntent(appContext))
        if (timeLimitReached) {
            builder.setContentText("Android solo da 6 horas al día. Abre Portus para seguir.")
        } else {
            builder.setContentText(single?.fileName ?: "Seguirán desde donde iban")
                .setSilent(true)
                .addAction(
                    0,
                    "Reanudar",
                    PortusTransferService.buttonPendingIntent(appContext, PortusTransferService.ACTION_RESUME),
                )
        }
        runCatching { nm.notify(PortusTransferService.PAUSED_NOTIFICATION_ID, builder.build()) }
    }

    /** One notification for all that ended, once nothing is active. With the app open the toast says it. */
    private fun notifyFinished() {
        val ended = finished.values.toList()
        finished.clear()
        if (ended.isEmpty() || appInForeground) return
        if (ended.size == 1) ended.single().notifyAlone() else notifyBatch(ended.map { it.task })
    }

    private fun finish(task: TransferTask, notifyAlone: () -> Unit) {
        finished[task.id] = Finished(task, notifyAlone)
        if (activeTasks.isEmpty()) notifyFinished()
    }

    private fun notifyBatch(tasks: List<TransferTask>) {
        val appContext = context.applicationContext
        PortusTransferService.ensureChannels(appContext)
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val outcomes = tasks.mapNotNull { (it.state as? TransferState.Completed)?.outcome }
        val failures = tasks.mapNotNull { task -> (task.state as? TransferState.Failed)?.let { reasonOf(task, it.error) } }
        val kind = when (tasks.count { it.purpose == TransferPurpose.UPLOAD }) {
            0 -> "descargas"
            tasks.size -> "subidas"
            else -> "transferencias"
        }
        val title = when {
            failures.isEmpty() -> "${tasks.size} $kind completadas"
            outcomes.isEmpty() -> "${tasks.size} $kind fallidas"
            else -> "${outcomes.size} de ${tasks.size} $kind completadas"
        }
        val places = tasks.map {
            if (it.purpose == TransferPurpose.UPLOAD) "${it.hostName}:${it.remotePath.parent().value}" else "Descargas/Portus"
        }
        val text = when (failures.distinct().size) {
            0 -> places.distinct().joinToString(" · ")
            1 -> failures.first()
            else -> "Abre Portus para ver qué falló."
        }
        val skipped = outcomes.sumOf { (it as? TransferOutcome.SavedLocally)?.skippedEntries ?: 0 }

        val notification = NotificationCompat.Builder(appContext, PortusTransferService.CHANNEL_DONE)
            .setColor(ContextCompat.getColor(appContext, R.color.portus_notification_accent))
            .setSmallIcon(if (failures.isEmpty()) R.drawable.ic_portus_notif_done else R.drawable.ic_portus_notif_error)
            .setContentTitle(title)
            .setContentText(text + skippedText(skipped))
            .setAutoCancel(true)
            .setContentIntent(PortusTransferService.openAppPendingIntent(appContext))
            .build()
        runCatching { nm.notify(PortusTransferService.nextCompletionId(), notification) }
    }

    @Synchronized
    override fun onTransferCompleted(task: TransferTask, localFile: LocalFileRef) {
        when (task.purpose) {
            // Someone waits for this file: it is not kept for the end of the queue.
            TransferPurpose.OPEN_PREVIEW -> notifyDownloaded(task, localFile)
            TransferPurpose.DOWNLOAD -> finish(task) { notifyDownloaded(task, localFile) }
            // Uploads never produce a local file; their completion goes through onUploadCompleted.
            TransferPurpose.UPLOAD -> Unit
        }
    }

    private fun notifyDownloaded(task: TransferTask, localFile: LocalFileRef) {
        val appContext = context.applicationContext
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        // When opening a preview file while the app is already in foreground, Portus launches
        // the viewer immediately so we avoid leaving a lingering "Listo para abrir" notification.
        if (task.purpose == TransferPurpose.OPEN_PREVIEW && appInForeground) {
            completionNotificationIds.remove(localFile.absolutePath)?.let { oldId ->
                runCatching { nm.cancel(oldId) }
            }
            return
        }

        PortusTransferService.ensureChannels(appContext)

        val isPreview = task.purpose == TransferPurpose.OPEN_PREVIEW
        val title = if (isPreview) "Listo para abrir" else "Descarga completada"
        val sizeText = ByteSizeFormatter.format(localFile.sizeBytes)
        val skipped = ((task.state as? TransferState.Completed)?.outcome as? TransferOutcome.SavedLocally)
            ?.skippedEntries ?: 0
        val subtitle = if (isPreview) {
            "${localFile.fileName} ($sizeText) · Caché temporal · Toca para abrir"
        } else {
            "${localFile.fileName} ($sizeText) · Descargas/Portus${skippedText(skipped)}"
        }
        val completedIcon = if (isPreview) R.drawable.ic_portus_notif_open else R.drawable.ic_portus_notif_done

        val openPendingIntent = buildOpenFilePendingIntent(appContext, localFile)

        val notification = NotificationCompat.Builder(appContext, PortusTransferService.CHANNEL_DONE)
            .setColor(ContextCompat.getColor(appContext, R.color.portus_notification_accent))
            .setSmallIcon(completedIcon)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setAutoCancel(true)
            .setContentIntent(openPendingIntent)
            .build()

        val notifId = PortusTransferService.nextCompletionId()
        completionNotificationIds.put(localFile.absolutePath, notifId)?.let { previousId ->
            runCatching { nm.cancel(previousId) }
        }
        runCatching { nm.notify(notifId, notification) }
    }

    @Synchronized
    override fun onLocalFileOpened(localFilePath: String) {
        val appContext = context.applicationContext
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        completionNotificationIds.remove(localFilePath)?.let { notifId ->
            runCatching { nm.cancel(notifId) }
        }
        if (activeTasks.isEmpty()) {
            runCatching { nm.cancel(PortusTransferService.ONGOING_NOTIFICATION_ID) }
        }
    }

    @Synchronized
    override fun onUploadCompleted(task: TransferTask, remotePath: RemotePath) =
        finish(task) { notifyUploaded(task, remotePath) }

    private fun notifyUploaded(task: TransferTask, remotePath: RemotePath) {
        val appContext = context.applicationContext
        PortusTransferService.ensureChannels(appContext)
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val ff = task.folderFiles
        val title = when {
            task.isFolderUpload -> if (task.origin != null) "Carpeta copiada" else "Carpeta subida"
            else -> if (task.origin != null) "Copia completada" else "Subida completada"
        }
        val label = if (task.isFolderUpload) {
            val count = if (ff != null && ff.done > 0) " (${countEs(ff.done, "archivo", "archivos")})" else ""
            "${remotePath.name}/$count"
        } else {
            remotePath.name
        }
        val notification = NotificationCompat.Builder(appContext, PortusTransferService.CHANNEL_DONE)
            .setColor(ContextCompat.getColor(appContext, R.color.portus_notification_accent))
            .setSmallIcon(R.drawable.ic_portus_notif_done)
            .setContentTitle(title)
            .setContentText("$label → ${task.hostName}:${remotePath.parent().value}")
            .setAutoCancel(true)
            .setContentIntent(PortusTransferService.openAppPendingIntent(appContext))
            .build()
        runCatching { nm.notify(PortusTransferService.nextCompletionId(), notification) }
    }

    @Synchronized
    override fun onTransferFailed(task: TransferTask, error: SftpError) {
        // No toast says that a file could not be opened, so this one is told even with the app open.
        if (task.purpose == TransferPurpose.OPEN_PREVIEW) notifyFailed(task, error) else finish(task) { notifyFailed(task, error) }
    }

    private fun notifyFailed(task: TransferTask, error: SftpError) {
        val appContext = context.applicationContext
        PortusTransferService.ensureChannels(appContext)
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val verb = when (task.purpose) {
            TransferPurpose.UPLOAD -> if (task.origin != null) "No se pudo copiar" else "No se pudo subir"
            TransferPurpose.OPEN_PREVIEW -> "No se pudo abrir"
            TransferPurpose.DOWNLOAD -> "No se pudo descargar"
        }
        val notification = NotificationCompat.Builder(appContext, PortusTransferService.CHANNEL_DONE)
            .setColor(ContextCompat.getColor(appContext, R.color.portus_notification_accent))
            .setSmallIcon(R.drawable.ic_portus_notif_error)
            .setContentTitle("$verb ${task.fileName}")
            .setContentText(reasonOf(task, error))
            .setAutoCancel(true)
            .setContentIntent(PortusTransferService.openAppPendingIntent(appContext))
            .build()

        runCatching { nm.notify(PortusTransferService.nextCompletionId(), notification) }
    }

    private fun reasonOf(task: TransferTask, error: SftpError): String {
        val ff = task.folderFiles
        return if (task.isFolderUpload && ff != null && ff.failed > 0 && ff.done > 0) {
            "${ff.done} de ${ff.found} archivos ${if (task.origin != null) "copiados" else "subidos"} · ${countEs(ff.failed, "falló", "fallaron")}"
        } else {
            failureReason(error)
        }
    }

    private fun skippedText(skipped: Int): String =
        if (skipped > 0) " · ${countEs(skipped, "omitido", "omitidos")} sin acceso" else ""

    private fun buildSummary(activeTasks: List<TransferTask>): PortusTransferService.OngoingSummary {
        val running = activeTasks.filter { it.state is TransferState.Running }
        val waiting = activeTasks.filter { it.state is TransferState.Retrying }
        val measured = activeTasks.filter { it.hasKnownTotal }
        val totalDone = measured.sumOf { it.bytesDone }
        val totalKnown = measured.sumOf { it.bytesTotal }
        val totalSpeed = running.sumOf { (it.state as TransferState.Running).bytesPerSecond }
        val isPreviewOnly = activeTasks.isNotEmpty() && activeTasks.all { it.purpose == TransferPurpose.OPEN_PREVIEW }
        val isUploadOnly = activeTasks.isNotEmpty() && activeTasks.all { it.purpose == TransferPurpose.UPLOAD }
        val isWaitingOnly = activeTasks.isNotEmpty() && running.isEmpty() && waiting.isNotEmpty()

        val pct = if (totalKnown > 0L) ((totalDone * 100L) / totalKnown).toInt().coerceIn(0, 100) else 0
        val indeterminate = totalKnown <= 0L || isWaitingOnly
        val speedPart = if (totalSpeed > 0L) " · ${ByteSizeFormatter.format(totalSpeed)}/s" else ""

        if (activeTasks.size == 1) {
            val single = activeTasks.first()
            val state = single.state
            val verb = when {
                state is TransferState.Preparing -> "Preparando"
                single.purpose == TransferPurpose.OPEN_PREVIEW -> "Abriendo"
                single.origin != null -> "Copiando"
                single.purpose == TransferPurpose.UPLOAD -> "Subiendo"
                else -> "Descargando"
            }
            val ff = single.folderFiles
            if (single.isFolderUpload && ff != null) {
                val content = when {
                    state is TransferState.Retrying -> retryText(state)
                    state is TransferState.Queued -> "En cola…"
                    ff.listed -> {
                        val base = "${ff.done} de ${countEs(ff.found, "archivo", "archivos")}"
                        if (totalKnown > 0L) {
                            "$base · ${ByteSizeFormatter.format(totalDone)} / ${ByteSizeFormatter.format(totalKnown)} ($pct%)$speedPart"
                        } else {
                            base
                        }
                    }
                    ff.found == 0 -> "Buscando archivos…"
                    else -> {
                        val base = "${ff.done} de ${ff.found}+ archivos"
                        if (single.bytesDone > 0L) "$base · ${ByteSizeFormatter.format(single.bytesDone)}$speedPart" else base
                    }
                }
                return PortusTransferService.OngoingSummary(
                    title = "$verb ${single.fileName}/",
                    content = content,
                    progressPercent = pct,
                    indeterminate = indeterminate,
                    activeCount = 1,
                    isPreviewOnly = isPreviewOnly,
                    isUploadOnly = isUploadOnly,
                    isWaitingOnly = isWaitingOnly,
                )
            }
            val content = when {
                state is TransferState.Preparing -> if (state.itemsFound == 0) {
                    "Listando la carpeta…"
                } else {
                    "${countEs(state.itemsFound, "archivo", "archivos")} · ${ByteSizeFormatter.format(state.bytesFound)}"
                }
                state is TransferState.Retrying -> retryText(state)
                state is TransferState.Queued -> "En cola…"
                totalKnown > 0L -> {
                    val base = "${ByteSizeFormatter.format(totalDone)} / ${ByteSizeFormatter.format(totalKnown)} ($pct%)$speedPart"
                    if (single.purpose == TransferPurpose.OPEN_PREVIEW) "$base · caché temporal" else base
                }
                single.purpose == TransferPurpose.OPEN_PREVIEW -> "Preparando caché temporal…"
                else -> "Conectando canal SFTP…"
            }
            return PortusTransferService.OngoingSummary(
                title = "$verb ${single.fileName}",
                content = content,
                progressPercent = pct,
                indeterminate = indeterminate,
                activeCount = 1,
                isPreviewOnly = isPreviewOnly,
                isUploadOnly = isUploadOnly,
                isWaitingOnly = isWaitingOnly,
            )
        }

        val names = activeTasks.take(2).joinToString(", ") { it.fileName }
        val extra = if (activeTasks.size > 2) " +${activeTasks.size - 2}" else ""
        val uploads = activeTasks.count { it.purpose == TransferPurpose.UPLOAD }
        val downloads = activeTasks.size - uploads
        val title = when {
            isWaitingOnly -> "${activeTasks.size} transferencias en espera"
            isPreviewOnly -> "Abriendo ${activeTasks.size} archivos"
            activeTasks.all { it.origin != null } -> "$uploads copias activas"
            uploads == 0 -> "$downloads descargas activas"
            downloads == 0 -> "$uploads subidas activas"
            else -> "${countEs(downloads, "descarga", "descargas")} · ${countEs(uploads, "subida", "subidas")}"
        }
        val progressPart = when {
            isWaitingOnly -> retryText(waiting.first().state as TransferState.Retrying)
            totalKnown > 0L -> "$pct%$speedPart"
            else -> "En curso$speedPart"
        }
        return PortusTransferService.OngoingSummary(
            title = title,
            content = "$names$extra · $progressPart",
            progressPercent = pct,
            indeterminate = indeterminate,
            activeCount = activeTasks.size,
            isPreviewOnly = isPreviewOnly,
            isUploadOnly = isUploadOnly,
            isWaitingOnly = isWaitingOnly,
        )
    }

    private fun retryText(state: TransferState.Retrying): String = when (state.reason) {
        RetryReason.WAITING_FOR_NETWORK -> "Sin red · se reanudará al volver la conexión"
        RetryReason.SERVER_UNREACHABLE -> "Servidor inaccesible · reintento ${state.attempt}/${state.maxAttempts}"
        RetryReason.CONNECTION_LOST -> "Conexión perdida · reintento ${state.attempt}/${state.maxAttempts}"
    }

    private fun buildOpenFilePendingIntent(context: Context, localFile: LocalFileRef): PendingIntent? {
        val uri: Uri = runCatching {
            if (localFile.absolutePath.startsWith("content://")) {
                localFile.absolutePath.toUri()
            } else {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    File(localFile.absolutePath),
                )
            }
        }.getOrNull() ?: return null

        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, localFile.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return PendingIntent.getActivity(
            context,
            PortusTransferService.nextCompletionId(),
            viewIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private companion object {
        const val MIN_UPDATE_GAP_MS = 400L

        /** Safety net, renewed by every update: longer than the 10 minutes a transfer waits for the network. */
        const val WAKE_LOCK_TIMEOUT_MS = 15 * 60_000L
    }
}

/** "1 descarga" / "2 descargas" for notification texts (this adapter has no presentation dependency). */
private fun countEs(count: Int, singular: String, plural: String): String = "$count ${if (count == 1) singular else plural}"
