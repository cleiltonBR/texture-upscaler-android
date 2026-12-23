package br.dev.cleilton.upscaler.domain

import android.net.Uri
import br.dev.cleilton.upscaler.engine.OutputFormat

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
 * relativo (subpastas). A saída usa o mesmo nome base e o mesmo
 * caminho relativo na pasta de saída, com a extensão do formato de
 * saída escolhido (PNG ou DDS — ver OutputFormat).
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
    /**
     * Textura prioritária (marcada pelo usuário na lista): as mais
     * visíveis no jogo (chão, arma, personagem) recebem tratamento
     * máximo opcional; as demais vão no modelo normal do lote.
     */
    val priority: Boolean = false,
) {
    /** Caminho da saída no formato escolhido: mesmo nome base. */
    fun outputRelativePathFor(format: OutputFormat): String =
        relativePath.substringBeforeLast('.', relativePath) +
            "." + format.extension

    /** Caminho da saída em PNG (padrão). */
    val outputRelativePath: String
        get() = outputRelativePathFor(OutputFormat.PNG)
}
