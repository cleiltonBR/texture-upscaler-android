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
 * - NMKD Siax e Superscale SP: WTFPL (uso livre total).
 * - Nomos8kSC, HFA2k e família LSDIR (Phhofm): CC-BY-4.0 —
 *   comercial com crédito.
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
    /**
     * Modelo personalizado importado pelo usuário: caminho do .param
     * no armazenamento interno (null nos embutidos, que vivem em
     * assets). Ver [CustomModels].
     */
    val customParamPath: String? = null,
    /** Caminho do .bin do modelo personalizado (null nos embutidos). */
    val customBinPath: String? = null,
) {
    /** true quando é modelo importado pelo usuário. */
    val isCustom: Boolean get() = customParamPath != null
}

/** Todos os modelos, na ordem da tela. O primeiro é o padrão. */
val UPSCALE_MODELS: List<UpscaleModel> = listOf(
    UpscaleModel(
        id = "x4plus",
        label = "x4plus (padrão)",
        paramAsset = "realesrgan-x4plus.param",
        binAsset = "realesrgan-x4plus.bin",
        license = "BSD-3-Clause",
        description = "Real-ESRGAN x4plus — equilíbrio geral. Positivo: detalhe bom sem exagero. Efeito colateral: pode lavar um pouco textura de jogo e criar artefato em imagem muito comprimida.",
    ),
    UpscaleModel(
        id = "ultrasharp",
        label = "UltraSharp",
        paramAsset = "ultrasharp-4x.param",
        binAsset = "ultrasharp-4x.bin",
        license = "CC-BY-NC-SA-4.0",
        description = "4x-UltraSharp (Kim2091) — o mais nítido. Positivo: bordas e arestas muito definidas, ótimo p/ metal e pedra talhada. Efeito colateral: halo nas bordas e textura inventada onde não havia.",
    ),
    UpscaleModel(
        id = "remacri",
        label = "Remacri",
        paramAsset = "remacri-4x.param",
        binAsset = "remacri-4x.bin",
        license = "CC-BY-NC-SA-4.0",
        description = "4x_foolhardy_Remacri — o mais natural. Positivo: pouco halo, bom p/ madeira, pedra e vegetação. Efeito colateral: menos nitidez que os modelos de detalhe, pode parecer lavado de perto.",
    ),
    UpscaleModel(
        id = "x4v3",
        label = "x4v3 (rápido)",
        paramAsset = "realesr-general-x4v3.param",
        binAsset = "realesr-general-x4v3.bin",
        license = "BSD-3-Clause",
        description = "Real-ESRGAN general-x4v3 — modelo leve e rápido, é o do 2x. Positivo: velocidade e fidelidade. Efeito colateral: detalhe suave, o que mais lava dos modelos.",
    ),
    UpscaleModel(
        id = "siax",
        label = "Siax (jogo)",
        paramAsset = "siax-4x.param",
        binAsset = "siax-4x.bin",
        license = "WTFPL",
        description = "4x NMKD Siax — feito para arte digital e asset de jogo. Positivo: nitidez forte com menos halo que o UltraSharp. Efeito colateral: pode endurecer textura fotográfica e inventar detalhe em área lisa.",
    ),
    UpscaleModel(
        id = "realesrnet",
        label = "RealESRNet (fiel)",
        paramAsset = "realesrnet-x4plus.param",
        binAsset = "realesrnet-x4plus.bin",
        license = "BSD-3-Clause",
        description = "RealESRNet x4plus — sem GAN, o mais fiel ao original. Positivo: não inventa textura, zero distorção. Efeito colateral: detalhe suave, resultado lavado perto da câmera.",
    ),
    UpscaleModel(
        id = "nomos8ksc",
        label = "Nomos8kSC (foto)",
        paramAsset = "nomos8ksc-4x.param",
        binAsset = "nomos8ksc-4x.bin",
        license = "CC-BY-4.0",
        description = "4xNomos8kSC (Phhofm) — detalhe fotográfico em fonte limpa. Positivo: grão realista em pedra, madeira e metal. Efeito colateral: em textura simples pode criar grão onde era liso.",
    ),
    UpscaleModel(
        id = "hfa2k",
        label = "HFA2k (anime)",
        paramAsset = "hfa2k-4x.param",
        binAsset = "hfa2k-4x.bin",
        license = "CC-BY-4.0",
        description = "4xHFA2k (Phhofm) — anime e ilustração. Positivo: linhas limpas sem exagerar. Efeito colateral: em textura realista suaviza demais, perde o grão.",
    ),
    UpscaleModel(
        id = "animevideov3",
        label = "AnimeVideo (leve)",
        paramAsset = "animevideov3-x4.param",
        binAsset = "animevideov3-x4.bin",
        license = "BSD-3-Clause",
        description = "realesr-animevideov3 x4 — leve, para desenho e vídeo de anime. Positivo: rápido e linhas limpas. Efeito colateral: fora de desenho, lava o detalhe.",
    ),
    UpscaleModel(
        id = "superscale",
        label = "Superscale SP (detalhe)",
        paramAsset = "superscale-sp-4x.param",
        binAsset = "superscale-sp-4x.bin",
        license = "WTFPL",
        description = "4x NMKD Superscale SP — irmão mais forte do Siax, para arte e textura de jogo. Positivo: detalhe e nitidez bem acima do Siax, bem menos lavado. Efeito colateral: em textura muito comprimida pode inventar detalhe onde não havia.",
    ),
    UpscaleModel(
        id = "lsdirplusc",
        label = "LSDIRplusC (realista)",
        paramAsset = "lsdirplusc-4x.param",
        binAsset = "lsdirplusc-4x.bin",
        license = "CC-BY-4.0",
        description = "4xLSDIRplusC (Phhofm) — treinado em foto real, o mais realista para textura perto da câmera. Positivo: riqueza de detalhe fotográfico, grão de verdade em pedra, madeira e metal. Efeito colateral: em textura muito simples pode criar grão onde era liso.",
    ),
    UpscaleModel(
        id = "lsdir",
        label = "LSDIR (equilíbrio)",
        paramAsset = "lsdir-4x.param",
        binAsset = "lsdir-4x.bin",
        license = "CC-BY-4.0",
        description = "4xLSDIR (Phhofm) — detalhe fotográfico equilibrado. Positivo: riqueza de detalhe com menos exagero que o plusC. Efeito colateral: um pouco menos nítido que o plusC de perto.",
    ),
    UpscaleModel(
        id = "lsdircompact",
        label = "LSDIR Compact (rápido)",
        paramAsset = "lsdircompact-4x.param",
        binAsset = "lsdircompact-4x.bin",
        license = "CC-BY-4.0",
        description = "4xLSDIRCompactC3 (Phhofm) — modelo leve da família LSDIR. Positivo: muito rápido para lote grande, detalhe melhor que o x4v3. Efeito colateral: abaixo dos modelos grandes, pode lavar textura visível.",
    ),
    UpscaleModel(
        id = "ultramix",
        label = "UltraMix Balanced (mista)",
        paramAsset = "ultramix-balanced-4x.param",
        binAsset = "ultramix-balanced-4x.bin",
        license = "CC-BY-NC-SA-4.0",
        description = "4x UltraMix Balanced — mistura de modelos num só, para textura mista. Positivo: um modelo só resolve quase tudo, nitidez com naturalidade. Efeito colateral: em textura muito específica perde para o modelo especializado dela.",
    ),
    UpscaleModel(
        id = "hdcube3",
        label = "HDcube 3 (console antigo)",
        paramAsset = "hdcube3-4x.param",
        binAsset = "hdcube3-4x.bin",
        license = "CC-BY-NC-SA-4.0",
        description = "4xHDcube 3 (Venomalia) — treinado em textura de GameCube/Wii, serve p/ Xbox e PS2 da época. Positivo: remove compressão DXT, erro de paleta e dithering, saída limpa e clara. Efeito colateral: estilização forte, pode mudar um pouco a cor e suavizar grão fino.",
    ),
    UpscaleModel(
        id = "hdcube4compact",
        label = "HDcube 4 Compact (rápido)",
        paramAsset = "hdcube4compact-4x.param",
        binAsset = "hdcube4compact-4x.bin",
        license = "CC-BY-NC-SA-4.0",
        description = "4xHDcube 4 Compact (Venomalia) — versão leve da família HDcube. Positivo: muito rápido com nitidez acima dos compactos comuns e limpeza de artefato de console. Efeito colateral: detalhe abaixo do HDcube 3 de perto.",
    ),
    UpscaleModel(
        id = "bsrgan",
        label = "BSRGAN (restauração fiel)",
        paramAsset = "bsrgan-4x.param",
        binAsset = "bsrgan-4x.bin",
        license = "Apache-2.0",
        description = "BSRGAN — restauração de imagem degradada. Positivo: cores fiéis e o menos grão inventado de todos, recupera textura ruim sem inventar detalhe. Efeito colateral: lava detalhe fino, tipo linha e ícone pequeno.",
    ),
    UpscaleModel(
        id = "realsr",
        label = "RealSR (grão forte)",
        paramAsset = "realsr-4x.param",
        binAsset = "realsr-4x.bin",
        license = "Apache-2.0",
        description = "RealSR DF2K_JPEG — focado em imagem comprimida. Positivo: segura e inventa grão forte, detalhe acima do LSDIRplusC. Efeito colateral: segura também o defeito, artefato de compressão pode virar detalhe.",
    ),
    UpscaleModel(
        id = "realisticrescaler",
        label = "RealisticRescaler (fotográfico)",
        paramAsset = "realisticrescaler-4x.param",
        binAsset = "realisticrescaler-4x.bin",
        license = "WTFPL",
        description = "4x RealisticRescaler — textura realista fotográfica. Positivo: grão forte e realista, acima do LSDIRplusC em nitidez. Efeito colateral: tende a inventar detalhe e pode mudar um pouco a cor.",
    ),
    UpscaleModel(
        id = "pbrify",
        label = "PBRify (textura de jogo)",
        paramAsset = "pbrify-span-4x.param",
        binAsset = "pbrify-span-4x.bin",
        license = "CC0",
        description = "4x-PBRify SPAN (Kim2091) — feito só para textura de jogo, o do pacote do Big Red One. Positivo: maior nitidez dos modelos leves, limpa compressão DDS e halo, muito rápido. Efeito colateral: grão forte pode exagerar em textura simples ou lisa.",
    ),
)/** Modelo padrão (x4plus, o da Fase 0). */
val DEFAULT_MODEL: UpscaleModel = UPSCALE_MODELS[0]

/**
 * Modelo rápido (general-x4v3): ~14x menos parâmetros que os RRDB
 * (1,2 M vs 16,7 M). É ele que roda o 2x — ver [modelForScale].
 */
val FAST_MODEL: UpscaleModel = UPSCALE_MODELS.first { it.id == "x4v3" }

/**
 * Modelo embutido pelo id. Para incluir os personalizados importados
 * (que vivem em disco), use [CustomModels.byId].
 */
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