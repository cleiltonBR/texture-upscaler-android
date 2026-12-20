package br.dev.cleilton.upscaler.engine

/**
 * L3 — Catálogo de modelos de ampliação (Fase 2).
 *
 * Todos os modelos são 4x, 3 canais RGB, blobs `data` → `output`
 * (verificado no .param de cada um) e entrada/saída em float [0, 1] —
 * por isso são drop-in no mesmo motor: só mudam os arquivos
 * .param/.bin carregados. O alfa continua em passe separado, igual
 * para todos (nenhum modelo processa alfa).
 *
 * Licenças (verificadas em 2026-12-09 e 2026-12-20, ver ORIGEM.md
 * de cada modelo):
 * - x4plus, RealESRNet, general-x4v3 e animevideov3: BSD-3-Clause
 *   (Real-ESRGAN, Xintao Wang) — distribuição livre com crédito,
 *   inclusive comercial.
 * - NMKD Siax: WTFPL (uso livre total).
 * - Nomos8kSC e HFA2k (Phhofm): CC-BY-4.0 — comercial com crédito.
 * - UltraSharp e Remacri: CC-BY-NC-SA-4.0 — uso NÃO comercial,
 *   com crédito e share-alike. Ficam só nesta versão pessoal; a
 *   versão de loja (plano guardado) usa só os modelos comerciais,
 *   com o Recomendado refeito como Siax + RealESRNet. O crédito
 *   aparece na tela, abaixo do seletor de modelo.
 *
 * RealPLKSR (recomendação do espaço do projeto) NÃO entrou: não existe
 * .param/.bin NCNN dele — só ONNX (darktable, shapes fixos) e pesos
 * PyTorch/safetensors. A conversão .pth → NCNN via pnnx já falhou
 * duas vezes neste projeto (Fase 0) e não há referência de conversão
 * funcional de RealPLKSR para NCNN. Fica para um spike de conversão
 * futuro, não para esta fase.
 */
data class UpscaleModel(
    /** Id estável (persistido nas configurações). */
    val id: String,
    /** Rótulo curto mostrado na tela. */
    val label: String,
    /** Nome do .param em assets. */
    val paramAsset: String,
    /** Nome do .bin em assets. */
    val binAsset: String,
    /** Licença curta, mostrada na tela. */
    val license: String,
    /** Para que serve / quando usar. */
    val description: String,
)

/** Todos os modelos, na ordem da tela. O primeiro é o padrão. */
val UPSCALE_MODELS: List<UpscaleModel> = listOf(
    UpscaleModel(
        id = "x4plus",
        label = "x4plus (padrão)",
        paramAsset = "realesrgan-x4plus.param",
        binAsset = "realesrgan-x4plus.bin",
        license = "BSD-3-Clause",
        description = "Real-ESRGAN x4plus — equilíbrio entre detalhe e artefato.",
    ),
    UpscaleModel(
        id = "ultrasharp",
        label = "UltraSharp",
        paramAsset = "ultrasharp-4x.param",
        binAsset = "ultrasharp-4x.bin",
        license = "CC-BY-NC-SA-4.0",
        description = "4x-UltraSharp (Kim2091) — bordas e arestas mais nítidas; pode exagerar (halo). Melhor p/ metal e pedra talhada.",
    ),
    UpscaleModel(
        id = "remacri",
        label = "Remacri",
        paramAsset = "remacri-4x.param",
        binAsset = "remacri-4x.bin",
        license = "CC-BY-NC-SA-4.0",
        description = "4x_foolhardy_Remacri — natural, pouco halo. Melhor p/ madeira, pedra e vegetação.",
    ),
    UpscaleModel(
        id = "x4v3",
        label = "x4v3 (rápido)",
        paramAsset = "realesr-general-x4v3.param",
        binAsset = "realesr-general-x4v3.bin",
        license = "BSD-3-Clause",
        description = "Real-ESRGAN general-x4v3 — modelo leve oficial (~1,2 M params); mais rápido, mais fiel e suave. É o modelo do 2x.",
    ),
    UpscaleModel(
        id = "siax",
        label = "Siax (jogo)",
        paramAsset = "siax-4x.param",
        binAsset = "siax-4x.bin",
        license = "WTFPL",
        description = "4x NMKD Siax — feito para arte digital e assets de jogo; nitidez forte com menos halo que o UltraSharp. Licença livre total.",
    ),
    UpscaleModel(
        id = "realesrnet",
        label = "RealESRNet (fiel)",
        paramAsset = "realesrnet-x4plus.param",
        binAsset = "realesrnet-x4plus.bin",
        license = "BSD-3-Clause",
        description = "RealESRNet x4plus — sem GAN: o mais fiel ao original, não inventa textura. Menos distorção, detalhe mais suave.",
    ),
    UpscaleModel(
        id = "nomos8ksc",
        label = "Nomos8kSC (foto)",
        paramAsset = "nomos8ksc-4x.param",
        binAsset = "nomos8ksc-4x.bin",
        license = "CC-BY-4.0",
        description = "4xNomos8kSC (Phhofm) — detalhe fotográfico máximo em fontes limpas. Bom p/ pedra, madeira e metal realistas.",
    ),
    UpscaleModel(
        id = "hfa2k",
        label = "HFA2k (anime)",
        paramAsset = "hfa2k-4x.param",
        binAsset = "hfa2k-4x.bin",
        license = "CC-BY-4.0",
        description = "4xHFA2k (Phhofm) — anime e ilustração com alta fidelidade; limpa compressão sem exagerar as linhas.",
    ),
    UpscaleModel(
        id = "animevideov3",
        label = "AnimeVideo (leve)",
        paramAsset = "animevideov3-x4.param",
        binAsset = "animevideov3-x4.bin",
        license = "BSD-3-Clause",
        description = "realesr-animevideov3 x4 — modelo leve oficial para desenho e vídeo de anime; linhas limpas e rápido.",
    ),
)

