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
 * Por que o lote parava com o celular bloqueado (run #14, 2026-12-09):
 * o serviço era START_NOT_STICKY e não havia retomada — se o sistema
 * matasse o processo (Doze, economia de bateria, gerenciador agressivo
 * do aparelho), o lote morria junto, em silêncio. Além disso o wake lock
 * só era adquirido como efeito colateral de uma emissão de estado, e o
 * Doze pode adiar essas emissões — o lock podia nunca chegar. Correções:
 * START_STICKY + retomada automática (o lote rodando é persistido; ao
 * reiniciar, a fila é reconstruída do disco e o que já existe na saída
 * é pulado), wake lock adquirido direto no início do lote, tipo
 * specialUse (o dataSync tem limite de 6 h por dia no Android 14+, e um
 * pacote grande passa disso) e pedido de isenção da otimização de
 * bateria na tela (sem ela, aparelhos com gerenciamento agressivo matam
 * o app mesmo com serviço em primeiro plano).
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

        private const val PREFS = "upscaler_prefs"
        private const val KEY_BATCH_RUNNING = "batch_running"
        private const val KEY_BATCH_SCALE = "batch_scale"

        /** Inicia o lote em primeiro plano (chamado pela tela). */
        fun start(context: Context, scale: Int) {
            val intent = Intent(context, BatchService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SCALE, scale)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /**
         * Escala do lote que estava rodando quando o processo morreu
         * (null = nenhum lote interrompido). Usado na retomada automática
         * e no aviso da tela principal.
         */
        fun interruptedBatchScale(context: Context): Int? {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return if (prefs.getBoolean(KEY_BATCH_RUNNING, false)) {
                prefs.getInt(KEY_BATCH_SCALE, 4)
            } else {
                null
            }
        }

        /** Limpa a marca de lote interrompido (retomada manual assumiu). */
        fun clearInterruptedBatchFlag(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_BATCH_RUNNING, false).apply()
        }

        private fun markBatchRunning(context: Context, running: Boolean, scale: Int) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_BATCH_RUNNING, running)
                .putInt(KEY_BATCH_SCALE, scale).apply()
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
                startBatch(scale, startId, resumed = false)
            }
            ACTION_PAUSE -> BatchManager.requestPause()
            ACTION_RESUME -> BatchManager.requestResume()
            ACTION_CANCEL -> BatchManager.requestCancel()
            null -> {
                // O sistema reiniciou o serviço após matar o processo:
                // retoma o lote interrompido (o que já existe na saída
                // é pulado, então nada é refeito).
                val scale = interruptedBatchScale(this)
                if (scale != null) {
                    startBatch(scale, startId, resumed = true)
                } else {
                    stopSelf(startId)
                }
            }
        }
        // START_STICKY: se o sistema matar o serviço, ele é recriado e
        // onStartCommand(null) retoma o lote — antes era NOT_STICKY e
        // o lote morria junto, em silêncio.
        return START_STICKY
    }

    private fun startBatch(scale: Int, startId: Int, resumed: Boolean) {
        // Um lote já está rodando neste processo: não lança outro loop.
        if (BatchManager.state.value.running) return
        startForeground(
            NOTIFICATION_ID,
            buildNotification(
                if (resumed) "Retomando lote interrompido…" else "Preparando lote…",
            ),
        )
        // Adquire o wake lock aqui, direto — não como efeito colateral do
        // coletor de estado: com a tela bloqueada o Doze pode adiar as
        // emissões de estado, e o lock que depende delas pode nunca chegar.
        acquireWakeLock()
        markBatchRunning(this, true, scale)
        notifyJob?.cancel()
        notifyJob = scope.launch {
            BatchManager.state.collect { state -> updateNotification(state) }
        }
        scope.launch {
            try {
                if (resumed) {
                    // Processo recriado: o estado do lote se perdeu — as
                    // pastas já estão lembradas nas configurações; a
                    // varredura síncrona reconstrói a fila a partir do
                    // disco (o que já existe na saída nasce PULADA).
                    BatchManager.restore(applicationContext, restoreFolders = true)
                    BatchManager.rescanSync(applicationContext)
                }
                BatchManager.runBatchLoop(applicationContext, scale)
            } finally {
                markBatchRunning(this@BatchService, false, scale)
            }
            // Mostra o relatório final na notificação por alguns
            // segundos antes de encerrar o serviço.
            updateNotification(BatchManager.state.value)
            notifyJob?.cancel()
            delay(8000)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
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

    /** Adquire o wake lock parcial (sem efeito se já estiver segurado). */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        if (wakeLock == null) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "upscaler:lote",
            ).apply { setReferenceCounted(false) }
        }
        wakeLock?.acquire()
    }

    /**
     * Segura o wake lock parcial só enquanto o lote roda e não está
     * pausado. Chamado a cada mudança de estado (o coletor de
     * [BatchManager.state] dispara em toda transição), então pausa, fim
     * e cancelamento liberam sozinhos; [onDestroy] libera por segurança.
     * A aquisição inicial é feita direto em [startBatch].
     */
    private fun updateWakeLock(running: Boolean, paused: Boolean) {
        if (running && !paused) {
            acquireWakeLock()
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
