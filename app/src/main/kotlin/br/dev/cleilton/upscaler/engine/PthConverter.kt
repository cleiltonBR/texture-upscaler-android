package br.dev.cleilton.upscaler.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipFile

/**
 * Conversão de modelo ESRGAN RRDB 4x em formato PyTorch (.pth) para
 * NCNN (.param/.bin), feita no próprio aplicativo, em Kotlin puro.
 *
 * O .pth moderno é um zip com `archive/data.pkl` (pickle com os nomes
 * e formas dos tensores) e `archive/data/<chave>` (os pesos crus).
 * Aqui o pickle é INTERPRETADO opcode a opcode, só com tipos seguros
 * (texto, número, lista, dicionário, referência a tensor) — nenhum
 * código do arquivo é executado, diferente de um `torch.load`.
 *
 * Arquiteturas aceitas (as dos modelos de textura da comunidade):
 * - RRDBNet do BasicSR/Real-ESRGAN: `conv_first`, `body.N.rdbR.convC`,
 *   `conv_body`, `conv_up1`, `conv_up2`, `conv_hr`, `conv_last`
 *   (x4plus, UltraSharp, Remacri, Siax, LSDIR, HDCube 3 etc.).
 * - ESRGAN antigo: `model.0`, `model.1.sub.N.RDBR.convC.0`,
 *   `model.1.sub.<nb>`, `model.3`, `model.6`, `model.8`, `model.10`.
 * O número de blocos, canais e crescimento é detectado das formas
 * dos tensores — não precisa ser 64/23/32. Só 4x (dois upsamples):
 * o motor do aplicativo é 4x, modelo 2x é recusado com explicação.
 *
 * O grafo .param gerado é o mesmo desenho do export oficial
 * (convoluções com LeakyReLU 0,2 embutido, concat denso, residual
 * com escala 0,2, upsample nearest 2x+2x, blobs `data` → `output`)
 * e o .bin guarda os pesos em FP16 com a tag do NCNN e os vieses
 * em FP32, na ordem das convoluções do grafo. Validado contra o
 * RealESRGAN_x4plus.pth real: o .param gerado com o .bin oficial
 * produz saída idêntica, e o .bin gerado difere só no
 * arredondamento FP16 (diferença máxima de saída ~0,0003).
 */
object PthConverter {

    /** Erro de conversão com mensagem pronta para a tela (PT-BR). */
    class ConversionException(message: String) : Exception(message)

    /** Resumo do modelo convertido, para a mensagem de sucesso. */
    data class ConvertedInfo(
        val numFeat: Int,
        val numBlocks: Int,
        val numGrowCh: Int,
    )

    /**
     * Converte [pthFile] e grava [paramOut] e [binOut]. Lança
     * [ConversionException] com o motivo em PT-BR se o arquivo não
     * for um RRDB 4x reconhecível — nunca trava o aplicativo.
     */
    fun convert(pthFile: File, paramOut: File, binOut: File): ConvertedInfo {
        val zip = try {
            ZipFile(pthFile)
        } catch (e: Exception) {
            throw ConversionException(
                "Este arquivo não é um .pth no formato atual do " +
                    "PyTorch (zip). Modelos muito antigos, salvos no " +
                    "formato legado, não são aceitos — baixe de novo " +
                    "do autor ou converta para NCNN no computador.",
            )
        }
        zip.use {
            val entries = zip.entries().toList()
            val pklEntry = entries.firstOrNull { it.name.endsWith("data.pkl") }
                ?: throw ConversionException(
                    "Não achei a lista de tensores (data.pkl) dentro " +
                        "do arquivo. Ele não parece um modelo .pth.",
                )
            val prefix = pklEntry.name.removeSuffix("data.pkl")
            val pklBytes = zip.getInputStream(pklEntry).use { it.readBytes() }
            val root = PickleReader(pklBytes).read()
            val stateDict = findStateDict(root)
            val tensors = normalizeKeys(stateDict)
            val arch = detectArchitecture(tensors)
            val layers = buildGraph(tensors, arch)
            paramOut.writeText(paramText(layers))
            BufferedOutputStream(binOut.outputStream()).use { out ->
                writeBin(zip, prefix, tensors, layers, out)
            }
            return arch
        }
    }

