package br.dev.cleilton.upscaler.engine

import android.content.Context
import java.io.File

/**
 * Modelos personalizados importados pelo usuário.
 *
 * Ficam no armazenamento interno do aplicativo
 * (`filesDir/models-custom/<id>.param` e `<id>.bin`), fora dos
 * assets, e a lista (id, nome) é persistida nas preferências para
 * sobreviver entre sessões e à morte do processo no meio de um lote.
 * Entram no seletor junto aos embutidos e funcionam em modelo único,
 * combinar dois modelos, textura única e lote/prioritárias, porque
 * o carregamento ([NcnnEngine.loadModel]) trata os dois caminhos.
 *
 * Formatos aceitos na importação:
 * - Par NCNN pronto (.param + .bin): os blobs de entrada/saída são
 *   conferidos e renomeados para `data`/`output` quando preciso.
 * - Modelo ESRGAN RRDB 4x em .pth: convertido no aplicativo para
 *   NCNN por [PthConverter].
 */
object CustomModels {

    private const val PREFS = "upscaler_prefs"
    private const val KEY_CUSTOM = "custom_models"
    private const val DIR_NAME = "models-custom"

    /** Descrição mostrada na tela para todo modelo importado. */
    const val CUSTOM_DESCRIPTION =
        "Modelo personalizado importado por você. Positivo: o modelo " +
            "que você escolheu, do seu jeito. Efeito colateral: a " +
            "qualidade e a velocidade dependem do modelo importado."

    private var loaded = false
    private var models: List<UpscaleModel> = emptyList()

    /** Modelos personalizados atuais (carrega do disco se preciso). */
    fun all(context: Context): List<UpscaleModel> {
        ensureLoaded(context)
        return models
    }

    /** Todos os modelos do seletor: embutidos + personalizados. */
    fun allModels(context: Context): List<UpscaleModel> =
        UPSCALE_MODELS + all(context)

    fun byId(context: Context, id: String?): UpscaleModel? =
        UPSCALE_MODELS.firstOrNull { it.id == id }
            ?: all(context).firstOrNull { it.id == id }

