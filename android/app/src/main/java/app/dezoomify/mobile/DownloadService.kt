package app.dezoomify.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

/**
 * Foreground service so a download keeps going when the user leaves the app.
 * Pipeline per link: CLI downloads + compresses into the private cache,
 * then the finished file is copied into the folder the user picked.
 */
class DownloadService : Service() {
    private val queue = LinkedBlockingQueue<String>()
    private var worker: Thread? = null
    private var runner: CliRunner? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Downloads em andamento", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "Downloads concluídos", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (worker?.isAlive != true) startInForeground("Preparando…", -1)
        when (intent?.action) {
            ACTION_CANCEL -> {
                queue.clear()
                runner?.cancel()
                DownloadBus.update { it.copy(queued = 0) }
            }
            else -> intent?.getStringExtra(EXTRA_URL)?.let { url ->
                if (url !in queue && url != DownloadBus.state.url) {
                    queue.add(url)
                    DownloadBus.update { it.copy(queued = queue.size) }
                }
            }
        }
        if (worker?.isAlive != true) {
            worker = Thread(::drainQueue, "dezoomify-worker").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun drainQueue() {
        val power = getSystemService(PowerManager::class.java)
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dezoomify:download").apply {
            acquire(6 * 60 * 60 * 1000L)
        }
        try {
            while (true) {
                val url = queue.poll() ?: break
                runJob(url)
            }
        } finally {
            wakeLock?.takeIf { it.isHeld }?.release()
            DownloadBus.update { it.copy(phase = Phase.IDLE, url = null, percent = -1, message = "", queued = 0) }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun runJob(url: String) {
        val prefs = Prefs(this)
        val quality = prefs.quality
        val tree = prefs.treeUri
        DownloadBus.update {
            it.copy(phase = Phase.RUNNING, url = url, message = "Procurando a imagem…", percent = -1, queued = queue.size)
        }
        startInForeground("Procurando a imagem…", -1)

        val destination = tree?.let { Storage.targetDir(this, it) }
        if (destination == null) {
            return finish(url, null, "Escolha uma pasta de destino (a permissão da pasta anterior foi perdida).")
        }

        val jobDir = File(CliEnvironment.jobsDir(this), System.currentTimeMillis().toString()).apply { mkdirs() }
        val name = outputName(url, quality)
        val staged = File(jobDir, name)
        val tiles = File(CliEnvironment.tilesDir(this), sha1(url))
        val cli = CliRunner(this).also { runner = it }
        try {
            val result = cli.run(url, staged, tiles, quality, prefs.resolution) { progress ->
                DownloadBus.update { it.copy(message = progress.message, percent = progress.percent) }
                startInForeground(progress.message, progress.percent)
            }
            when (result) {
                is CliResult.Cancelled -> finish(url, null, "Cancelado")
                is CliResult.Failure -> finish(url, null, result.message)
                is CliResult.Success -> {
                    val size = staged.length()
                    DownloadBus.update { it.copy(phase = Phase.COPYING, message = "Salvando na pasta…", percent = 0) }
                    val saved = Storage.importFile(this, staged, destination, name, quality.mime) { copied, total ->
                        val percent = if (total > 0) (copied * 100 / total).toInt() else -1
                        DownloadBus.update { it.copy(percent = percent) }
                        startInForeground("Salvando na pasta…", percent)
                    }
                    tiles.deleteRecursively()
                    finish(url, "$saved · ${formatSize(size)}", null)
                }
            }
        } catch (error: Throwable) {
            finish(url, null, error.message ?: error.javaClass.simpleName)
        } finally {
            runner = null
            jobDir.deleteRecursively()
        }
    }

    /** Records the outcome in the UI history and posts a result notification. */
    private fun finish(url: String, success: String?, error: String?) {
        val host = Uri.parse(url).host ?: url
        val line = if (success != null) "✔ $success" else "✘ $host — $error"
        DownloadBus.update {
            it.copy(history = (listOf(line) + it.history).take(15), finished = it.finished + 1)
        }
        if (error == "Cancelado") return
        val manager = getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (success != null) "Imagem salva" else "Download falhou")
            .setContentText(success ?: "$host — $error")
            .setStyle(Notification.BigTextStyle().bigText(success ?: "$host — $error"))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(System.currentTimeMillis().toInt(), notification)
    }

    private var lastNotified = 0L

    private fun startInForeground(text: String, percent: Int) {
        val now = System.currentTimeMillis()
        // Notification updates are rate limited by Android; one per second is plenty.
        if (now - lastNotified < 1000 && lastNotified != 0L) return
        lastNotified = now
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Dezoomify")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .addAction(Notification.Action.Builder(null, "Cancelar", cancel).build())
            .build()
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val EXTRA_URL = "url"
        const val ACTION_CANCEL = "app.dezoomify.mobile.CANCEL"
        private const val CHANNEL_PROGRESS = "progress"
        private const val CHANNEL_RESULT = "result"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context, url: String) {
            context.startForegroundService(Intent(context, DownloadService::class.java).putExtra(EXTRA_URL, url))
        }

        fun cancel(context: Context) {
            context.startService(Intent(context, DownloadService::class.java).setAction(ACTION_CANCEL))
        }

        private fun outputName(url: String, quality: Quality): String {
            val host = (Uri.parse(url).host ?: "imagem").removePrefix("www.").replace(Regex("[^A-Za-z0-9.-]"), "_")
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            return "${host}_$stamp.${quality.extension}"
        }

        private fun sha1(text: String): String =
            MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun formatSize(bytes: Long): String = when {
            bytes >= 1L shl 30 -> "%.2f GB".format(bytes / (1L shl 30).toDouble())
            bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
            else -> "%d KB".format(bytes / 1024)
        }
    }
}
