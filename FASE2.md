# Fase 2 — Novos modelos de ampliação + velocidade do 2x/4x

## O que foi feito

### Seletor de modelo (`engine/UpscaleModel.kt`, `NcnnEngine`, UI)

- Quatro modelos 4x na tela (chips ao lado de Ampliação e Motor):
  **x4plus (padrão)**, **UltraSharp**, **Remacri** e **x4v3 (rápido)**.
  O status e o resultado mostram qual modelo realmente rodou
  ("Concluído 4x (Vulkan, UltraSharp)."); o relatório do lote registra
  o modelo.
- O carregamento é parametrizado: o Kotlin lê os `.param`/`.bin` do
  modelo escolhido em assets e registra os nomes no nativo
  (`nativeSetModelAssetNames`, JNI novo, aditivo — a API existente
  não mudou). O caminho AAsset usa os nomes do modelo ativo.
- A escolha é persistida em SharedPreferences: um lote retomado pelo
  serviço após a morte do processo usa o mesmo modelo de antes.
- Todos os modelos são drop-in: 4x, RGB, blobs `data` → `output`
  (verificado no `.param` de cada um), entrada/saída em float [0, 1].
  O alfa continua em passe separado, igual para todos.

### Modelos que entraram (fontes e licenças verificadas em 2026-12-09)

| Modelo | Fonte NCNN | Licença | .bin | SHA-256 (.bin) |
|---|---|---|---|---|
| x4plus (padrão) | Zip oficial Real-ESRGAN v0.2.5.0 | BSD-3-Clause | 33,4 MB | `713ee713…` (ver ORIGEM.md) |
| UltraSharp | `Kim2091/UltraSharp` (NCNN) — idêntico ao do Upscayl | CC-BY-NC-SA-4.0 | 33,4 MB | `fb3e279d…` |
| Remacri | `upscayl/upscayl` (`resources/models`) | CC-BY-NC-SA-4.0 | 33,4 MB | `a43be595…` |
| general-x4v3 (rápido) | `upscayl/custom-models` | BSD-3-Clause | 2,4 MB | `85ee266b…` |

Detalhes e SHA-256 completos em `models/*/ORIGEM.md`. O crédito
(UltraSharp e Remacri: CC-BY-NC-SA-4.0, uso não comercial) aparece na
tela, abaixo do seletor. **Se o app um dia for comercializado, estes
dois modelos precisam sair.**

### Modelos que ficaram de fora e por quê

- **RealPLKSR** (recomendação do espaço do projeto como melhor opção
  para texturas de jogo): **não existe `.param`/`.bin` NCNN dele**.
  Só ONNX (darktable, shapes fixos) e pesos PyTorch/safetensors
  (licença permissiva — MIT/CC-BY-4.0 — mas sem rota NCNN). A
  conversão `.pth` → NCNN via pnnx já falhou duas vezes neste projeto
  (Fase 0) e não há referência de conversão funcional de RealPLKSR
  para NCNN. Fica para um spike de conversão futuro, não para esta fase.
- **realesr-animevideov3-x2** (o único 2x oficial da família
  Real-ESRGAN com NCNN, BSD-3-Clause, 1,2 MB, já dentro do zip
  oficial): **avaliado e descartado** — é treinado para vídeo de
  anime (domínio errado: suavizaria pedra/madeira/metal) e um 2x de
  verdade exigiria parametrizar a escala no motor nativo (kScale é 4
  em todo o pipeline). O 2x rápido abaixo resolve a velocidade sem
  esse custo e sem o modelo de domínio errado.

### Velocidade — 2x de verdade mais rápido (requisito 2026-12-09)

Problema: o 2x rodava a inferência 4x completa do modelo escolhido e
depois reduzia para 2x — custava o mesmo que o 4x (18 s em Vulkan
numa 512).