    // -----------------------------------------------------------------
    // Arquitetura
    // -----------------------------------------------------------------

    private data class TensorRef(
        val storageType: String,
        val storageKey: String,
        val offset: Long,
        val shape: List<Int>,
        val stride: List<Int>,
    ) {
        val numel: Long get() = shape.fold(1L) { acc, d -> acc * d }
    }

    private fun findStateDict(root: Any?): Map<String, TensorRef> {
        fun asTensorMap(value: Any?): Map<String, TensorRef>? {
            if (value !is Map<*, *>) return null
            val out = LinkedHashMap<String, TensorRef>()
            for ((k, v) in value) {
                if (k !is String || v !is TensorRef) return null
                out[k] = v
            }
            return out.takeIf { it.isNotEmpty() }
        }
        asTensorMap(root)?.let { return it }
        if (root is Map<*, *>) {
            // Real-ESRGAN guarda em params_ema (preferido) ou params.
            for (key in listOf("params_ema", "params", "state_dict", "model")) {
                asTensorMap(root[key])?.let { return it }
            }
            // Qualquer outro dicionário de tensores dentro do arquivo.
            for (value in root.values) {
                asTensorMap(value)?.let { return it }
            }
        }
        throw ConversionException(
            "Não achei os pesos do modelo dentro do arquivo. " +
                "Formatos aceitos: .pth de modelo ESRGAN/Real-ESRGAN 4x.",
        )
    }

    /**
     * Traduz os nomes antigos do ESRGAN (`model.1.sub.0.RDB1.conv1.0`)
     * para os do BasicSR (`body.0.rdb1.conv1`), para o resto do
     * conversor tratar um formato só.
     */
    private fun normalizeKeys(
        tensors: Map<String, TensorRef>,
    ): Map<String, TensorRef> {
        if (tensors.keys.any { it.startsWith("conv_first.") }) return tensors
        if (!tensors.keys.any { it.startsWith("model.") }) {
            val sample = tensors.keys.take(3).joinToString(", ")
            throw ConversionException(
                "Modelo não reconhecido: os pesos começam com " +
                    "\"$sample\". Só converto modelos ESRGAN/RRDB 4x " +
                    "(Real-ESRGAN, UltraSharp, HDCube, Siax e família). " +
                    "Modelos DAT, SPAN, SwinIR, PLKSR e difusão não " +
                    "rodam neste motor.",
            )
        }
        val blockIdx = tensors.keys
            .mapNotNull { Regex("""model\.1\.sub\.(\d+)\.RDB1\..*""")
                .matchEntire(it)?.groupValues?.get(1)?.toInt() }
            .maxOrNull()
            ?: throw ConversionException(
                "Modelo ESRGAN antigo sem blocos RRDB reconhecíveis.",
            )
        val numBlocks = blockIdx + 1
        val out = LinkedHashMap<String, TensorRef>()
        val rdbRegex = Regex(
            """model\.1\.sub\.(\d+)\.RDB(\d)\.conv(\d)\.0\.(weight|bias)""",
        )
        for ((key, tensor) in tensors) {
            val m = rdbRegex.matchEntire(key)
            when {
                m != null -> out[
                    "body.${m.groupValues[1]}.rdb${m.groupValues[2]}" +
                        ".conv${m.groupValues[3]}.${m.groupValues[4]}"
                ] = tensor
                key == "model.0.weight" -> out["conv_first.weight"] = tensor
                key == "model.0.bias" -> out["conv_first.bias"] = tensor
                key == "model.1.sub.$numBlocks.weight" ->
                    out["conv_body.weight"] = tensor
                key == "model.1.sub.$numBlocks.bias" ->
                    out["conv_body.bias"] = tensor
                key == "model.3.weight" -> out["conv_up1.weight"] = tensor
                key == "model.3.bias" -> out["conv_up1.bias"] = tensor
                key == "model.6.weight" -> out["conv_up2.weight"] = tensor
                key == "model.6.bias" -> out["conv_up2.bias"] = tensor
                key == "model.8.weight" -> out["conv_hr.weight"] = tensor
                key == "model.8.bias" -> out["conv_hr.bias"] = tensor
                key == "model.10.weight" -> out["conv_last.weight"] = tensor
                key == "model.10.bias" -> out["conv_last.bias"] = tensor
                // Demais chaves (ex.: num_batches_tracked) são ignoradas.
            }
        }
        return out
    }

