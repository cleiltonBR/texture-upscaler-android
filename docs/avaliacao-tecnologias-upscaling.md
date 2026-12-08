# Avaliação de tecnologias de upscaling viáveis em NCNN/Vulkan no Android

**Projeto:** upscaler-android (app Android ARM64 — Red Magic 11 Air / Android 16 / 16 GB;
aparelho intermediário de referência: Snapdragon 8 Gen 2 / 8 GB; motor NCNN+Vulkan, FP16,
tile adaptativo 512/256 px; texturas de jogos: pedra, madeira, metal, vegetação, recortes com alfa)
**Data:** 2026-12-07
**Status:** pesquisa — nenhuma medição em aparelho foi feita; nenhum número de tempo/memória
neste documento é medição no Red Magic. Números de ms citados são de fontes publicadas, em
outro runtime/hardware, e estão marcados como tal.

## Resumo executivo

- **A Fase 0 continua com Real-ESRGAN x4plus como base. Não há troca.** Nenhum candidato
  pesquisado combina (a) evidência concreta de conversão NCNN funcional, (b) referência
  funcionando em Android e (c) ganho de realismo comprovado para texturas de jogos a ponto de
  justificar trocar a base agora. O x4plus é o único modelo com release NCNN oficial, uso
  consolidado em Android e custo conhecido.
- **A melhor evolução de realismo para texturas de jogos, em ordem de entrada:**
  1. **Fase 2 — pacote de modelos RRDB drop-in (custo zero de conversão):** 4x-UltraSharp
     (nitidez/bordas) e 4x_foolhardy_Remacri (natural, sem halo) — mesma arquitetura RRDB do
     x4plus, mesmos 16,7 M de parâmetros, conversão NCNN já feita (chaiNNer/Upscayl). Ganho
     real de realismo percebido por tipo de textura, sem tocar no motor.
  2. **Fase 3 — FDAT (Fast Dual Attention Transformer):** o único transformer com conversão
     NCNN **comprovada com zero fallback para CPU em Vulkan** (repositório
     `mangajanai-illustrationjanai-ncnn-vulkan`, ncnn 1.0.20261020 — a mesma versão já
     fixada no projeto). É o caminho de upgrade arquitetural real. Ressalva: os pesos
     disponíveis são treinados para ilustração/anime (IllustrationJaNai V3, variantes
     denoise/detail), não para texturas de jogos — antes de adotar, validar nos tiles de
     referência do projeto e avaliar fine-tuning.
  3. **Fase 3 (rápido/leve) — Real-ESRGAN general-x4v3 e SPAN:** x4v3 (~1,2 M params, 3,5 MB
     FP16, NCNN oficial) e SPAN (~0,4 M params, vencedor NTIRE 2024 efficient SR, NCNN
     comprovado) como modos rápido/2x. São PSNR-orientados (não GAN): mais fiéis ao original,
     menos "detalhe inventado" — bons para texturas limpas, piores para textura degradada.
- **Fora do NCNN/Android no momento (Fase 5, pesquisa):** SwinIR, HAT/RealHAT-GAN, DAT
  oficial, DAT2/Nomos2, SRFormer e OmniSR não têm evidência de conversão NCNN funcional
  encontrada (SwinIR: o chaiNNer registra explicitamente que o NCNN não suporta todas as
  operações; HAT era "próxima arquitetura" sem ETA em 2022 e segue sem referência NCNN).
  São pesados (HAT 20,7 M params; SwinIR-M 11,9 M / 788,6 GFLOPs) e, no caso do HAT, com
  pesos de 85–170 MB. Difusão (SUPIR, SeedVR2 — 3 B de parâmetros, 3,4–16,5 GB) é inviável
  em NCNN/Android e fica fora do escopo.
- **Real-CUGAN** tem NCNN oficial e app Android de referência, mas é especializado em
  anime — só entra como modelo de nicho (jogos cel-shaded/cartoon), não como base.

## Nota metodológica sobre FLOPs e tempos

Os FLOPs publicados usam **tamanhos de entrada diferentes** (ex.: DAT a 512×512 de saída;
SwinIR a 256×256 de entrada; HAT varia entre 512,7 GFLOPs e 1.402,7 GFLOPs conforme a
tabela/fonte). **Não são comparáveis diretamente.** Na tabela abaixo, use a coluna
"Custo relativo" (qualitativa, derivada de nº de parâmetros + FLOPs publicados) como
comparador, e trate os FLOPs como ordem de grandeza com a entrada indicada quando conhecida.
Tempos em ms aparecem apenas quando publicados, com runtime/hardware explicitados — nunca
como estimativa para o Red Magic.

