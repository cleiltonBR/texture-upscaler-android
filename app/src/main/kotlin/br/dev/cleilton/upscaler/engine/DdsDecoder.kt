package br.dev.cleilton.upscaler.engine

import android.graphics.Bitmap

/**
 * Decodificador DDS em Kotlin puro (sem biblioteca externa).
 *
 * O Android não abre DDS de fábrica (a galeria só conhece PNG, JPG e
 * WebP) e quase não existe visualizador de DDS para celular. Mas
 * decodificar é só matemática: ler o cabeçalho e descomprimir os
 * blocos. Formatos suportados, que são os das texturas de jogo
 * (inclusive Xbox clássico): DXT1 (BC1), DXT3 (BC2), DXT5 (BC3),
 * ATI1 (BC4), ATI2 (BC5), sem compressão (16, 24 e 32 bits, pelas
 * máscaras de canal) e o cabeçalho estendido DX10 com BC1 a BC5 e
 * RGBA8. BC7 ainda não: retorna erro claro em vez de imagem errada.
 *
 * Só o maior nível de mipmap é decodificado (é a textura cheia; os
 * menores são cópias reduzidas para longe).
 */
object DdsDecoder {

    /** Resultado da decodificação: imagem pronta e o formato lido. */
    data class DdsImage(
        val bitmap: Bitmap,
        val width: Int,
        val height: Int,
        /** Ex: "DXT5", "DXT1", "RGBA sem compressão". */
        val formatLabel: String,
    )

    /** Último erro detalhado (mostrado na tela quando a leitura falha). */
    var lastError: String = ""
        private set

    private class Header(
        val width: Int,
        val height: Int,
        val formatLabel: String,
        val dataOffset: Int,
        val blockBytes: Int, // 0 = sem compressão
        val bitCount: Int,
        val rMask: Int,
        val gMask: Int,
        val bMask: Int,
        val aMask: Int,
    )

    /** true se os bytes começam com a assinatura DDS. */
    fun isDds(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 'D'.code.toByte() &&
            bytes[1] == 'D'.code.toByte() && bytes[2] == 'S'.code.toByte() &&
            bytes[3] == ' '.code.toByte()

    /** Dimensões e formato só pelo cabeçalho (sem decodificar pixels). */
    fun probe(bytes: ByteArray): Triple<Int, Int, String>? {
        val h = parseHeader(bytes) ?: return null
        return Triple(h.width, h.height, h.formatLabel)
    }

    /** Decodifica o DDS inteiro. Retorna null e preenche [lastError] se falhar. */
    fun decode(bytes: ByteArray): DdsImage? {
        val h = parseHeader(bytes) ?: return null
        val pixels = IntArray(h.width * h.height)
        val ok = if (h.blockBytes > 0) {
            decodeBlocks(bytes, h, pixels)
        } else {
            decodeUncompressed(bytes, h, pixels)
        }
        if (!ok) return null
        val bmp = Bitmap.createBitmap(h.width, h.height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, h.width, 0, 0, h.width, h.height)
        lastError = ""
        return DdsImage(bmp, h.width, h.height, h.formatLabel)
    }

    // ------------------------------------------------------------------
    // Cabeçalho
    // ------------------------------------------------------------------

    private fun u32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun fourCc(b: ByteArray, off: Int): String =
        String(b, off, 4, Charsets.US_ASCII)

    private fun parseHeader(bytes: ByteArray): Header? {
        if (!isDds(bytes) || bytes.size < 128) {
            lastError = "não é um arquivo DDS válido"
            return null
        }
        val height = u32(bytes, 12)
        val width = u32(bytes, 16)
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
            lastError = "dimensões DDS inválidas: ${width}x$height"
            return null
        }
        val pfFlags = u32(bytes, 80)
        val cc = fourCc(bytes, 84)
        val bitCount = u32(bytes, 88)
        val rMask = u32(bytes, 92)
        val gMask = u32(bytes, 96)
        val bMask = u32(bytes, 100)
        val aMask = u32(bytes, 104)
        // DDPF_FOURCC = 0x4
        if (pfFlags and 0x4 != 0) {
            return when (cc) {
                "DXT1" -> Header(width, height, "DXT1", 128, 8, 0, 0, 0, 0, 0)
                "DXT2", "DXT3" -> Header(width, height, "DXT3", 128, 16, 0, 0, 0, 0, 0)
                "DXT4", "DXT5" -> Header(width, height, "DXT5", 128, 16, 0, 0, 0, 0, 0)
                "ATI1", "BC4U", "BC4S" ->
                    Header(width, height, "ATI1 (BC4)", 128, 8, 0, 0, 0, 0, 0)
                "ATI2", "BC5U", "BC5S" ->
                    Header(width, height, "ATI2 (BC5)", 128, 16, 0, 0, 0, 0, 0)
                "DX10" -> parseDx10(bytes, width, height)
                else -> {
                    lastError = "formato DDS não suportado: $cc"
                    null
                }
            }
        }
        if (bitCount == 16 || bitCount == 24 || bitCount == 32) {
            return Header(
                width, height, "sem compressão ${bitCount} bits",
                128, 0, bitCount, rMask, gMask, bMask, aMask,
            )
        }
        lastError = "formato DDS não suportado (bits=$bitCount)"
        return null
    }

