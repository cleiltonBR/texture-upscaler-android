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
 * Uma textura da pasta de entrada (PNG ou DDS), com seu caminho
 * relativo (subpastas). A saída usa o mesmo nome e o mesmo caminho
 * relativo na pasta de saída; entrada DDS sai como PNG com o mesmo
 * nome base (o PNG ampliado é o formato das texturas personalizadas
 * e não perde qualidade recomprimindo para DXT).
 */
data class BatchItem(
    val inputUri: Uri,
    /** Caminho relativo dentro da pasta de entrada, ex: "mapas/chao_pedra.png". */
    val relativePath: String,
    val name: String,
    val width: Int,
    val height: Int,
    /** true quando a entrada é DDS (decodificada pelo DdsDecoder). */
    val isDds: Boolean = false,
    /** Formato lido do cabeçalho DDS, ex: "DXT5". Null para PNG. */
    val formatLabel: String? = null,
    val status: BatchStatus = BatchStatus.PENDENTE,
    val timeMs: Long? = null,
    /** Motivo da falha ou da pulo (ex: "já existe na saída"). */
    val error: String? = null,
    val outputWidth: Int? = null,
    val outputHeight: Int? = null,
) {
    /** Caminho da saída: mesmo nome; DDS vira PNG. */
    val outputRelativePath: String
        get() = if (isDds) {
            relativePath.substringBeforeLast('.', relativePath) + ".png"
        } else {
            relativePath
        }
}