## Tabela comparativa — realismo × viabilidade × adequação a texturas de jogos

Legenda — Realismo: ★★★★★ = melhor realismo percebido para textura de jogo degradada
(GAN/real-world); ★★ = fiel, mas sem invenção de detalhe (PSNR/bicúbico).
Viabilidade: ● = NCNN oficial ou conversão comprovada com zero fallback; ◐ = conversão
plausível, sem referência funcional encontrada; ○ = sem evidência / bloqueado conhecido.
Custo relativo: qualitativo, 1,0× = x4plus.

| Modelo | Arquitetura / params | Tamanho do modelo | FLOPs (publicado) | Realismo p/ textura de jogo | Viabilidade NCNN/Android | Adequação a texturas de jogos |
|---|---|---|---|---|---|---|
| **Real-ESRGAN x4plus** (base Fase 0) | RRDBNet GAN, 16,7 M | 33,4 MB FP16 (.bin NCNN); 63,9 MB FP32 | ~35 GFLOPs (tabela comparativa, entrada n/e) | ★★★★☆ — referência de real-world, bom equilíbrio detalhe/artefato | ● oficial (realesrgan-ncnn-vulkan v0.2.5.0); Android consolidado (RealSR-NCNN-Android, Upscayl) | ★★★★★ — o melhor equilíbrio provado p/ pedra/madeira/metal/vegetação |
| **RealESRNet x4plus** | RRDBNet (L1, sem GAN), 16,7 M | ~33 MB FP16 NCNN | ~35 GFLOPs | ★★★☆☆ — mais fiel, menos detalhe inventado | ● oficial NCNN | ★★★★☆ — alternativa "fiel" ao x4plus quando o GAN exagera |
| **realesr-general-x4v3** | SRVGGNetCompact, ~1,2 M | 3,5 MB FP16 | n/p | ★★★☆☆ — bom p/ cenas gerais, mais suave que x4plus | ● oficial NCNN | ★★★☆☆ — modo rápido/leve; bom p/ lote grande e aparelho intermediário |
| **4x-UltraSharp** | RRDB GAN, ~16,7 M | ~67 MB FP32 (.pth) | ~35 GFLOPs | ★★★★★ p/ bordas/texto; tende a over-sharpen | ● NCNN via chaiNNer/Upscayl (ultrasharp-4x.param/.bin) | ★★★★★ — melhor p/ textura com aresta dura (metal, pedra talhada); atenção a halo |
| **4x_foolhardy_Remacri** | RRDB GAN, ~16,7 M | ~67 MB FP32 (.pth) | ~35 GFLOPs | ★★★★★ — natural, pouco halo, sem aspecto "plástico" | ● NCNN via chaiNNer/Upscayl | ★★★★★ — melhor p/ textura orgânica (madeira, pedra, vegetação); o mais "realista" do pacote RRDB |
| **ESRGAN_4x** (comunidade) | RRDB GAN, ~16,7 M | ~67 MB FP32 (.pth) | ~35 GFLOPs | ★★★★☆ | ● NCNN via chaiNNer; conversões NCNN com zero fallback (mangajanai) | ★★★★☆ — base clássica; abaixo de UltraSharp/Remacri em realismo percebido |
| **SPAN** (x4, ch48) | CNN + atenção sem parâmetros, ~0,4 M | 18 MB FP32 (.pth) | n/p (baixo; NTIRE 2024 efficient SR, 1º lugar geral e em runtime) | ★★☆☆☆ — treinado p/ bicúbico limpo (PSNR), não inventa detalhe | ● NCNN comprovado (span-ncnn-py; mangajanai, zero fallback) | ★★★☆☆ — excelente p/ textura limpa e modo rápido; fraco p/ textura degradada/comprimida |
| **Real-CUGAN** (2x/3x/4x) | CUNet (Waifu2x), n/p | n/p (pequeno) | n/p | ★★☆☆☆ p/ foto/textura real; ★★★★☆ p/ anime | ● oficial (nihui/realcugan-ncnn-vulkan) + lib Android (akari39) | ★★☆☆☆ geral; ★★★★☆ só p/ jogos cel-shaded/cartoon |
| **FDAT** (M/XL, 4x e 2x) | Transformer de atenção dual (derivado leve do DAT), n/p | n/p | n/p | ★★★★☆ (estimativa qualitativa — pesos IllustrationJaNai são p/ ilustração; não medido em textura de jogo) | ● **NCNN comprovado, zero fallback Vulkan** (mangajanai, ncnn 1.0.20261020, SDPA/LayerNorm/Reorg); exige alinhamento de entrada (4x: H,W % 8; 2x: % 16) e reconstrução PyTorch com ops Vulkan-nativas | ★★★★☆ potencial — melhor candidato a upgrade transformer; **validar nos tiles de referência antes de adotar** |
| **DAT / DAT-light** | Transformer dual, 14,8 M / 0,57 M | ~60 MB FP32 (DAT) / ~2,3 MB (light, estimado por params) | 275,75 GFLOPs (DAT, saída 3×512×512); 49,69 GFLOPs (light, saída 3×1280×720) | ★★★☆☆ — PSNR-orientado (bicúbico); DAT-light 26,64 dB Urban100 ×4 | ◐ sem evidência direta de NCNN p/ o DAT oficial (FDAT, derivado, converte) | ★★★☆☆ — qualidade clássica alta, mas sem treino real-world; precisaria fine-tuning p/ textura degradada |
| **DAT2 / 4xNomos2_hq_dat2** | DAT2, 11,2 M | 54,8 MB FP16 (ONNX) | 26.244 GFLOPs por megapixel de entrada (bigger.pics) | ★★★★☆ p/ fotografia limpa; treinado em entrada não degradada | ◐ ONNX existe; sem evidência de NCNN | ★★★☆☆ — bom p/ textura limpa; não treinado p/ degradação de jogo |
| **SwinIR** (M / light) | Swin Transformer, 11,9 M / ~0,9 M | ~110 MB ONNX (real-SR ×4); ~45 MB (denoising) | 788,6 GFLOPs (M, entrada LR 256×256); light ~65 GFLOPs | ★★★★☆ — SOTA em PSNR; variante real-SR GAN (BSRGAN) existe | ○ **sem evidência de NCNN** — chaiNNer (2022): "doesn't support conversion to NCNN, as NCNN does not support all the operations"; ONNX existe (shape fixo, janela 8×8) | ★★★☆☆ — qualidade alta, mas inviável no motor atual; candidato a restauração 1x (Fase 5) via outro runtime |
| **HAT / RealHAT-GAN** | Hybrid Attention Transformer, 20,7 M (HAT); RealHAT-GAN ~42 M (por tamanho de arquivo) | 85,1 MB FP32 (HAT-4x.pth); 170 MB FP32 (RealHAT-GAN-4x.pth) | 512,7 GFLOPs (tabela MDPI) a 1.402,7 GFLOPs (outra tabela) — entrada varia por fonte | ★★★★★ — SOTA de qualidade perceptual; RealHAT-GAN treinado com degradações Real-ESRGAN | ○ sem evidência de NCNN; chaiNNer listava HAT como "próxima arquitetura, sem ETA" (2022) | ★★★★★ em qualidade, ★☆☆☆☆ em viabilidade — fora do NCNN/Android; referência de teto de qualidade |
| **SRFormer** (light) | Permuted self-attention, 10,5 M / 0,87 M (light) | n/p | 697,3 GFLOPs (10,5 M); 62,8 GFLOPs (light, ×4) | ★★★★☆ — supera SwinIR em PSNR com menos params; variante real-world (treino Real-ESRGAN) existe | ◐ sem evidência de NCNN | ★★★☆☆ — leve é interessante, mas sem rota de conversão provada |
| **OmniSR** | Omni self-attention, 0,79 M | n/p | 50,9 GFLOPs (×4) | ★★★☆☆ — melhor PSNR leve que SwinIR-light (+0,48 dB Urban100 ×4) | ◐ sem evidência de NCNN | ★★★☆☆ — eficiente, mas sem rota de conversão provada |
| **Difusão (SUPIR, SeedVR2, DiffBIR, StableSR)** | Difusão (SDXL / DiT), ~3 B (SeedVR2) | 3,4–16,5 GB (SeedVR2) | n/p (ordens acima de GAN) | ★★★★★ — inventa detalhe plausível, melhor realismo absoluto | ○ inviável em NCNN/Android | ★☆☆☆☆ no aparelho; só como referência/servidor (Fase 5) |