    private fun parseDx10(bytes: ByteArray, width: Int, height: Int): Header? {
        if (bytes.size < 148) {
            lastError = "cabeçalho DX10 incompleto"
            return null
        }
        return when (val dxgi = u32(bytes, 128)) {
            71, 72 -> Header(width, height, "BC1 (DX10)", 148, 8, 0, 0, 0, 0, 0)
            74, 75 -> Header(width, height, "BC2 (DX10)", 148, 16, 0, 0, 0, 0, 0)
            77, 78 -> Header(width, height, "BC3 (DX10)", 148, 16, 0, 0, 0, 0, 0)
            80, 81 -> Header(width, height, "BC4 (DX10)", 148, 8, 0, 0, 0, 0, 0)
            83, 84 -> Header(width, height, "BC5 (DX10)", 148, 16, 0, 0, 0, 0, 0)
            28, 29 -> Header(
                width, height, "RGBA8 (DX10)", 148, 0, 32,
                0x000000FF, 0x0000FF00, 0x00FF0000, 0xFF000000.toInt(),
            )
            87, 91 -> Header(
                width, height, "BGRA8 (DX10)", 148, 0, 32,
                0x00FF0000, 0x0000FF00, 0x000000FF, 0xFF000000.toInt(),
            )
            98, 99 -> {
                lastError = "DDS BC7 ainda não é suportado"
                null
            }
            else -> {
                lastError = "formato DX10 não suportado (DXGI $dxgi)"
                null
            }
        }
    }

    // ------------------------------------------------------------------
    // Blocos comprimidos (BC1 a BC5)
    // ------------------------------------------------------------------

    private fun expand565(c: Int): IntArray {
        val r5 = (c shr 11) and 0x1F
        val g6 = (c shr 5) and 0x3F
        val b5 = c and 0x1F
        return intArrayOf(
            (r5 shl 3) or (r5 shr 2),
            (g6 shl 2) or (g6 shr 4),
            (b5 shl 3) or (b5 shr 2),
        )
    }