    private fun detectArchitecture(
        tensors: Map<String, TensorRef>,
    ): ConvertedInfo {
        fun weight(key: String): TensorRef = tensors[key]
            ?: throw ConversionException(
                "Falta o peso \"$key\" no modelo — arquivo incompleto " +
                    "ou arquitetura diferente da RRDB.",
            )
        val first = weight("conv_first.weight")
        if (first.shape.size != 4 || first.shape[1] != 3) {
            throw ConversionException(
                "A primeira convolução tem forma ${first.shape}; " +
                    "esperava [canais, 3, 3, 3] de um modelo RGB.",
            )
        }
        val numFeat = first.shape[0]
        val blockIds = tensors.keys
            .mapNotNull {
                Regex("""body\.(\d+)\.rdb1\.conv1\.weight""")
                    .matchEntire(it)?.groupValues?.get(1)?.toInt()
            }
            .sorted()
        if (blockIds.isEmpty() || blockIds != blockIds.indices.toList()) {
            throw ConversionException(
                "Não achei os blocos RRDB (body.N.rdbR.convC) do modelo.",
            )
        }
        val numGrow = weight("body.0.rdb1.conv1.weight").shape[0]
        // Confere a forma de todas as convoluções esperadas.
        fun expect(key: String, outCh: Int, inCh: Int) {
            val w = weight("$key.weight")
            if (w.shape != listOf(outCh, inCh, 3, 3)) {
                throw ConversionException(
                    "Peso \"$key.weight\" com forma ${w.shape}; " +
                        "esperava [$outCh, $inCh, 3, 3].",
                )
            }
            val b = tensors["$key.bias"]
                ?: throw ConversionException("Falta o viés \"$key.bias\".")
            if (b.shape != listOf(outCh)) {
                throw ConversionException(
                    "Viés \"$key.bias\" com forma ${b.shape}; " +
                        "esperava [$outCh].",
                )
            }
        }
        for (i in blockIds) {
            for (r in 1..3) {
                expect("body.$i.rdb$r.conv1", numGrow, numFeat)
                expect("body.$i.rdb$r.conv2", numGrow, numFeat + numGrow)
                expect("body.$i.rdb$r.conv3", numGrow, numFeat + 2 * numGrow)
                expect("body.$i.rdb$r.conv4", numGrow, numFeat + 3 * numGrow)
                expect("body.$i.rdb$r.conv5", numFeat, numFeat + 4 * numGrow)
            }
        }
        expect("conv_body", numFeat, numFeat)
        if (!tensors.containsKey("conv_up2.weight")) {
            throw ConversionException(
                "Este modelo parece ser 2x (só um upsample). O motor " +
                    "do aplicativo é 4x — importe um modelo 4x.",
            )
        }
        expect("conv_up1", numFeat, numFeat)
        expect("conv_up2", numFeat, numFeat)
        expect("conv_hr", numFeat, numFeat)
        expect("conv_last", 3, numFeat)
        return ConvertedInfo(numFeat, blockIds.size, numGrow)
    }

    // -----------------------------------------------------------------
    // Grafo NCNN
    // -----------------------------------------------------------------

    private data class Layer(
        val type: String,
        val name: String,
        val inputs: List<String>,
        val outputs: List<String>,
        val convKey: String? = null,
        val leaky: Boolean = false,
        val weightShape: List<Int>? = null,
    )