n/p = não publicado nas fontes consultadas; n/e = não especificado na fonte.

## Fichas por tecnologia

### Real-ESRGAN x4plus — base da Fase 0 (manter)
- Arquitetura: RRDBNet (Residual-in-Residual Dense Block), GAN, treinada com pipeline de
  degradação sintética de alta ordem (blur, ruído, JPEG, resize, 2ª ordem).
- 16,7 M de parâmetros; 33,4 MB em FP16 no par `.param`/`.bin` NCNN oficial
  (release v0.2.5.0); 63,9 MB em FP32. Licença BSD-3-Clause.
- NCNN: **oficial** — `realesrgan-ncnn-vulkan` (xinntao), com tiling e suporte a alfa no
  executável de referência. Uso consolidado em Android (RealSR-NCNN-Android, Upscayl).
- Referência de desempenho publicada (outro runtime — **não usar como estimativa p/ o app**):
  Qualcomm AI Hub mede o x4plus em NPU/QNN a 128×128: 106 ms no Snapdragon 8 Gen 1
  (float, QNN), 49 ms no 8 Gen 3. São números NPU, não NCNN/Vulkan — servem apenas como
  ordem de grandeza da arquitetura em silício Snapdragon.
- Adequação: melhor equilíbrio provado entre detalhe, artefato e custo para pedra, madeira,
  metal e vegetação. Limitação conhecida: pode gerar textura "plástica"/oversharpen em
  algumas superfícies — é exatamente o que Remacri/UltraSharp mitigam na Fase 2.

