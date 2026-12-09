package br.dev.cleilton.upscaler.batch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import br.dev.cleilton.upscaler.domain.BatchStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Serviço em primeiro plano do lote (Fase 1, seção 04 do projeto).
 *
 * O loop do lote roda aqui, não na Activity: dá para apagar a tela,
 * trocar de app e o lote continua, com o progresso espelhado na
 * notificação (pausar / retomar / cancelar por lá também). A UI observa
 * o mesmo [BatchManager.state], então o app segue usável durante o lote.
 *
 * Se o Android matar o processo, o lote para — mas a política de pular o
 * que já existe faz o "Ampliar todas" seguinte retomar de onde parou.
 *
 * Wake lock parcial: o serviço em primeiro plano sozinho não impede a
 * CPU de dormir com a tela apagada (Doze). Enquanto o lote roda e não
 * está pausado, o serviço segura um wake lock parcial e o libera no fim,
 * na pausa, no cancelamento e ao ser destruído.
 */
class BatchService : Service() {

    companion object {
        const val ACTION_START = "br.dev.cleilton.upscaler.batch.START"
        const val ACTION_PAUSE = "br.dev.cleilton.upscaler.batch.PAUSE"
        const val ACTION_RESUME = "br.dev.cleilton.upscaler.batch.RESUME"
        const val ACTION_CANCEL = "br.dev.cleilton.upscaler.batch.CANCEL"
        const val EXTRA_SCALE = "scale"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "lote_upscale"

        /** Inicia o lote em primeiro plano (chamado pela tela). */
        fun start(context: Context, scale: Int) {
            val intent = Intent(context, BatchService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SCALE, scale)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var notifyJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Lote de texturas",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Progresso do lote de ampliação de texturas"
        }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val scale = intent.getIntExtra(EXTRA_SCALE, 4)
                startForeground(NOTIFICATION_ID, buildNotification("Preparando lote…"))
                notifyJob?.cancel()
                notifyJob = scope.launch {
                    BatchManager.state.collect { state -> updateNotification(state) }
                }
                scope.launch {
                    BatchManager.runBatchLoop(applicationContext, scale)
                    // Mostra o relatório final na notificação por alguns
                    // segundos antes de encerrar o serviço.
                    updateNotification(BatchManager.state.value)
                    notifyJob?.cancel()
                    delay(8000)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
            }
            ACTION_PAUSE -> BatchManager.requestPause()
            ACTION_RESUME -> BatchManager.requestResume()
            ACTION_CANCEL -> BatchManager.requestCancel()
        }
        return START_NOT_STICKY
    }

    private fun updateNotification(state: BatchState) {
        updateWakeLock(state.running, state.paused)
        val text = when {
            state.running && state.paused -> "Lote pausado — ${progressText(state)}"
            state.running -> "Ampliando ${progressText(state)}"
            state.report != null -> state.report.lines().firstOrNull() ?: "Lote concluído."
            else -> state.statusMessage
        }
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text, state))
    }

    /**
     * Segura o wake lock parcial só enquanto o lote roda e não está
     * pausado. Chamado a cada mudança de estado (o coletor de
     * [BatchManager.state] dispara em toda transição), então pausa, fim
     * e cancelamento liberam sozinhos; [onDestroy] libera por segurança.
     */
    private fun updateWakeLock(running: Boolean, paused: Boolean) {
        if (running && !paused) {
            if (wakeLock?.isHeld != true) {
                if (wakeLock == null) {
                    val pm = getSystemService(POWER_SERVICE) as PowerManager
                    wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "upscaler:lote",
                    ).apply { setReferenceCounted(false) }
                }
                wakeLock?.acquire()
            }
        } else {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    private fun progressText(state: BatchState): String {
        val total = state.items.size
        val done = state.items.count {
            it.status == BatchStatus.CONCLUIDA ||
                it.status == BatchStatus.PULADA ||
                it.status == BatchStatus.FALHOU
        }
        val current = if (state.currentIndex in state.items.indices) {
            " — ${state.items[state.currentIndex].name}"
        } else {
            ""
        }
        return "$done de $total$current"
    }

    private fun buildNotification(text: String, state: BatchState? = null): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Upscaler — lote de texturas")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_upload)
            .setOngoing(state?.running == true)
            .setOnlyAlertOnce(true)
        if (state?.running == true) {
            if (state.paused) {
                builder.addAction(0, "Retomar", servicePendingIntent(ACTION_RESUME))
            } else {
                builder.addAction(0, "Pausar", servicePendingIntent(ACTION_PAUSE))
            }
            builder.addAction(0, "Cancelar", servicePendingIntent(ACTION_CANCEL))
        }
        return builder.build()
    }

    private fun servicePendingIntent(action: String): PendingIntent {
        val intent = Intent(this, BatchService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
        notifyJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