    /** Tabela de 4 cores de um bloco BC1. Se [threeColor], o índice 3 é transparente. */
    private fun bc1Colors(bytes: ByteArray, off: Int, threeColor: Boolean): IntArray {
        val c0 = (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)
        val c1 = (bytes[off + 2].toInt() and 0xFF) or ((bytes[off + 3].toInt() and 0xFF) shl 8)
        val a = expand565(c0)
        val b = expand565(c1)
        val colors = IntArray(4)
        colors[0] = argb(255, a[0], a[1], a[2])
        colors[1] = argb(255, b[0], b[1], b[2])
        if (threeColor) {
            colors[2] = argb(
                255,
                (a[0] + b[0]) / 2, (a[1] + b[1]) / 2, (a[2] + b[2]) / 2,
            )
            colors[3] = 0 // transparente
        } else {
            colors[2] = argb(
                255,
                (2 * a[0] + b[0]) / 3, (2 * a[1] + b[1]) / 3, (2 * a[2] + b[2]) / 3,
            )
            colors[3] = argb(
                255,
                (a[0] + 2 * b[0]) / 3, (a[1] + 2 * b[1]) / 3, (a[2] + 2 * b[2]) / 3,
            )
        }
        return colors
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    /** Tabela de 8 valores de um bloco de alfa BC3/BC4. */
    private fun alphaTable(a0: Int, a1: Int): IntArray {
        val t = IntArray(8)
        t[0] = a0
        t[1] = a1
        if (a0 > a1) {
            for (i in 1..6) t[1 + i] = ((7 - i) * a0 + i * a1) / 7
        } else {
            for (i in 1..4) t[1 + i] = ((5 - i) * a0 + i * a1) / 5
            t[6] = 0
            t[7] = 255
        }
        return t
    }

    /** Índices de 3 bits dos 16 pixels de um bloco de alfa (6 bytes). */
    private fun alphaIndices(bytes: ByteArray, off: Int): IntArray {
        var bits = 0L
        for (i in 0 until 6) {
            bits = bits or ((bytes[off + i].toLong() and 0xFF) shl (8 * i))
        }
        return IntArray(16) { i -> ((bits shr (3 * i)) and 0x7).toInt() }
    }

    private fun decodeBlocks(bytes: ByteArray, h: Header, pixels: IntArray): Boolean {
        val blocksX = (h.width + 3) / 4
        val blocksY = (h.height + 3) / 4
        val needed = h.dataOffset + blocksX * blocksY * h.blockBytes
        if (bytes.size < needed) {
            lastError = "arquivo DDS truncado (${bytes.size} de $needed bytes)"
            return false
        }
        val isBc1 = h.blockBytes == 8 && h.formatLabel.startsWith("DXT1") ||
            h.formatLabel.startsWith("BC1")
        val isBc4 = h.formatLabel.contains("BC4")
        val isBc5 = h.formatLabel.contains("BC5")
        val isBc2 = h.formatLabel.startsWith("DXT3") || h.formatLabel.startsWith("BC2")
        var off = h.dataOffset
        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                when {
                    isBc4 -> decodeBc4Block(bytes, off, h, pixels, bx, by)
                    isBc5 -> decodeBc5Block(bytes, off, h, pixels, bx, by)
                    isBc2 -> decodeBc2Block(bytes, off, h, pixels, bx, by)
                    isBc1 -> decodeBc1Block(bytes, off, h, pixels, bx, by)
                    else -> decodeBc3Block(bytes, off, h, pixels, bx, by)
                }
                off += h.blockBytes
            }
        }
        return true
    }

    private fun put(
        h: Header, pixels: IntArray, bx: Int, by: Int,
        px: Int, py: Int, color: Int,
    ) {
        val x = bx * 4 + px
        val y = by * 4 + py
        if (x < h.width && y < h.height) pixels[y * h.width + x] = color
    }

    private fun decodeBc1Block(
        bytes: ByteArray, off: Int, h: Header, pixels: IntArray, bx: Int, by: Int,
    ) {
        val c0 = (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)
        val c1 = (bytes[off + 2].toInt() and 0xFF) or ((bytes[off + 3].toInt() and 0xFF) shl 8)
        val colors = bc1Colors(bytes, off, threeColor = c0 <= c1)
        val idx = u32(bytes, off + 4)
        for (i in 0 until 16) {
            val sel = (idx shr (2 * i)) and 0x3
            put(h, pixels, bx, by, i % 4, i / 4, colors[sel])
        }
    }

    private fun decodeBc2Block(
        bytes: ByteArray, off: Int, h: Header, pixels: IntArray, bx: Int, by: Int,
    ) {
        // Alfa explícito de 4 bits por pixel, depois o bloco de cor BC1.
        val colors = bc1Colors(bytes, off + 8, threeColor = false)
        val idx = u32(bytes, off + 12)
        for (i in 0 until 16) {
            val byte = bytes[off + i / 2].toInt() and 0xFF
            val a4 = if (i % 2 == 0) byte and 0xF else (byte shr 4) and 0xF
            val alpha = (a4 shl 4) or a4
            val sel = (idx shr (2 * i)) and 0x3
            put(
                h, pixels, bx, by, i % 4, i / 4,
                (alpha shl 24) or (colors[sel] and 0x00FFFFFF),
            )
        }
    }

    private fun decodeBc3Block(
        bytes: ByteArray, off: Int, h: Header, pixels: IntArray, bx: Int, by: Int,
    ) {
        val table = alphaTable(
            bytes[off].toInt() and 0xFF,
            bytes[off + 1].toInt() and 0xFF,
        )
        val aIdx = alphaIndices(bytes, off + 2)
        val colors = bc1Colors(bytes, off + 8, threeColor = false)
        val idx = u32(bytes, off + 12)
        for (i in 0 until 16) {
            val alpha = table[aIdx[i]]
            val sel = (idx shr (2 * i)) and 0x3
            put(
                h, pixels, bx, by, i % 4, i / 4,
                (alpha shl 24) or (colors[sel] and 0x00FFFFFF),
            )
        }
    }

    private fun decodeBc4Block(
        bytes: ByteArray, off: Int, h: Header, pixels: IntArray, bx: Int, by: Int,
    ) {
        val table = alphaTable(
            bytes[off].toInt() and 0xFF,
            bytes[off + 1].toInt() and 0xFF,
        )
        val aIdx = alphaIndices(bytes, off + 2)
        for (i in 0 until 16) {
            val v = table[aIdx[i]]
            put(h, pixels, bx, by, i % 4, i / 4, argb(255, v, v, v))
        }
    }

    private fun decodeBc5Block(
        bytes: ByteArray, off: Int, h: Header, pixels: IntArray, bx: Int, by: Int,
    ) {
        val tableR = alphaTable(
            bytes[off].toInt() and 0xFF,
            bytes[off + 1].toInt() and 0xFF,
        )
        val idxR = alphaIndices(bytes, off + 2)
        val tableG = alphaTable(
            bytes[off + 8].toInt() and 0xFF,
            bytes[off + 9].toInt() and 0xFF,
        )
        val idxG = alphaIndices(bytes, off + 10)
        for (i in 0 until 16) {
            put(
                h, pixels, bx, by, i % 4, i / 4,
                argb(255, tableR[idxR[i]], tableG[idxG[i]], 0),
            )
        }
    }

    // ------------------------------------------------------------------
    // Sem compressão (máscaras de canal)
    // ------------------------------------------------------------------

    private fun channel(value: Int, mask: Int): Int {
        if (mask == 0) return 255
        val shift = Integer.numberOfTrailingZeros(mask)
        val bits = Integer.bitCount(mask)
        val raw = (value and mask) ushr shift
        val max = (1 shl bits) - 1
        return if (max == 0) 255 else raw * 255 / max
    }

    private fun decodeUncompressed(
        bytes: ByteArray, h: Header, pixels: IntArray,
    ): Boolean {
        val bytesPerPixel = h.bitCount / 8
        val needed = h.dataOffset + h.width * h.height * bytesPerPixel
        if (bytes.size < needed) {
            lastError = "arquivo DDS truncado (${bytes.size} de $needed bytes)"
            return false
        }
        var off = h.dataOffset
        for (i in pixels.indices) {
            var value = 0
            for (k in 0 until bytesPerPixel) {
                value = value or ((bytes[off + k].toInt() and 0xFF) shl (8 * k))
            }
            off += bytesPerPixel
            pixels[i] = argb(
                channel(value, h.aMask),
                channel(value, h.rMask),
                channel(value, h.gMask),
                channel(value, h.bMask),
            )
        }
        return true
    }
}