### RealESRNet x4plus — variante fiel (Fase 2, opcional)
- Mesmo RRDBNet, treinada só com L1 (sem GAN): mais fiel ao original, menos detalhe
  inventado. NCNN oficial, mesmo custo do x4plus. Útil como modo "fiel" quando o GAN
  exagera (ex.: textura com padrão regular que o GAN distorce).

### realesr-general-x4v3 — modo rápido/leve (Fase 2)
- SRVGGNetCompact, ~1,2 M de parâmetros, 3,5 MB FP16. NCNN oficial
  (realesr-general-x4v3 no release do Real-ESRGAN-ncnn-vulkan). Opção `--dn` (denoising
  strength) equilibra ruído × suavização.
- Referência publicada (outro runtime): ~1 ms a 128×128 no Pixel 8a via LiteRT/GPU
  (211/211 nós na GPU) — número LiteRT, não NCNN; indica apenas que o grafo é leve.
- Adequação: o modelo leve oficial; ideal para lote grande e para o aparelho intermediário
  (8 GB), com perda de realismo aceitável.

### 4x-UltraSharp e 4x_foolhardy_Remacri — pacote RRDB, Fase 2 (recomendado)
- RRDB (~16,7 M params, ~67 MB FP32 `.pth`), fine-tunes comunitários do ESRGAN listados
  no OpenModelDB. Conversão NCNN já feita e distribuída (chaiNNer; Upscayl embarca
  `ultrasharp-4x.param/.bin`).
- UltraSharp: nítido, ótimo em aresta dura e texto; tende a over-sharpen/halo.
- Remacri: mais suave e natural, mínimo halo — o mais "realista" do trio RRDB para
  superfícies orgânicas; referência de uso em textura de jogo (ex.: pacote "Detailed" do
  OpenTPW usa UltraSharp; Remacri é o favorito comunitário p/ textura natural).
- **Licenças — atenção:** UltraSharp é CC-BY-NC-SA-4.0 (não comercial, share-alike,
  crédito obrigatório); Remacri é rotulado "Non-Commercial" no Upscayl — **confirmar a
  licença exata no OpenModelDB antes de redistribuir** qualquer pacote construído com
  eles. Uso local pessoal não é o problema; distribuição é.
- Custo idêntico ao x4plus: troca de pesos, zero risco de conversão, zero mudança no motor.

### ESRGAN_4x (comunidade) — Fase 2 (opcional)
- RRDB clássico (~16,7 M). Conversões NCNN com zero fallback Vulkan existem (mangajanai:
  7 modelos ESRGAN_4x). Serve como referência, mas UltraSharp/Remacri são superiores em
  realismo percebido para o mesmo custo.

### SPAN — modo rápido 2x/4x, Fase 2 ou 3
- Swift Parameter-free Attention Network (CVPRW 2024, **1º lugar geral e em runtime no
  NTIRE 2024 efficient SR**). ~0,4 M de parâmetros (variante ch48, 6 blocos), 18 MB FP32.
  Atenção sem parâmetros (sigmoid − 0,5) + conv 3×3 re-parametrizada + pixel-shuffle.
  Licença Apache-2.0 (código e pesos).