Solução: **2x usa sempre o modelo rápido (general-x4v3)** —
`modelForScale()` em `engine/UpscaleModel.kt`. O x4v3 tem ~14x menos
parâmetros que os RRDB (1,2 M vs 16,7 M), então a inferência do 2x
fica claramente mais rápida que o 4x com x4plus/UltraSharp/Remacri.
O 4x usa o modelo escolhido na tela. A tela avisa ("2x usa sempre o
modelo rápido") e o status mostra o modelo que realmente rodou.

### Velocidade — tile Vulkan maior e FP16 arithmetic

- **Tile Vulkan: 256 → 320 px** com 12 GiB ou mais de RAM (Red Magic
  tem 16 GiB); abaixo disso continua 256 px; CPU continua 128 px
  (provado no aparelho). O oficial usa até 400 px; 320 px é um passo
  conservador — menos tiles e menos área de overlap (32 px fixos)
  recomputada por imagem. Ganho **não medido** — a medição é o teste
  no aparelho (ver tabela abaixo).
- **FP16 arithmetic em Vulkan: false → true.** Divergência deliberada
  do oficial (que usa false). O crash da run #8 NÃO volta por aqui:
  ele era ler a saída em FP16/empacotada como `float*`, e a
  normalização em `run_tile_once` (cast fp16→fp32 + `convert_packing`
  antes de qualquer leitura) continua intacta. O risco restante é
  numérico (qualidade visual) — validar no aparelho tempo E imagem;
  se aparecer artefato, voltar para false (uma linha em
  `native_engine.cpp`).

## Arquivos

- Novos: `engine/UpscaleModel.kt`, `models/ultrasharp-4x/`
  (`.param` + `ORIGEM.md`), `models/remacri-4x/` (idem),
  `models/realesr-general-x4v3/` (idem), `FASE2.md`.
- Alterados: `engine/NcnnEngine.kt` (modelo parametrizado +
  persistência + `modelLabel` no resultado), `domain/UpscaleOutcome.kt`
  (`modelLabel`), `MainActivity.kt` (estado do modelo + status),
  `ui/MainScreen.kt` (seletor + nota do 2x + créditos),
  `batch/BatchManager.kt` (modelo efetivo + relatório),
  `native_engine.cpp` (nomes de assets + FP16 arithmetic),
  `tile_pipeline.cpp`/`.h` (tile 320 px), `app/build.gradle.kts`
  (versionCode 4 → 5, versionName 0.3.0-fase2), `models/README.md`.
- **Não tocado:** `.github/workflows/android.yml` — o workflow
  PRECISA mudar (baixar os 3 novos modelos e conferir os SHA-256):
  o arquivo completo está preparado em
  `/tmp/android-workflow-fase2.yml` para o agente principal aplicar
  via navegador. Sem ele, o APK sai sem os novos modelos em assets
  e o seletor mostra "modelo não encontrado em assets" ao escolhê-los.

## Validação

- **C++ compilou localmente** (NDK 27.2.12479018, CMake 3.22.1):
  `libupscaler_engine.so` arm64-v8a, 12,8 MB, `JNI_OnLoad` exportado.
- **Kotlin/Compose não foi compilado localmente** — o Gradle continua
  bloqueado no sandbox; o CI é o teste de compilação.
- **CI não verificado por mim** (subagente sem navegador): o push
  dispara a run; o agente principal precisa aplicar o workflow novo
  e conferir o resultado.

## Tabela de tempo por modelo/escala — Red Magic 11 Air (a medir)

Referência já medida (runs #10/#11, textura 512, 4x): x4plus Vulkan
18.167 ms / 681 MB; x4plus CPU 412.333 ms / 1.675 MB. O resto é para o
teste no aparelho — **não inventar números**: preencher com o que o
Cleilton mandar.

| Modelo | Escala | Motor | Tempo (ms) | Memória pico (MB) | Qualidade percebida vs x4plus |
|---|---|---|---|---|---|
| x4plus (padrão) | 4x | Vulkan | 18.167 ✅ medido | 681 ✅ medido | referência |
| x4plus (padrão) | 4x | CPU | 412.333 ✅ medido | 1.675 ✅ medido | referência |
| x4plus (padrão) | 2x | Vulkan | | | (2x usa o x4v3 — ver linha abaixo) |
| x4v3 (rápido) | 2x | Vulkan | | | |
| x4v3 (rápido) | 4x | Vulkan | | | |
| UltraSharp | 4x | Vulkan | | | |
| Remacri | 4x | Vulkan | | | |
| UltraSharp | 4x | CPU | | | |
| Remacri | 4x | CPU | | | |

## Testar no aparelho (Red Magic 11 Air)

1. Instalar por cima (versionCode 5, keystore fixa — sem desinstalar).
2. Mesma textura 512 em **4x Vulkan em cada modelo** (x4plus,
   UltraSharp, Remacri, x4v3): anotar tempo, memória pico e qualidade
   percebida vs x4plus (detalhe, halo, aspecto plástico).
3. **2x Vulkan** (qualquer modelo selecionado — roda o x4v3):
   anotar tempo e conferir que ficou claramente mais rápido que o 4x.
4. Conferir visualmente se o FP16 arithmetic não trouxe artefato
   (mancha, cor errada, bloco preto) — comparar o "depois" com o das
   runs anteriores.
5. Lote pequeno com outro modelo (ex.: Remacri 4x): conferir que o
   relatório traz o modelo e que a retomada usa o mesmo modelo.
6. Se algum modelo falhar ao carregar, mandar o texto exato do erro
   na tela (ex.: "arquivo não encontrado em assets" = o workflow
   novo ainda não foi aplicado).