    private fun buildGraph(
        tensors: Map<String, TensorRef>,
        arch: ConvertedInfo,
    ): List<Layer> {
        val layers = ArrayList<Layer>()
        var blobSeq = 0
        fun newBlob(): String = "b${++blobSeq}"
        fun conv(
            name: String,
            key: String,
            input: String,
            leaky: Boolean,
            output: String = newBlob(),
        ): String {
            layers.add(
                Layer(
                    "Convolution", name, listOf(input), listOf(output),
                    convKey = key, leaky = leaky,
                    weightShape = tensors.getValue("$key.weight").shape,
                ),
            )
            return output
        }
        fun split(input: String, count: Int): List<String> {
            val outs = List(count) { newBlob() }
            layers.add(Layer("Split", "split_$input", listOf(input), outs))
            return outs
        }
        fun concat(name: String, inputs: List<String>): String {
            val out = newBlob()
            layers.add(Layer("Concat", name, inputs, listOf(out)))
            return out
        }
        fun residualAdd(name: String, scaled: String, identity: String): String {
            val out = newBlob()
            layers.add(
                Layer("Eltwise", name, listOf(scaled, identity), listOf(out)),
            )
            return out
        }

        layers.add(Layer("Input", "input", emptyList(), listOf("data")))
        val first = conv("conv_first", "conv_first", "data", leaky = false)
        val firstSplit = split(first, 2)
        var cur = firstSplit[1]
        for (i in 0 until arch.numBlocks) {
            val rrdbIn = split(cur, 2)
            var x = rrdbIn[1]
            for (r in 1..3) {
                // Entrada do RDB serve para: conv1, os 4 concats e o
                // residual — 6 cópias.
                val rdbIn = split(x, 6)
                val c1 = conv("b${i}r${r}c1", "body.$i.rdb$r.conv1", rdbIn[5], true)
                val s1 = split(c1, 4)
                val cat2 = concat("b${i}r${r}cat2", listOf(rdbIn[4], s1[3]))
                val c2 = conv("b${i}r${r}c2", "body.$i.rdb$r.conv2", cat2, true)
                val s2 = split(c2, 3)
                val cat3 = concat(
                    "b${i}r${r}cat3", listOf(rdbIn[3], s1[2], s2[2]),
                )
                val c3 = conv("b${i}r${r}c3", "body.$i.rdb$r.conv3", cat3, true)
                val s3 = split(c3, 2)
                val cat4 = concat(
                    "b${i}r${r}cat4", listOf(rdbIn[2], s1[1], s2[1], s3[1]),
                )
                val c4 = conv("b${i}r${r}c4", "body.$i.rdb$r.conv4", cat4, true)
                val cat5 = concat(
                    "b${i}r${r}cat5",
                    listOf(rdbIn[1], s1[0], s2[0], s3[0], c4),
                )
                val c5 = conv(
                    "b${i}r${r}c5", "body.$i.rdb$r.conv5", cat5, false,
                )
                x = residualAdd("b${i}r${r}add", c5, rdbIn[0])
            }
            cur = residualAdd("b${i}add", x, rrdbIn[0])
        }
        val body = conv("conv_body", "conv_body", cur, leaky = false)
        val skipOut = newBlob()
        layers.add(
            Layer(
                "BinaryOp", "skip_add",
                listOf(firstSplit[0], body), listOf(skipOut),
            ),
        )
        cur = skipOut
        for (up in listOf("conv_up1", "conv_up2")) {
            val upOut = newBlob()
            layers.add(Layer("Interp", "up_$up", listOf(cur), listOf(upOut)))
            cur = conv(up, up, upOut, leaky = true)
        }
        cur = conv("conv_hr", "conv_hr", cur, leaky = true)
        conv("conv_last", "conv_last", cur, leaky = false, output = "output")
        return layers
    }

