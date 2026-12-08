# Origem do modelo Real-ESRGAN x4plus — Fase 0

Documento de proveniência, licenças, hashes e comandos. Gerado em 2026-12-07.

## Modelo (.pth original)

| Campo | Valor |
|---|---|
| Arquivo | `originais/RealESRGAN_x4plus.pth` |
| URL exata | https://github.com/xinntao/Real-ESRGAN/releases/download/v0.1.0/RealESRGAN_x4plus.pth |
| Release | v0.1.0 (22 jul 2021), repositório `xinntao/Real-ESRGAN` |
| Tamanho | 67.040.989 bytes (~63,9 MB) |
| SHA-256 | `4fa0d38905f75ac06eb49a7951b426670021be3018265fd191d2125df9d682f1` |
| Arquitetura | RRDBNet — num_feat=64, num_block=23, num_grow_ch=32, escala 4× |
| Licença | BSD-3-Clause (Xintao Wang e colaboradores, Tencent ARC) |
| Autores | Xintao Wang, Liangbin Xie, Chao Dong, Ying Shan — *Real-ESRGAN: Training Real-World Blind Super-Resolution with Pure Synthetic Data* (ICCVW 2021) |

**Verificação da release:** a release **v0.2.5.0 NÃO contém** `RealESRGAN_x4plus.pth`
(verificado via API do GitHub em 2026-12-07: os assets dela são
`realesr-general-x4v3.pth`, `realesr-general-wdn-x4v3.pth`,
`realesr-animevideov3.pth` e os zips do `realesrgan-ncnn-vulkan-20220424`).
O arquivo correto está na **v0.1.0**, conforme o README oficial do projeto.
O SHA-256 confere com o valor publicado no espelho da Hugging Face
(`amd/realesrgan-x4plus`).

## Modelo NCNN usado no app — ⚠️ FALLBACK OFICIAL (não é conversão própria)

| Campo | Valor |
|---|---|
| Arquivos | `realesrgan-x4plus.param` (116.029 bytes) e `realesrgan-x4plus.bin` (33.424.520 bytes, ~31,9 MB, FP16) |
| SHA-256 (.param) | `35330ececcea33b6c397a72548e788d5d53becee4734c50b7fada36e89f10a86` |
| SHA-256 (.bin) | `713ee713b0353afaa27976f0563a64a5043bd70b9bd8936c2e26e25ebcdbcddf` |
| Origem | Zip oficial `realesrgan-ncnn-vulkan-20220424-ubuntu.zip`, asset da release **v0.2.5.0** do repositório `xinntao/Real-ESRGAN` (mesmo projeto; o zip é a build oficial do `Real-ESRGAN-ncnn-vulkan`, de nihui/Xintao Wang) |
| URL exata do zip | https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-ubuntu.zip |
| SHA-256 do zip | `e5aa6eb131234b87c0c51f82b89390f5e3e642b7b70f2b9bbe95b6a285a40c96` |
| Conteúdo | `models/realesrgan-x4plus.param` e `models/realesrgan-x4plus.bin` extraídos do zip |
| Licença | BSD-3-Clause (mesma do projeto Real-ESRGAN) |

### Por que é fallback: as 2 tentativas de conversão própria falharam

Ambiente: venv em `tools/convert/venv/` — torch 2.15.0+cpu, onnx 1.23.2,
onnxscript 0.7.2, pnnx 20261020, ncnn 1.0.20261020 (Python). VM com 4 CPUs e
limite de memória compartilhada de ~6 GB.

**Tentativa 1 — .pth → ONNX (ok) → pnnx (falhou).**
O `.pth` carregou normalmente (702 tensores, chave `params_ema`) e o
`torch.onnx.export` gerou `realesrgan-x4plus.onnx` (1.701.069 bytes +
`realesrgan-x4plus.onnx.data` com 66.756.608 bytes). O `pnnx` processou o
grafo (1.093 nós: 351 Conv, 276 Concat, 279 LeakyRelu, 93 Add, 92 Mul,
2 Resize) mas foi **morto por OOM** (`subprocess.oom_killed`, 1 kill) durante
o `pass_ncnn`. Os arquivos `.param`/`.bin` que ele deixou estavam
incompletos: `.param` ainda em formato intermediário do pnnx (não NCNN) e
`.bin` com 66.912.350 bytes (FP32, não FP16). Arquivos descartados.

Comando:
```bash
tools/convert/venv/bin/python tools/convert/pth_to_onnx.py
tools/convert/venv/bin/pnnx realesrgan-x4plus.onnx fp16=1 \
  pnnxparam=realesrgan-x4plus.param pnnxbin=realesrgan-x4plus.bin
```

**Tentativa 2 — .pth → TorchScript (.pt) → pnnx (falhou).**
O TorchScript foi exportado com sucesso (`realesrgan-x4plus.pt`,
67.807.036 bytes), mas o `pnnx` abortou com exceção C++ no `pass_level4`:
`terminate called after throwing an instance of 'std::out_of_range' /
what(): map::at`. Os arquivos deixados também estavam inválidos e foram
descartados.

