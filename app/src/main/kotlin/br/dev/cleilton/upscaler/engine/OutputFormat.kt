package br.dev.cleilton.upscaler.engine

/**
 * Formato do arquivo de saída do upscale (lote e textura única).
 *
 * PNG é o padrão (sem perda). DDS mantém a textura no formato que os
 * jogos e emuladores usam: DXT5 (BC3) com alfa, DXT1 (BC1) sem alfa
 * e sem compressão (BGRA, arquivo grande). Os DDS saem com a cadeia
 * completa de mipmaps, como uma textura de jogo de verdade.
 */
enum class OutputFormat(
    val id: String,
    val label: String,
    val extension: String,
    val mimeType: String,
    val description: String,
) {
    PNG(
        id = "png",
        label = "PNG",
        extension = "png",
        mimeType = "image/png",
        description = "PNG: sem perda de qualidade, arquivo maior. " +
            "É o formato das texturas personalizadas dos emuladores.",
    ),
    DDS_DXT5(
        id = "dds_dxt5",
        label = "DDS (DXT5)",
        extension = "dds",
        mimeType = "application/octet-stream",
        description = "DDS DXT5: comprimido com alfa e mipmaps, " +
            "arquivo bem menor. Formato clássico de textura de jogo.",
    ),
    DDS_DXT1(
        id = "dds_dxt1",
        label = "DDS (DXT1)",
        extension = "dds",
        mimeType = "application/octet-stream",
        description = "DDS DXT1: comprimido sem alfa (textura opaca) " +
            "e com mipmaps. O menor arquivo de todos.",
    ),
    DDS_RAW(
        id = "dds_raw",
        label = "DDS (sem compressão)",
        extension = "dds",
        mimeType = "application/octet-stream",
        description = "DDS sem compressão (BGRA) com mipmaps: " +
            "qualidade total dentro do DDS, arquivo grande.",
    ),
    ;

    val isDds: Boolean get() = this != PNG

    companion object {
        fun byId(id: String?): OutputFormat =
            entries.firstOrNull { it.id == id } ?: PNG
    }
}