/** Modelo padrão (x4plus, o da Fase 0). */
val DEFAULT_MODEL: UpscaleModel = UPSCALE_MODELS[0]

/**
 * Modelo rápido (general-x4v3): ~14x menos parâmetros que os RRDB
 * (1,2 M vs 16,7 M). É ele que roda o 2x — ver [modelForScale].
 */
val FAST_MODEL: UpscaleModel = UPSCALE_MODELS.first { it.id == "x4v3" }

fun modelById(id: String?): UpscaleModel? =
    UPSCALE_MODELS.firstOrNull { it.id == id }

/**
 * Modelo efetivo para uma ampliação.
 *
 * 2x usa SEMPRE o modelo rápido (general-x4v3): o 2x de antes rodava
 * a inferência 4x completa do modelo escolhido e depois reduzia para
 * 2x — ou seja, custava o mesmo que o 4x. Com o modelo leve, o 2x
 * fica claramente mais rápido que o 4x no mesmo aparelho. O 4x usa o
 * modelo escolhido na tela.
 *
 * Não existe modelo 2x de verdade viável para texturas de jogo na
 * família Real-ESRGAN com NCNN oficial: o único 2x oficial é o
 * realesr-animevideov3-x2, treinado para vídeo de anime (domínio
 * errado — suavizaria pedra/madeira/metal) e exigiria parametrizar a
 * escala no motor nativo (kScale é 4 em todo o pipeline). Avaliado e
 * descartado nesta fase; ver FASE2.md.
 */
fun modelForScale(scale: Int, selected: UpscaleModel): UpscaleModel =
    if (scale == 2) FAST_MODEL else selected

/**
 * Modo Recomendado (combinado): roda o Remacri e o UltraSharp na
 * mesma textura e mistura as duas saídas meio a meio. O UltraSharp
 * sozinho é o mais nítido, mas pode criar halo (distorção de borda);
 * o Remacri sozinho é o mais natural. A mistura fica com a maior
 * parte da nitidez e metade do halo: resolução e nitidez sem
 * distorcer, no estilo das combinações do Cupscale. Custa o dobro
 * do tempo (duas inferências) e vale para o 4x; o 2x continua no
 * modelo rápido.
 */
val RECOMMENDED_PAIR: List<UpscaleModel> = listOf(
    UPSCALE_MODELS.first { it.id == "remacri" },
    UPSCALE_MODELS.first { it.id == "ultrasharp" },
)

/** Rótulo do modo Recomendado na tela e nos relatórios. */
const val RECOMMENDED_LABEL = "Recomendado"

/** Descrição do modo Recomendado mostrada na tela. */
const val RECOMMENDED_DESCRIPTION =
    "Recomendado: combina Remacri + UltraSharp (mistura meio a meio). " +
        "Nitidez sem distorcer, com metade do halo do UltraSharp sozinho. " +
        "Leva o dobro do tempo (roda os dois modelos)."