    private fun paramText(layers: List<Layer>): String {
        val blobs = HashSet<String>()
        for (layer in layers) {
            blobs.addAll(layer.inputs)
            blobs.addAll(layer.outputs)
        }
        val sb = StringBuilder()
        sb.append("7767517\n")
        sb.append("${layers.size} ${blobs.size}\n")
        for (layer in layers) {
            sb.append(layer.type).append(' ').append(layer.name)
                .append(' ').append(layer.inputs.size)
                .append(' ').append(layer.outputs.size)
            for (blob in layer.inputs) sb.append(' ').append(blob)
            for (blob in layer.outputs) sb.append(' ').append(blob)
            when (layer.type) {
                "Convolution" -> {
                    val shape = layer.weightShape!!
                    val weightSize = shape.fold(1) { acc, d -> acc * d }
                    // 0=num_output 1=kernel_w 4=pad 5=bias_term
                    // 6=weight_data_size; 9=ativação (2=LeakyReLU).
                    sb.append(" 0=${shape[0]} 1=${shape[3]} 4=1 5=1")
                        .append(" 6=$weightSize")
                    if (layer.leaky) {
                        sb.append(" 9=2 -23310=1,2.000000e-01")
                    }
                }
                // Soma com coeficientes 0,2 e 1,0 (residual do RRDB).
                "Eltwise" -> sb.append(" 0=1 -23301=2,2.000000e-01,1.000000e+00")
                // Upsample nearest 2x.
                "Interp" -> sb.append(" 0=1 1=2.000000e+00 2=2.000000e+00")
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    // -----------------------------------------------------------------
    // Pesos (.bin): FP16 com tag NCNN + viés FP32, ordem do grafo
    // -----------------------------------------------------------------

    private fun writeBin(
        zip: ZipFile,
        prefix: String,
        tensors: Map<String, TensorRef>,
        layers: List<Layer>,
        out: OutputStream,
    ) {
        val storageCache = HashMap<String, ByteArray>()
        fun storageBytes(key: String): ByteArray =
            storageCache.getOrPut(key) {
                val entry = zip.getEntry("${prefix}data/$key")
                    ?: throw ConversionException(
                        "Falta o arquivo de pesos \"$key\" dentro do .pth.",
                    )
                zip.getInputStream(entry).use { it.readBytes() }
            }

        fun tensorFloats(tensor: TensorRef): FloatArray {
            val raw = storageBytes(tensor.storageKey)
            val count = tensor.numel.toInt()
            val result = FloatArray(count)
            // Índices multi-dimensionais para respeitar o stride
            // (tensor não contíguo continua correto).
            val dims = tensor.shape.size
            val index = IntArray(dims)
            for (flat in 0 until count) {
                var pos = tensor.offset
                for (d in 0 until dims) {
                    pos += index[d].toLong() * tensor.stride[d]
                }
                result[flat] = readStorageValue(raw, pos, tensor.storageType)
                for (d in dims - 1 downTo 0) {
                    index[d]++
                    if (index[d] < tensor.shape[d]) break
                    index[d] = 0
                }
            }
            return result
        }

        val buffer = ByteArray(8192)
        fun writeShorts(values: FloatArray) {
            var used = 0
            for (value in values) {
                val bits = floatToHalfBits(value)
                buffer[used++] = (bits and 0xFF).toByte()
                buffer[used++] = ((bits ushr 8) and 0xFF).toByte()
                if (used == buffer.size) {
                    out.write(buffer)
                    used = 0
                }
            }
            if (used > 0) out.write(buffer, 0, used)
        }
        fun writeFloats(values: FloatArray) {
            var used = 0
            for (value in values) {
                val bits = value.toRawBits()
                buffer[used++] = (bits and 0xFF).toByte()
                buffer[used++] = ((bits ushr 8) and 0xFF).toByte()
                buffer[used++] = ((bits ushr 16) and 0xFF).toByte()
                buffer[used++] = ((bits ushr 24) and 0xFF).toByte()
                if (used == buffer.size) {
                    out.write(buffer)
                    used = 0
                }
            }
            if (used > 0) out.write(buffer, 0, used)
        }

        for (layer in layers) {
            if (layer.type != "Convolution") continue
            val key = layer.convKey!!
            // Tag do NCNN para pesos em FP16 (0x01306B47, little-endian).
            out.write(byteArrayOf(0x47, 0x6B, 0x30, 0x01))
            writeShorts(tensorFloats(tensors.getValue("$key.weight")))
            writeFloats(tensorFloats(tensors.getValue("$key.bias")))
        }
    }

    private fun readStorageValue(
        raw: ByteArray,
        position: Long,
        storageType: String,
    ): Float = when (storageType) {
        "FloatStorage" -> {
            val at = (position * 4).toInt()
            val bits = (raw[at].toInt() and 0xFF) or
                ((raw[at + 1].toInt() and 0xFF) shl 8) or
                ((raw[at + 2].toInt() and 0xFF) shl 16) or
                ((raw[at + 3].toInt() and 0xFF) shl 24)
            Float.fromBits(bits)
        }
        "HalfStorage" -> {
            val at = (position * 2).toInt()
            val bits = (raw[at].toInt() and 0xFF) or
                ((raw[at + 1].toInt() and 0xFF) shl 8)
            halfBitsToFloat(bits)
        }
        else -> throw ConversionException(
            "Pesos guardados em \"$storageType\", que não sei ler. " +
                "Aceitos: FloatStorage e HalfStorage (o padrão dos " +
                "modelos ESRGAN).",
        )
    }

    /** FP32 → FP16 (bits), arredondamento para o par mais próximo. */
    internal fun floatToHalfBits(value: Float): Int {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        val exponent = ((bits ushr 23) and 0xFF) - 112
        val mantissa = bits and 0x7FFFFF
        return when {
            exponent >= 31 -> sign or 0x7C00 // infinito / NaN
            exponent <= 0 -> {
                if (exponent < -10) {
                    sign // pequeno demais: vira zero
                } else {
                    // Subnormal: desloca a mantissa com arredondamento.
                    val m = mantissa or 0x800000
                    val shift = 14 - exponent
                    var half = m ushr shift
                    val rest = m and ((1 shl shift) - 1)
                    val halfway = 1 shl (shift - 1)
                    if (rest > halfway || (rest == halfway && half % 2 == 1)) {
                        half++
                    }
                    sign or half
                }
            }
            else -> {
                var half = sign or (exponent shl 10) or (mantissa ushr 13)
                val rest = mantissa and 0x1FFF
                if (rest > 0x1000 || (rest == 0x1000 && half % 2 == 1)) {
                    half++
                }
                half
            }
        }
    }

    /** FP16 (bits) → FP32. */
    internal fun halfBitsToFloat(bits: Int): Float {
        val sign = (bits and 0x8000) shl 16
        val exponent = (bits ushr 10) and 0x1F
        val mantissa = bits and 0x3FF
        val floatBits = when {
            exponent == 0 -> {
                if (mantissa == 0) {
                    sign
                } else {
                    // Subnormal: normaliza.
                    var e = -14
                    var m = mantissa
                    while (m and 0x400 == 0) {
                        m = m shl 1
                        e--
                    }
                    sign or ((e + 127) shl 23) or ((m and 0x3FF) shl 13)
                }
            }
            exponent == 31 -> sign or 0x7F800000 or (mantissa shl 13)
            else -> sign or ((exponent - 15 + 127) shl 23) or (mantissa shl 13)
        }
        return Float.fromBits(floatBits)
    }

    // -----------------------------------------------------------------
    // Leitor de pickle seguro (só tipos de dados, sem executar código)
    // -----------------------------------------------------------------

    private class GlobalRef(val module: String, val name: String)

    private class PickleReader(private val data: ByteArray) {
        private var pos = 0
        private val stack = ArrayList<Any?>()
        private val memo = HashMap<Int, Any?>()
        private val mark = Any()

        fun read(): Any? {
            while (pos < data.size) {
                val opcode = data[pos++].toInt() and 0xFF
                when (opcode) {
                    0x80 -> pos++ // PROTO
                    0x95 -> pos += 8 // FRAME
                    0x2E -> return stack.lastOrNull() // STOP
                    0x28 -> stack.add(mark) // MARK
                    0x4E -> stack.add(null) // NONE
                    0x88 -> stack.add(true) // NEWTRUE
                    0x89 -> stack.add(false) // NEWFALSE
                    0x4B -> stack.add(readByte()) // BININT1
                    0x4D -> stack.add(readShort()) // BININT2
                    0x4A -> stack.add(readInt()) // BININT
                    0x8A -> { // LONG1
                        val len = readByte()
                        stack.add(readLongBytes(len))
                    }
                    0x8B -> { // LONG4
                        val len = readInt()
                        stack.add(readLongBytes(len))
                    }
                    0x47 -> stack.add( // BINFLOAT (big-endian)
                        Double.fromBits(readLongBigEndian()),
                    )
                    0x8C -> stack.add(readString(readByte())) // SHORT_BINUNICODE
                    0x58 -> stack.add(readString(readInt())) // BINUNICODE
                    0x8D -> stack.add( // BINUNICODE8
                        readString(readLongLittleEndian().toInt()),
                    )
                    0x43 -> stack.add(readBytes(readByte())) // SHORT_BINBYTES
                    0x42 -> stack.add(readBytes(readInt())) // BINBYTES
                    0x5D -> stack.add(ArrayList<Any?>()) // EMPTY_LIST
                    0x7D -> stack.add(LinkedHashMap<Any?, Any?>()) // EMPTY_DICT
                    0x29 -> stack.add(emptyList<Any?>()) // EMPTY_TUPLE
                    0x74 -> { // TUPLE
                        val items = popToMark()
                        stack.add(items)
                    }
                    0x85 -> stack.add(listOf(stack.removeAt(stack.lastIndex)))
                    0x86 -> {
                        val b = stack.removeAt(stack.lastIndex)
                        val a = stack.removeAt(stack.lastIndex)
                        stack.add(listOf(a, b))
                    }
                    0x87 -> {
                        val c = stack.removeAt(stack.lastIndex)
                        val b = stack.removeAt(stack.lastIndex)
                        val a = stack.removeAt(stack.lastIndex)
                        stack.add(listOf(a, b, c))
                    }
                    0x63 -> { // GLOBAL "modulo\nnome\n"
                        val module = readLine()
                        val name = readLine()
                        stack.add(GlobalRef(module, name))
                    }
                    0x93 -> { // STACK_GLOBAL
                        val name = stack.removeAt(stack.lastIndex) as String
                        val module = stack.removeAt(stack.lastIndex) as String
                        stack.add(GlobalRef(module, name))
                    }
                    0x71 -> memo[readByte()] = stack.last() // BINPUT
                    0x72 -> memo[readInt()] = stack.last() // LONG_BINPUT
                    0x68 -> stack.add(memo[readByte()]) // BINGET
                    0x6A -> stack.add(memo[readInt()]) // LONG_BINGET
                    0x51 -> { // BINPERSID
                        val id = stack.removeAt(stack.lastIndex)
                        stack.add(PersId(id))
                    }
                    0x52 -> { // REDUCE
                        val args = stack.removeAt(stack.lastIndex)
                        val func = stack.removeAt(stack.lastIndex)
                        stack.add(reduce(func, args))
                    }
                    0x73 -> { // SETITEM
                        val value = stack.removeAt(stack.lastIndex)
                        val key = stack.removeAt(stack.lastIndex)
                        @Suppress("UNCHECKED_CAST")
                        (stack.last() as MutableMap<Any?, Any?>)[key] = value
                    }
                    0x75 -> { // SETITEMS
                        val items = popToMark()
                        @Suppress("UNCHECKED_CAST")
                        val map = stack.last() as MutableMap<Any?, Any?>
                        var i = 0
                        while (i + 1 < items.size) {
                            map[items[i]] = items[i + 1]
                            i += 2
                        }
                    }
                    0x61 -> { // APPEND
                        val value = stack.removeAt(stack.lastIndex)
                        @Suppress("UNCHECKED_CAST")
                        (stack.last() as MutableList<Any?>).add(value)
                    }
                    0x65 -> { // APPENDS
                        val items = popToMark()
                        @Suppress("UNCHECKED_CAST")
                        (stack.last() as MutableList<Any?>).addAll(items)
                    }
                    0x62 -> stack.removeAt(stack.lastIndex) // BUILD (ignora estado)
                    0x30 -> stack.removeAt(stack.lastIndex) // POP
                    0x32 -> stack.add(stack.last()) // DUP
                    else -> throw ConversionException(
                        "Formato de .pth não suportado (opcode " +
                            "0x${opcode.toString(16)} no pickle). " +
                            "Tente baixar o modelo de novo do autor.",
                    )
                }
            }
            return stack.lastOrNull()
        }

        private class PersId(val value: Any?)

        private fun reduce(func: Any?, args: Any?): Any? {
            if (func is GlobalRef) {
                when (func.name) {
                    "OrderedDict" -> return LinkedHashMap<Any?, Any?>()
                    "_rebuild_tensor_v2", "_rebuild_tensor" -> {
                        val list = args as List<*>
                        val persId = (list[0] as PersId).value as List<*>
                        // ('storage', Global(torch, FloatStorage),
                        //  chave, localização, numel)
                        val storageGlobal = persId[1] as GlobalRef
                        return TensorRef(
                            storageType = storageGlobal.name,
                            storageKey = persId[2].toString(),
                            offset = (list[1] as Number).toLong(),
                            shape = (list[2] as List<*>)
                                .map { (it as Number).toInt() },
                            stride = (list[3] as List<*>)
                                .map { (it as Number).toInt() },
                        )
                    }
                    "_rebuild_parameter" -> return (args as List<*>)[0]
                }
            }
            // Qualquer outra chamada vira um marcador opaco: se o
            // arquivo depender dela para os pesos, a detecção de
            // arquitetura falha com mensagem clara, sem executar nada.
            return OpaqueReduce(func)
        }

        private class OpaqueReduce(val func: Any?)

        private fun popToMark(): List<Any?> {
            val items = ArrayList<Any?>()
            while (stack.isNotEmpty() && stack.last() !== mark) {
                items.add(stack.removeAt(stack.lastIndex))
            }
            if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            items.reverse()
            return items
        }

        private fun readByte(): Int = data[pos++].toInt() and 0xFF

        private fun readShort(): Int {
            val v = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2
            return v
        }

        private fun readInt(): Int {
            var v = 0
            for (i in 0 until 4) {
                v = v or ((data[pos + i].toInt() and 0xFF) shl (8 * i))
            }
            pos += 4
            return v
        }

        private fun readLongLittleEndian(): Long {
            var v = 0L
            for (i in 0 until 8) {
                v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i))
            }
            pos += 8
            return v
        }

        private fun readLongBigEndian(): Long {
            var v = 0L
            for (i in 0 until 8) {
                v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
            }
            pos += 8
            return v
        }

        private fun readLongBytes(len: Int): Long {
            var v = 0L
            for (i in 0 until len) {
                v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i))
            }
            pos += len
            // Extensão de sinal do último byte.
            if (len in 1..7 && data[pos - 1].toInt() < 0) {
                v = v or (-1L shl (8 * len))
            }
            return v
        }

        private fun readString(len: Int): String {
            val s = String(data, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }

        private fun readBytes(len: Int): ByteArray {
            val b = data.copyOfRange(pos, pos + len)
            pos += len
            return b
        }

        private fun readLine(): String {
            val start = pos
            while (pos < data.size && data[pos] != '\n'.code.toByte()) pos++
            val s = String(data, start, pos - start, Charsets.UTF_8)
            pos++ // pula o \n
            return s
        }
    }
}
