package br.dev.cleilton.upscaler.engine

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Codificador DDS (DXT1/BC1, DXT5/BC3 e BGRA sem compressão), com a
 * cadeia completa de mipmaps — o inverso do [DdsDecoder].
 *
 * É o que permite ampliar uma textura e manter a saída em DDS, no
 * formato que o jogo/emulador espera, em vez de converter tudo para
 * PNG. A compressão DXT é com perda (blocos 4x4, extremos RGB565 com
 * margem de 1/16): erro típico de poucos níveis por canal em textura
 * suave. O sem-compressão é exato.
 *
 * Os mipmaps são gerados por média 2x2 com peso do alfa (a cor de
 * pixel transparente não vaza para o vizinho).
 */
object DdsEncoder {

    /** Codifica [bitmap] como DDS no [format] (PNG não é aceito aqui). */
    fun encode(bitmap: Bitmap, format: OutputFormat): ByteArray {
        require(format.isDds) { "DdsEncoder só codifica DDS" }
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        // Cadeia de mipmaps até 1x1.
        val levels = ArrayList<Triple<IntArray, Int, Int>>()
        levels.add(Triple(pixels, w, h))
        while (levels.last().second > 1 || levels.last().third > 1) {
            val (p, lw, lh) = levels.last()
            levels.add(mipDown(p, lw, lh))
        }

        val body = ByteArrayOutputStream()
        var topSize = 0
        for ((index, level) in levels.withIndex()) {
            val encoded = encodeLevel(level.first, level.second, level.third, format)
            if (index == 0) topSize = encoded.size
            body.write(encoded)
        }

        val out = ByteArrayOutputStream()
        out.write(header(w, h, format, levels.size, topSize))
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun header(
        w: Int,
        h: Int,
        format: OutputFormat,
        mipCount: Int,
        topSize: Int,
    ): ByteArray {
        val raw = format == OutputFormat.DDS_RAW
        // CAPS | HEIGHT | WIDTH | PIXELFORMAT | MIPMAPCOUNT
        var flags = 0x1 or 0x2 or 0x4 or 0x1000 or 0x20000
        flags = flags or if (raw) 0x8 else 0x80000 // PITCH | LINEARSIZE
        val pitchOrLinear = if (raw) w * 4 else topSize

        val out = ByteArrayOutputStream(128)
        fun u32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        out.write("DDS ".toByteArray(Charsets.US_ASCII))
        u32(124) // tamanho do cabeçalho
        u32(flags)
        u32(h)
        u32(w)
        u32(pitchOrLinear)
        u32(0) // profundidade
        u32(mipCount)
        repeat(11) { u32(0) } // reservado
        u32(32) // tamanho do pixel format
        if (raw) {
            u32(0x41) // RGB | ALPHAPIXELS
            u32(0) // fourcc
            u32(32) // bits por pixel
            u32(0x00FF0000.toInt()) // máscara R
            u32(0x0000FF00) // máscara G
            u32(0x000000FF) // máscara B
            u32(0xFF000000.toInt()) // máscara A
        } else {
            u32(0x4) // FOURCC
            val fourCc = if (format == OutputFormat.DDS_DXT5) "DXT5" else "DXT1"
            out.write(fourCc.toByteArray(Charsets.US_ASCII))
            u32(0) // bits por pixel
            repeat(4) { u32(0) } // máscaras
        }
        u32(0x1000 or 0x400000 or 0x8) // TEXTURE | MIPMAP | COMPLEX
        repeat(4) { u32(0) } // caps2/3/4 + reservado
        val bytes = out.toByteArray()
        check(bytes.size == 128) { "cabeçalho DDS com ${bytes.size} bytes" }
        return bytes
    }

    private fun mipDown(
        pixels: IntArray,
        w: Int,
        h: Int,
    ): Triple<IntArray, Int, Int> {
        val nw = maxOf(1, w / 2)
        val nh = maxOf(1, h / 2)
        val out = IntArray(nw * nh)
        for (y in 0 until nh) {
            for (x in 0 until nw) {
                var rSum = 0L
                var gSum = 0L
                var bSum = 0L
                var aSum = 0
                var wSum = 0L
                for (dy in 0..1) {
                    for (dx in 0..1) {
                        val sx = minOf(x * 2 + dx, w - 1)
                        val sy = minOf(y * 2 + dy, h - 1)
                        val c = pixels[sy * w + sx]
                        val a = (c ushr 24) and 0xFF
                        rSum += ((c ushr 16) and 0xFF).toLong() * a
                        gSum += ((c ushr 8) and 0xFF).toLong() * a
                        bSum += (c and 0xFF).toLong() * a
                        aSum += a
                        wSum += a
                    }
                }
                out[y * nw + x] = if (wSum > 0) {
                    val a = aSum / 4
                    (a shl 24) or
                        ((rSum / wSum).toInt() shl 16) or
                        ((gSum / wSum).toInt() shl 8) or
                        (bSum / wSum).toInt()
                } else {
                    0
                }
            }
        }
        return Triple(out, nw, nh)
    }

    private fun encodeLevel(
        pixels: IntArray,
        w: Int,
        h: Int,
        format: OutputFormat,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (format == OutputFormat.DDS_RAW) {
            for (c in pixels) {
                out.write(c and 0xFF) // B
                out.write((c ushr 8) and 0xFF) // G
                out.write((c ushr 16) and 0xFF) // R
                out.write((c ushr 24) and 0xFF) // A
            }
            return out.toByteArray()
        }
        val bw = (w + 3) / 4
        val bh = (h + 3) / 4
        val block = IntArray(16)
        for (by in 0 until bh) {
            for (bx in 0 until bw) {
                for (dy in 0..3) {
                    for (dx in 0..3) {
                        val x = minOf(bx * 4 + dx, w - 1)
                        val y = minOf(by * 4 + dy, h - 1)
                        block[dy * 4 + dx] = pixels[y * w + x]
                    }
                }
                if (format == OutputFormat.DDS_DXT5) {
                    out.write(alphaBlock(block))
                }
                out.write(colorBlock(block))
            }
        }
        return out.toByteArray()
    }

    /** Bloco de alfa BC3: extremos + 16 índices de 3 bits. */
    private fun alphaBlock(block: IntArray): ByteArray {
        var a0 = 0
        var a1 = 255
        for (c in block) {
            val a = (c ushr 24) and 0xFF
            if (a > a0) a0 = a
            if (a < a1) a1 = a
        }
        val palette = IntArray(8)
        if (a0 == a1) {
            palette.fill(a0)
        } else {
            palette[0] = a0
            palette[1] = a1
            for (i in 1..6) palette[i + 1] = ((7 - i) * a0 + i * a1) / 7
        }
        var bits = 0L
        for (i in 0..15) {
            val a = (block[i] ushr 24) and 0xFF
            var best = 0
            var bestErr = Int.MAX_VALUE
            for (k in 0..7) {
                val err = kotlin.math.abs(a - palette[k])
                if (err < bestErr) {
                    bestErr = err
                    best = k
                }
            }
            bits = bits or (best.toLong() shl (3 * i))
        }
        val out = ByteArray(8)
        out[0] = a0.toByte()
        out[1] = a1.toByte()
        for (i in 0..5) out[2 + i] = ((bits ushr (8 * i)) and 0xFF).toByte()
        return out
    }

    /** Bloco de cor BC1/BC3: extremos RGB565 + 16 índices de 2 bits. */
    private fun colorBlock(block: IntArray): ByteArray {
        val mins = intArrayOf(255, 255, 255)
        val maxs = intArrayOf(0, 0, 0)
        for (c in block) {
            val rgb = intArrayOf(
                (c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF,
            )
            for (i in 0..2) {
                if (rgb[i] < mins[i]) mins[i] = rgb[i]
                if (rgb[i] > maxs[i]) maxs[i] = rgb[i]
            }
        }
        // Margem de 1/16: os extremos não esticam além do bloco.
        val lo = IntArray(3) { mins[it] + (maxs[it] - mins[it]) / 16 }
        val hi = IntArray(3) { maxs[it] - (maxs[it] - mins[it]) / 16 }
        var c0 = quantize565(hi[0], hi[1], hi[2])
        var c1 = quantize565(lo[0], lo[1], lo[2])
        if (c0 < c1) {
            val t = c0
            c0 = c1
            c1 = t
        }
        if (c0 == c1) {
            // c0 > c1 força o modo de 4 cores (sem cor transparente).
            if (c0 < 0xFFFF) c0++ else c1--
        }
        val e0 = expand565(c0)
        val e1 = expand565(c1)
        val palette = arrayOf(
            e0,
            e1,
            intArrayOf(
                (2 * e0[0] + e1[0]) / 3,
                (2 * e0[1] + e1[1]) / 3,
                (2 * e0[2] + e1[2]) / 3,
            ),
            intArrayOf(
                (e0[0] + 2 * e1[0]) / 3,
                (e0[1] + 2 * e1[1]) / 3,
                (e0[2] + 2 * e1[2]) / 3,
            ),
        )
        var bits = 0
        for (i in 0..15) {
            val c = block[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            var best = 0
            var bestErr = Int.MAX_VALUE
            for (k in 0..3) {
                val dr = r - palette[k][0]
                val dg = g - palette[k][1]
                val db = b - palette[k][2]
                val err = dr * dr + dg * dg + db * db
                if (err < bestErr) {
                    bestErr = err
                    best = k
                }
            }
            bits = bits or (best shl (2 * i))
        }
        val out = ByteArray(8)
        out[0] = (c0 and 0xFF).toByte()
        out[1] = ((c0 ushr 8) and 0xFF).toByte()
        out[2] = (c1 and 0xFF).toByte()
        out[3] = ((c1 ushr 8) and 0xFF).toByte()
        for (i in 0..3) out[4 + i] = ((bits ushr (8 * i)) and 0xFF).toByte()
        return out
    }

    private fun quantize565(r: Int, g: Int, b: Int): Int =
        ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)

    private fun expand565(c: Int): IntArray {
        val r = (c shr 11) and 31
        val g = (c shr 5) and 63
        val b = c and 31
        return intArrayOf(
            (r shl 3) or (r shr 2),
            (g shl 2) or (g shr 4),
            (b shl 3) or (b shr 2),
        )
    }
}