Comando:
```bash
OMP_NUM_THREADS=2 MKL_NUM_THREADS=2 tools/convert/venv/bin/pnnx \
  realesrgan-x4plus.pt fp16=1 optlevel=1 \
  pnnxparam=realesrgan-x4plus.param pnnxbin=realesrgan-x4plus.bin
```

**Conclusão:** a conversão própria **não funcionou** nesta VM. Os arquivos
`.param`/`.bin` em uso são o modelo NCNN oficial já convertido (fallback),
não uma conversão feita aqui. Uma nova tentativa de conversão própria pode
ser feita numa máquina com mais RAM ou com `onnxsim` + `onnx2ncnn`; os
intermediários estão preservados (`realesrgan-x4plus.onnx`,
`realesrgan-x4plus.onnx.data`, `realesrgan-x4plus.pt`,
`realesrgan_x4plus.pnnx.onnx`, `realesrgan-x4plus.pnnxsim.onnx`) e o script
de exportação está em `tools/convert/pth_to_onnx.py`.

## Verificação dos arquivos NCNN (fallback)

- `.param` legível, formato NCNN válido: magic `7767517`, **999 camadas,
  1.782 blobs**; entrada `data`, saída `output`; 351 `Convolution`,
  276 `Split`, 276 `Concat`, 92 `Eltwise`, 2 `Interp`, 1 `BinaryOp`.
  Primeiras linhas:
  ```
  7767517
  999 1782
  Input                    input.1                  0 1 data
  Convolution              Conv_0                   1 1 data 703 0=64 1=3 4=1 5=1 6=1728
  ```
- `.bin` com 33.424.520 bytes — tamanho plausível para FP16
  (~16,7 M de parâmetros × 2 bytes).
- Teste de fumaça em CPU (ncnn Python 1.0.20261020,
  `tools/convert/teste_fumaca.py`): `load_param: 0`, `load_model: 0`,
  recorte de 128×128 da referência → saída **512×512 em 8,4 s**,
  valores sem NaN (mín. −0,002 / máx. 1,051 — faixa esperada do
  Real-ESRGAN), PNG salvo em `teste_saida_512.png` (512×512, RGB,
  média 66,1). **OK.**

## Imagem de referência

| Campo | Valor |
|---|---|
| Arquivo | `referencia_512.png` (também em `app/src/main/assets/referencia_512.png`) |
| Tamanho | 512×512, RGB, PNG, 503.026 bytes |
| SHA-256 | `24138a1133674af9ae3b7da0ae7813c8402bf7ebd155bfdcf5b6eca2263010ea` |
| Origem | Textura real de jogo: recorte central 512×512 de `~/workspace/hakux-texturas-novas/3194568_12_801t.png` (textura de pedra 1254×1254, versão acinzentada aprovada pelo Cleilton em 2026-12-07) |

Observação: em 2026-12-07 a cópia em `app/src/main/assets/` foi
re-codificada por algo externo para RGBA (43.282 bytes, SHA diferente);
ela foi re-copiada a partir de `models/realesrgan-x4plus/referencia_512.png`
e os hashes voltaram a conferir. Se o SHA da cópia em `assets/` divergir
de novo, basta re-copiar o arquivo de `models/`.

## Ferramentas

- `tools/convert/pth_to_onnx.py` — exportação .pth → ONNX (definição RRDBNet).
- `tools/convert/teste_fumaca.py` — teste de fumaça NCNN em CPU.
  Uso: `tools/convert/venv/bin/python tools/convert/teste_fumaca.py [recorte]`
  (padrão 512; use 128 em máquinas com pouca RAM).
- `tools/convert/venv/` — venv Python com torch CPU, onnx, onnxscript, pnnx,
  ncnn e Pillow (~1,2 GB).

## Pendente / bloqueado (não inventado — falta validar)

1. **Inferência 512×512 → 2048×2048 em CPU nesta VM: NÃO validada.**
   A tentativa com a imagem inteira foi morta por OOM (limite de ~6 GB de
   RAM compartilhada da VM) após ~89 s. O modelo em si está provado
   (recorte 128×128 → 512×512 funciona); o 2048×2048 completo precisa ser
   validado no aparelho Android (NCNN+Vulkan, FP16) ou numa máquina/CI com
   mais RAM.
2. **Conversão própria .pth → NCNN: NÃO concluída** (2 tentativas
   documentadas acima). O app usa o fallback oficial até que uma nova
   tentativa tenha sucesso.
3. **Critério da Fase 0** (512×512 sai em 2048×2048 sem costura e sem
   estourar a memória) **ainda não provado de ponta a ponta** — depende do
   teste no aparelho com o motor NCNN+Vulkan do app.