- NCNN: **comprovado** — `span-ncnn-py` (PyPI, baseado no realesrgan-ncnn-vulkan) e
  conversão mangajanai com zero fallback Vulkan (ops: BinaryOp, Concat, Convolution,
  PixelShuffle, Sigmoid, Split, Swish). Aceita qualquer H,W (sem alinhamento).
- Limitação: treinado para degradação bicúbica limpa, objetivo PSNR — não inventa detalhe
  e não lida bem com textura degradada/comprimida. É o "modo rápido e fiel", não o "modo
  realista". Bom para 2x e para texturas limpas.

### Real-CUGAN — nicho anime, Fase 2 (opcional)
- Real Cascade U-Nets (mesma arquitetura do Waifu2x-CUNet), treinado em dataset de anime
  em escala de milhões. 2x/3x/4x, níveis de denoise −1 a 3, modo conservador, parâmetro
  alfa de intensidade. Licença MIT.
- NCNN: **oficial** (nihui/realcugan-ncnn-vulkan) e biblioteca Android pronta
  (akari39/RealCUGAN-ncnn-Android, JitPack, Kotlin + JNI + Vulkan).
- Adequação: só para jogos cel-shaded/cartoon/anime. Para textura realista (pedra/madeira)
  é a escolha errada — suaviza e "anime-iza" o material.

### FDAT — upgrade transformer, Fase 3 (recomendado, com validação)
- Fast Dual Attention Transformer (stinkybread): derivado leve do DAT — atenção espacial
  por janela (SDPA) + atenção de canal por cosseno (L2-normalizada), projetado para
  deployment eficiente. Licença MIT (FDAT-Models, Vaibhav Bhat, 2025).
- NCNN: **a evidência mais forte entre os transformers** — o repositório
  `GuptaAman777/mangajanai-illustrationjanai-ncnn-vulkan` (nov/2026) converte 6 modelos
  FDAT (M/XL, 4x e 2x) para NCNN FP16 com **zero CPU layer fallbacks**
  (`support_vulkan = True` em todas as camadas), verificado em CPU, Vulkan FP32 e Vulkan
  FP16, com scripts reprodutíveis (`scripts/convert_fdat.py`, `verify_all.py`). Usa
  **ncnn 1.0.20261020 e pnnx 20261020 — exatamente a versão já fixada no projeto**
  (`app/src/main/cpp/ncnn/ncnn-20261020-android-vulkan`).
- Detalhes práticos da conversão: reconstrução da rede em PyTorch com tensores ≤ 4D e
  ops Vulkan-nativas (Conv2d 1×1 no lugar de MatMul, PixelUnshuffle/Shuffle + SDPA),
  escala 0,0625 em Q/K para evitar overflow FP16 (> 65504) em tiles grandes, e
  alinhamento de entrada obrigatório (4x: H,W múltiplos de 8; 2x: múltiplos de 16) —
  compatível com o tile adaptativo do projeto, desde que o padding respeite o múltiplo.
- **Ressalvas decisivas:** (1) nº de parâmetros e FLOPs do FDAT **não publicados** nas
  fontes consultadas — estimar pelo tamanho do `.bin` quando o modelo for baixado;
  (2) os pesos disponíveis (IllustrationJaNai V3, variantes denoise/detail, M e XL) são
  treinados para **ilustração/anime**, não para textura de jogo — o ganho de realismo em
  pedra/madeira/metal é hipótese a validar nos tiles de referência do projeto, não fato;
  (3) o repositório de conversão é recente (nov/2026) e pequeno — validar a saída contra
  ONNX Runtime antes de confiar.
- Por que é o melhor candidato a upgrade: é o único transformer que une atenção espacial +
  canal (o que dá coerência de textura em longo alcance — veios de madeira, juntas de
  pedra) com conversão NCNN demonstrada na versão exata do NCNN do projeto.

### DAT / DAT-light — Fase 3 (alternativa ao FDAT, mais trabalho)
- Dual Aggregation Transformer (ICCV 2023, XPixelGroup-adjacent): alterna atenção espacial
  e de canal entre blocos, com AIM e SGFN. DAT 14,8 M / 275,75 GFLOPs (saída 3×512×512);
  DAT-S 11,21 M / 203,34 GFLOPs; DAT-2 11,21 M / 216,93 GFLOPs; DAT-light 573 K /
  49,69 GFLOPs (saída 3×1280×720). PSNR Urban100 ×4: DAT 27,87 dB; DAT-light 26,64 dB.
  Licença Apache-2.0.
