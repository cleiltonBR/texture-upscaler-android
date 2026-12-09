package br.dev.cleilton.upscaler.domain

import android.net.Uri

/** Estado de um arquivo dentro de um lote por pasta. */
enum class BatchStatus {
    PENDENTE,
    PROCESSANDO,
    CONCLUIDA,
    PULADA,
    FALHOU,
}

/**
 * Um PNG da pasta de entrada, com seu caminho relativo (subpastas).
 * A saída usa o mesmo nome e o mesmo caminho relativo na pasta de saída.
 */
data class BatchItem(
    val inputUri: Uri,
    /** Caminho relativo dentro da pasta de entrada, ex: "mapas/chao_pedra.png". */
    val relativePath: String,
    val name: String,
    val width: Int,
    val height: Int,
    val status: BatchStatus = BatchStatus.PENDENTE,
    val timeMs: Long? = null,
    /** Motivo da falha ou da pulo (ex: "já existe na saída"). */
    val error: String? = null,
    val outputWidth: Int? = null,
    val outputHeight: Int? = null,
)