    private fun dir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val raw = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_CUSTOM, null)
        } catch (e: Exception) {
            null
        } ?: return
        val dir = dir(context)
        models = raw.lines().mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size != 2) return@mapNotNull null
            val (id, label) = parts
            val param = File(dir, "$id.param")
            val bin = File(dir, "$id.bin")
            // Registro sem arquivo (apagado por fora) some da lista.
            if (!param.isFile || !bin.isFile) return@mapNotNull null
            customModel(id, label, param, bin)
        }
    }

    private fun customModel(
        id: String,
        label: String,
        param: File,
        bin: File,
    ): UpscaleModel = UpscaleModel(
        id = id,
        label = label,
        paramAsset = "",
        binAsset = "",
        license = "personalizado",
        description = CUSTOM_DESCRIPTION,
        customParamPath = param.absolutePath,
        customBinPath = bin.absolutePath,
    )

    private fun persist(context: Context) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(
                    KEY_CUSTOM,
                    models.joinToString("\n") { "${it.id}\t${it.label}" },
                )
                .apply()
        } catch (e: Exception) {
            // Sem persistir, a lista vale só nesta sessão.
        }
    }

    /** Id único a partir do nome do arquivo (sem acento nem espaço). */
    private fun newId(context: Context, baseName: String): String {
        val slug = baseName.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "modelo" }
        var id = "custom-$slug"
        var suffix = 2
        val taken = (UPSCALE_MODELS + all(context)).map { it.id }.toSet()
        while (id in taken) {
            id = "custom-$slug-${suffix++}"
        }
        return id
    }

    /**
     * Importa um par NCNN pronto. Valida o .param (magic, camada de
     * entrada, blob final) e renomeia os blobs para `data`/`output`
     * quando eles têm outro nome e a troca é segura (os nomes novos
     * não colidem com blobs existentes). Retorna o modelo criado ou
     * lança [PthConverter.ConversionException] com o motivo em PT-BR.
     */
    fun importNcnn(
        context: Context,
        displayName: String,
        paramBytes: ByteArray,
        binBytes: ByteArray,
    ): UpscaleModel {
        if (binBytes.isEmpty()) {
            throw PthConverter.ConversionException(
                "O arquivo .bin está vazio — selecione o par " +
                    ".param + .bin do mesmo modelo.",
            )
        }
        val paramText = try {
            String(paramBytes, Charsets.UTF_8)
        } catch (e: Exception) {
            throw PthConverter.ConversionException(
                "O arquivo .param não é texto válido do NCNN.",
            )
        }
        val fixed = validateAndFixParam(paramText)
        val baseName = displayName.substringBeforeLast('.')
        val id = newId(context, baseName)
        val dir = dir(context)
        val paramFile = File(dir, "$id.param")
        val binFile = File(dir, "$id.bin")
        paramFile.writeText(fixed)
        binFile.writeBytes(binBytes)
        val model = customModel(id, baseName, paramFile, binFile)
        models = models + model
        persist(context)
        return model
    }

    /**
     * Importa um .pth ESRGAN RRDB 4x convertendo para NCNN no
     * aplicativo. [pthFile] é uma cópia temporária do arquivo
     * escolhido. Retorna o modelo criado e o resumo da conversão.
     */
    fun importPth(
        context: Context,
        displayName: String,
        pthFile: File,
    ): Pair<UpscaleModel, PthConverter.ConvertedInfo> {
        val baseName = displayName.substringBeforeLast('.')
        val id = newId(context, baseName)
        val dir = dir(context)
        val paramFile = File(dir, "$id.param")
        val binFile = File(dir, "$id.bin")
        val info = try {
            PthConverter.convert(pthFile, paramFile, binFile)
        } catch (e: Exception) {
            paramFile.delete()
            binFile.delete()
            throw e
        }
        val model = customModel(id, baseName, paramFile, binFile)
        models = models + model
        persist(context)
        return model to info
    }

    /** Exclui o modelo personalizado e apaga os arquivos dele. */
    fun delete(context: Context, id: String) {
        ensureLoaded(context)
        val model = models.firstOrNull { it.id == id } ?: return
        model.customParamPath?.let { File(it).delete() }
        model.customBinPath?.let { File(it).delete() }
        models = models.filterNot { it.id == id }
        persist(context)
    }

    /**
     * Confere o .param e garante blobs `data` → `output` (os que o
     * motor usa). Renomear só quando é seguro: o nome antigo aparece
     * como blob inteiro e o nome novo ainda não existe no grafo.
     */
    internal fun validateAndFixParam(paramText: String): String {
        val lines = paramText.lines().filter { it.isNotBlank() }
        if (lines.size < 3 || lines[0].trim() != "7767517") {
            throw PthConverter.ConversionException(
                "Este .param não é do NCNN (falta o cabeçalho " +
                    "7767517). Selecione o .param do par NCNN.",
            )
        }
        data class LayerLine(
            val type: String,
            val inputs: List<String>,
            val outputs: List<String>,
        )
        val layers = ArrayList<LayerLine>()
        for (line in lines.drop(2)) {
            val tokens = line.trim().split(Regex("\\s+"))
            if (tokens.size < 4) continue
            val numIn = tokens[2].toIntOrNull() ?: continue
            val numOut = tokens[3].toIntOrNull() ?: continue
            if (tokens.size < 4 + numIn + numOut) continue
            layers.add(
                LayerLine(
                    tokens[0],
                    tokens.subList(4, 4 + numIn),
                    tokens.subList(4 + numIn, 4 + numIn + numOut),
                ),
            )
        }
        val inputLayer = layers.firstOrNull { it.type == "Input" }
            ?: throw PthConverter.ConversionException(
                "O .param não tem camada de entrada (Input) — " +
                    "não é um modelo de ampliação utilizável.",
            )
        val inputBlob = inputLayer.outputs.firstOrNull()
            ?: throw PthConverter.ConversionException(
                "A camada de entrada do .param não produz blob.",
            )
        val consumed = layers.flatMap { it.inputs }.toSet()
        val produced = layers.flatMap { it.outputs }
        val finalBlobs = produced.filter { it !in consumed }
        if (finalBlobs.size != 1) {
            throw PthConverter.ConversionException(
                "O .param tem ${finalBlobs.size} saídas finais; um " +
                    "modelo de ampliação tem exatamente uma.",
            )
        }
        val outputBlob = finalBlobs[0]
        var result = paramText
        fun renameBlob(old: String, new: String) {
            if (old == new) return
            if (Regex("""(?<![A-Za-z0-9_.\-])${Regex.escape(new)}(?![A-Za-z0-9_.\-])""")
                    .containsMatchIn(result)
            ) {
                throw PthConverter.ConversionException(
                    "Os blobs do modelo se chamam \"$inputBlob\" e " +
                        "\"$outputBlob\" e não dá para renomear com " +
                        "segurança para data/output. Converta de novo " +
                        "com esses nomes ou importe o .pth.",
                )
            }
            result = result.replace(
                Regex("""(?<![A-Za-z0-9_.\-])${Regex.escape(old)}(?![A-Za-z0-9_.\-])"""),
                new,
            )
        }
        renameBlob(inputBlob, "data")
        renameBlob(outputBlob, "output")
        return result
    }
}