- NCNN: **sem evidência direta** para o DAT oficial. O FDAT é o derivado que converte;
  converter o DAT oficial exigiria o mesmo trabalho de reconstrução (SDPA, LayerNorm,
  Reorg) e validação. DAT-light (573 K) é atraente no papel para o aparelho intermediário,
  mas sem referência NCNN é aposta, não plano.

### DAT2 / 4xNomos2_hq_dat2 — Fase 3 (observar)
- DAT2, 11,2 M de parâmetros, CC-BY-4.0, treinado no dataset Nomos v2 (6.000 imagens
  curadas) para entrada **não degradada** — qualidade de referência para fotografia limpa
  em 2024-2026 (4x-UltraSharpV2 é um retreino DAT2 do clássico). 26.244 GFLOPs por
  megapixel de entrada (bigger.pics); ONNX disponível (opset 17, entrada 128×128 com
  tiling). Sem evidência de NCNN. Útil se o projeto passar a tratar texturas limpas
  (sem compressão) — não é o caso principal de textura de jogo antiga.

### SwinIR — Fase 5 (restauração, outro runtime)
- Swin Transformer (ICCVW 2021): 11,9 M params (M), 788,6 GFLOPs (entrada LR 256×256);
  SwinIR-light ~0,9 M. Apache-2.0. Três tarefas: SR clássica/leve/real-world, denoising,
  redução de artefato JPEG. Variante real-SR GAN treinada com degradação BSRGAN
  (`003_realSR_BSRGAN_DFO_s64w8_SwinIR-M_x4_GAN`, ~110 MB em ONNX).
- NCNN: **bloqueado por evidência conhecida** — chaiNNer v0.12.0 (2022): "doesn't support
  conversion to NCNN, as NCNN does not support all the operations required for the
  architecture", e não foi encontrada referência posterior de conversão funcional.
  Exportações ONNX existem, mas de shape fixo (a atenção por janela é frágil com H/W
  dinâmico; exige tile 64×64/256×256). Também não suporta FP16 no chaiNNer.
- Adequação: qualidade alta, mas custo alto (0,539 s vs 0,180 s do RCAN numa 2080 Ti para
  256×256, no paper) e sem rota NCNN. Entra na Fase 5 apenas como restauração 1x
  (denoise/de-JPEG) via ONNX Runtime ou outro runtime — não no motor NCNN.

### HAT / RealHAT-GAN — Fase 5 (teto de qualidade, fora do aparelho)
- Hybrid Attention Transformer (CVPR 2023): atenção de canal + self-attention por janela
  16×16 + overlapping cross-attention. 20,7 M params; 512,7 GFLOPs (tabela MDPI) a
  1.402,7 GFLOPs (outra tabela — entrada diferente). PSNR 32,8+ dB (SOTA). Apache-2.0.
  RealHAT-GAN: mesma rede treinada com degradações Real-ESRGAN (melhor LPIPS entre os
  GANs real-world no paper); pesos 170 MB FP32.
- NCNN: **sem evidência**. O chaiNNer listava HAT como próxima arquitetura "sem ETA"
  em 2022; nada encontrado depois. Peso (85–170 MB) e custo o colocam fora do aparelho
  intermediário. Serve como teto de qualidade para comparação offline, não como modelo
  do app.

### SRFormer e OmniSR — observar (sem rota NCNN)
- SRFormer (ICCV 2023): permuted self-attention, 10,5 M / 697,3 GFLOPs; light 0,87 M /
  62,8 GFLOPs; supera SwinIR em PSNR com menos params; variante real-world treinada com
  degradações Real-ESRGAN existe. Licença a confirmar no repositório.
- OmniSR (CVPR 2023): omni self-attention, 0,79 M / 50,9 GFLOPs; +0,48 dB sobre
  SwinIR-light em Urban100 ×4 com 28% menos FLOPs. Licença a confirmar.
- Ambos: **sem evidência de conversão NCNN encontrada**. Interessantes como leves, mas
  sem rota provada não entram no roadmap — reavaliar se surgir conversão de referência.

### Difusão (SUPIR, SeedVR2, DiffBIR, StableSR, SeeSR) — fora de escopo
- Realismo absoluto maior (geram detalhe plausível novo), mas SeedVR2 tem 3 B de
  parâmetros e 3,4–16,5 GB por modelo; SUPIR é do tamanho do SDXL (vários GB). Não há
  runtime NCNN viável nem memória de aparelho para isso. Fase 5, no máximo, como
  processamento em servidor/PC — fora do app Android.

## Recomendação

**Melhor para texturas de jogos (neste projeto, nesta ordem):**

