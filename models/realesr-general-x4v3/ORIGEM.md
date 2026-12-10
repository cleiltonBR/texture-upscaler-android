# Origem do modelo Real-ESRGAN general-x4v3 — Fase 2

Documento de proveniência, licença, hashes e comandos. Gerado em 2026-12-09.

## Modelo NCNN usado no app

| Campo | Valor |
|---|---|
| Arquivos | `realesr-general-x4v3.param` (5.019 bytes) e `realesr-general-x4v3.bin` (2.435.272 bytes, ~2,3 MB, FP16) |
| SHA-256 (.param) | `22174924330297357434ad21ed0af7f4b820008d2a502b492754d130d4142714` |
| SHA-256 (.bin) | `85ee266b632a765a725425ba6a5620c088c8aa2939a03063b2d83b3462724cc1` |
| Origem | `upscayl/custom-models`, `models/RealESRGAN_General_x4_v3.param` e `RealESRGAN_General_x4_v3.bin` (a conversão NCNN oficial do Real-ESRGAN, curada pelo Upscayl) |
| URLs exatas | https://raw.githubusercontent.com/upscayl/custom-models/main/models/RealESRGAN_General_x4_v3.param e https://raw.githubusercontent.com/upscayl/custom-models/main/models/RealESRGAN_General_x4_v3.bin |
| Arquitetura | SRVGGNetCompact, ~1,2 M de parâmetros, escala 4× |
| Licença | BSD-3-Clause (Real-ESRGAN, Xintao Wang e colaboradores) |

## Verificação do .param (local, 2026-12-09)

- Formato NCNN válido: magic `7767517`, **72 camadas, 73 blobs**;
  entrada `data`, saída `output` (mesmo par do x4plus — drop-in no motor).
- Última camada: `BinaryOp Add_69 ... output` (residual + upsample).
- `.bin` com 2.435.272 bytes — plausível para FP16 (~1,2 M params × 2 bytes).

## Atenção: não está no zip oficial

O zip oficial `realesrgan-ncnn-vulkan-20220424-ubuntu.zip` (release
v0.2.5.0, de onde sai o x4plus) **não contém** o general-x4v3 — verificado
no conteúdo do zip em 2026-12-09 (só animevideov3-x2/x3/x4,
x4plus-anime e x4plus). Por isso o x4v3 vem de fonte separada
(upscayl/custom-models). O `.pth` original está na release v0.2.1 do
Real-ESRGAN (`realesr-general-x4v3.pth`).

## Quando usar

É o modelo **rápido** do app e o modelo do **2x**:

- ~14x menos parâmetros que os RRDB (1,2 M vs 16,7 M) e ~14x menor
  em disco — a inferência é muito mais leve.
- PSNR-orientado (sem GAN): mais fiel ao original, mais suave, sem
  "detalhe inventado". Bom para lote grande, aparelho intermediário e
  texturas limpas; menos realismo que o x4plus em textura degradada.
- **2x usa sempre este modelo** (ver `modelForScale` em
  `engine/UpscaleModel.kt`): o 2x de antes rodava a inferência 4x
  completa do modelo escolhido e depois reduzia — custava o mesmo que
  o 4x. Com o x4v3, o 2x fica claramente mais rápido que o 4x.

## Como o CI obtém os arquivos

O `.bin` (binário) não vai para o repositório: o workflow (preparado
em `/tmp/android-workflow-fase2.yml`, a aplicar pelo agente principal
— o app não tem permissão Workflows) baixa os dois arquivos das URLs
acima, confere os SHA-256 desta tabela e copia para `assets/` como
`realesr-general-x4v3.param` / `realesr-general-x4v3.bin`. O `.param`
está neste diretório como referência e para build local.