1. **Agora (Fase 0): Real-ESRGAN x4plus — manter.** Melhor equilíbrio provado entre
   realismo, custo e viabilidade. É a base certa.
2. **Fase 2: pacote RRDB drop-in — UltraSharp + Remacri (+ x4plus_anime_6B só se houver
   jogo cartoon, + general-x4v3 como modo rápido).** Ganho de realismo imediato, por tipo
   de textura (Remacri p/ orgânico, UltraSharp p/ aresta dura), sem tocar no motor.
   Critério de aceite: comparação cega nos tiles de referência do projeto
   (`models/realesrgan-x4plus/referencia_512.png` e demais) — adotar por material, não
   um único "vencedor".
3. **Fase 3: FDAT como upgrade transformer.** Passos: (a) baixar os `.param`/`.bin` FDAT
   do mangajanai ou reproduzir a conversão com `scripts/convert_fdat.py` na versão
   ncnn/pnnx 20261020 do projeto; (b) validar saída vs ONNX Runtime e vs x4plus nos
   tiles de referência (pedra, madeira, metal, vegetação, alfa); (c) se os pesos de
   ilustração degradarem textura de jogo, avaliar fine-tuning FDAT com degradações
   Real-ESRGAN em textura de jogo — só então decidir adoção. Se a validação falhar,
   o fallback é DAT-light via mesma receita de reconstrução.
4. **Fase 3 (paralelo): SPAN como modo rápido 2x/4x** para texturas limpas e para o
   aparelho intermediário.
5. **Fase 5: SwinIR (restauração 1x) e HAT (teto de qualidade)** apenas como pesquisa /
   comparação offline; difusão fora do app.

## Decisão sobre a Fase 0 — manter x4plus (sem troca)

**Decisão: a Fase 0 continua com Real-ESRGAN x4plus. Nenhuma troca de base.**

Evidência para a decisão:
- **x4plus é o único candidato com os três requisitos simultâneos:** release NCNN oficial
  (v0.2.5.0, `.param`/`.bin` FP16 de 33,4 MB), uso consolidado em Android
  (RealSR-NCNN-Android, Upscayl) e treino real-world (GAN + degradação de alta ordem)
  adequado a textura de jogo degradada.
- **FDAT**, o único transformer com NCNN comprovado, **não** justifica troca de base
  agora: (a) os pesos disponíveis são para ilustração/anime, não textura de jogo —
  o ganho em pedra/madeira/metal é hipótese não testada; (b) a referência de conversão
  é um repositório de nov/2026, pequeno, sem histórico em Android; (c) parâmetros e
  FLOPs não publicados — o custo real no aparelho é desconhecido. É candidato a Fase 3,
  não a base da Fase 0.
- **HAT e SwinIR** têm qualidade superior publicada, mas **zero evidência de conversão
  NCNN funcional** (e, no caso do SwinIR, evidência explícita de bloqueio). Trocar a
  base por eles seria trocar um motor que funciona por uma promessa.
- **UltraSharp/Remacri** são melhores que x4plus em realismo percebido por material,
  mas são **a mesma arquitetura e o mesmo custo** — são troca de pesos, não de base.
  Entram como pacote na Fase 2, sem invalidar nada da Fase 0 (o motor, o tiling e o
  tratamento de alfa são idênticos).
- **SPAN e general-x4v3** são mais leves e mais rápidos, mas PSNR-orientados: menos
  realismo em textura degradada que o x4plus. São modos, não base.

## Riscos

1. **Licenças de modelos comunitários:** UltraSharp (CC-BY-NC-SA-4.0) e Remacri
   (não comercial) **não podem ser redistribuídos comercialmente**; verificar a licença
   exata no OpenModelDB antes de qualquer distribuição de pacote. Modelos permissivos:
   Real-ESRGAN (BSD-3-Clause), SwinIR/DAT/SPAN (Apache-2.0), HAT (Apache-2.0),
   Real-CUGAN e FDAT (MIT), Nomos2 DAT2 (CC-BY-4.0).
2. **Pesos FDAT fora do domínio:** pesos IllustrationJaNai podem piorar textura de jogo
   em vez de melhorar — validação obrigatória nos tiles de referência; fine-tuning pode
   ser necessário (custo de treino fora do escopo desta avaliação).
3. **Alfa:** nenhum dos modelos processa alfa — todos são RGB. O tratamento de alfa
   (upscale do RGB + upscale/resize do canal alfa separadamente) é responsabilidade do
   app e vale para qualquer modelo, inclusive o x4plus.
4. **Alinhamento de entrada:** FDAT exige H,W múltiplos de 8 (4x) ou 16 (2x); ESRGAN_2x
   exige pares; SPAN e ESRGAN_4x aceitam qualquer tamanho. O tile adaptativo precisa
   respeitar o múltiplo do modelo ativo.
5. **FP16 em atenção:** a conversão FDAT precisou escalar Q/K (0,0625) para evitar
   overflow FP16 em tiles grandes — ao validar FDAT, testar com tile 512 px, não só 256.
6. **FLOPs não comparáveis:** não usar os FLOPs da tabela para ranquear modelos — as
   entradas de referência diferem por fonte. Usar nº de parâmetros + validação no aparelho.
7. **Nenhum tempo foi medido neste projeto:** qualquer estimativa de ms/MB no Red Magic
   ou no Snapdragon 8 Gen 2 é, até medição, **estimativa qualitativa** — não apresentar
   como medição.

## Fontes

- Real-ESRGAN (paper + repo): https://github.com/xinntao/Real-ESRGAN — arXiv:2107.10833
- Real-ESRGAN-ncnn-vulkan (release v0.2.5.0): https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan
- Espelho NCNN Real-ESRGAN (tamanhos FP16): https://huggingface.co/edgetools/realesrgan
- Qualcomm AI Hub — Real-ESRGAN-x4plus (16,7 M params; medições NPU/QNN):
  https://aihub.qualcomm.com/mobile/models/real_esrgan_x4plus
- Real-ESRGAN general-x4v3 LiteRT (1,2 M params, 3,5 MB):
  https://huggingface.co/litert-community/real-esrgan-x4v3-litert
- SwinIR (paper + repo): https://github.com/JingyunLiang/SwinIR — arXiv:2108.10257
- SwinIR ONNX (shape fixo, janela 8×8): https://huggingface.co/Heliosoph/swinir-onnx
  e https://huggingface.co/Tomoali/SwinIR-M-x4-realSR-onnx
- chaiNNer v0.12.0 — SwinIR sem conversão NCNN; HAT sem ETA: https://chainner.app/blog/alpha-v0-12-0/
- HAT (paper + repo): https://github.com/XPixelGroup/HAT — arXiv:2309.05239 (artigo estendido)
- RealHAT-GAN / variantes HAT (pesos, tamanhos): https://huggingface.co/fastforks/hat
  e https://huggingface.co/SD-Next/Upscalers/tree/main
- DAT (paper + repo): https://github.com/zhengchen1999/DAT — ICCV 2023
- FDAT (arquitetura e modelos, MIT): https://github.com/stinkybread/FDAT-Models
- Conversões NCNN FDAT/SPAN/ESRGAN com zero fallback Vulkan (ncnn 1.0.20261020):
  https://github.com/GuptaAman777/mangajanai-illustrationjanai-ncnn-vulkan
- SPAN (paper): https://arxiv.org/abs/2311.12770 — repo: https://github.com/hongyuanyu/SPAN
- SPAN NCNN (span-ncnn-py): https://pypi.org/project/span-ncnn-py/
- Real-CUGAN (repo): https://github.com/bilibili/ailab/blob/main/Real-CUGAN/README_EN.md
- Real-CUGAN NCNN Android (akari39): https://deepwiki.com/akari39/RealCUGAN-ncnn-Android
- RealSR-NCNN-Android (algoritmos suportados): https://deepwiki.com/tumuyan/RealSR-NCNN-Android/1.2-supported-algorithms
- SRFormer (repo): https://github.com/HVision-NKU/SRFormer — ICCV 2023
- OmniSR (paper): CVPR 2023 — revisão: https://liner.com/review/omni-aggregation-networks-for-lightweight-image-superresolution
- 4xNomos2_hq_dat2 (params, FLOPs/MP, licença): https://openmodeldb.info/models/4x-Nomos2-hq-dat2
  e https://bigger.pics/models/4x-nomos2-hq-dat2
- UltraSharp / Remacri / ESRGAN comunitários (uso e licenças):
  https://www.opentpw.io/docs/TEXTURE-PACKS e https://www.devpik.com/open-source/upscayl
- Panorama 2025-2026 (HAT, SPAN, VPEG, difusão): https://briancohn.com/2025/11/01/image-upscaling-sota/
- Guia local de upscaling (tamanhos, SeedVR2/SUPIR): https://insiderllm.com/guides/local-ai-upscaling-guide/
- ncnn (Tencent): https://github.com/Tencent/ncnn
