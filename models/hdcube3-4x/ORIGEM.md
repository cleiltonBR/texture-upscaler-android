# Origem do modelo hdcube3-4x

HDcube 3 (Venomalia), CC-BY-NC-SA-4.0, só pessoal. Convertido de v3/4xHDcube3_500k.pth (github.com/Venomalia/HDcube) lendo só os pesos, sem executar pickle; validado com inferência real e comparativo de diferença em 2026-12-23. Relatório completo abaixo.

# Conversão de modelos para NCNN — relatório final

Data: 2026-12-23. Autorização do Cleilton (08:35 -03): "Autorizo converter
lendo só os pesos, sem executar código".

## Método (segurança)

Nenhum `.pth` foi carregado com `torch.load` nem teve pickle executado.
Os pesos foram lidos por parser próprio (`tools/pth_weights.py`) com
unpickler restrito que só resolve reconstrutores de tensor/armazenamento
e `OrderedDict` — qualquer outra classe aborta a leitura — rodando em
sandbox (`run-sandboxed`, sem rede) para cada modelo. Formatos lidos:
zip do PyTorch (HDcube 3/4 Compact, BSRGAN, RealisticRescaler, PBRify) e
legado (RealSR, Lollypop). Conversor: `tools/convert_ncnn.py` — grafo
NCNN gerado por arquitetura (RRDB 64nf/23nb, SRVGGNetCompact, SPAN com
Conv3XC fundido), `.bin` FP16 com flag `0x01306B47`, blobs `data` →
`output`, mesmo padrão dos modelos do aplicativo.

Prova do pipeline: forward RRDB em numpy com os pesos do BSRGAN contra o
NCNN convertido, mesma entrada 24x24 → PSNR 84,2 dB (só arredondamento
FP16). Validação de cada modelo: inferência real 96x96 → 384x384 na
textura do rifle, sem NaN, média/desvio plausíveis (tabela abaixo).

## Modelos convertidos

| id | Modelo | Fonte oficial | Licença | .param (bytes) | .bin (bytes) |
|---|---|---|---|---|---|
| `hdcube3-4x` | HDcube 3 (Venomalia) | github.com/Venomalia/HDcube `v3/4xHDcube3_500k.pth` | CC-BY-NC-SA-4.0 | 92.697 | 33.424.520 |
| `hdcube4compact-4x` | HDcube 4 Compact (Venomalia) | github.com/Venomalia/HDcube `v4Compact/4xHDCube4Compact.pth` | CC-BY-NC-SA-4.0 (família HDcube; não confirmado explicitamente no repo) | 2.902 | 1.247.368 |
| `bsrgan-4x` | BSRGAN (cszn) | github.com/cszn/KAIR release v1.0 `BSRGAN.pth` | Apache-2.0 | 92.697 | 33.424.520 |
| `realsr-4x` | RealSR DF2K_JPEG | Google Drive oficial (OpenModelDB `4x-realsr-df2k-jpeg`) | Apache-2.0 | 92.697 | 33.424.520 |
| `lollypop-4x` | Lollypop (lyonhrt) | Google Drive oficial (OpenModelDB `4x-Lollypop`) | CC-BY-NC-SA-4.0 | 92.697 | 33.424.520 |
| `realisticrescaler-4x` | RealisticRescaler (mutin-choler) | Google Drive oficial (OpenModelDB `4x-RealisticRescaler`) | WTFPL | 92.697 | 33.424.520 |
| `pbrify-span-4x` | PBRify SPAN V4 (Kim2091) | github.com/Kim2091/PBRify_Remix `Extras/Old_Models/4x-PBRify_UpscalerSPANV4.pth` | CC0 | 5.217 | 854.776 |

SHA-256 dos `.pth` de origem: conferem com o OpenModelDB onde aplicável
(BSRGAN, RealSR, Lollypop, RealisticRescaler — este refeito contornando a
confirmação do Drive, 134.051.293 bytes, SHA-256
`7381a1229143c9301a94421b610d95eb312e2555743cc9e80099a0e15ac5bd3b`).
HDcube 3 `fdffd899…acc131`, HDcube 4 Compact `f841188a…89e58`,
PBRify `d1f1fa1a…d0461` (iguais aos do relatório parcial).

SHA-256 dos convertidos:

| id | .param | .bin |
|---|---|---|
| `bsrgan-4x` | `7df23e0bb5ef516cd5740a36e24d5776b20cfca15de2dd4d84cfb7f5b5e5a08a` | `68a72bfccc2b9f22ff57ba33635336aed36a85cdbdae8b31e1c2c3b14f4fc5b9` |
| `hdcube3-4x` | `7df23e0bb5ef516cd5740a36e24d5776b20cfca15de2dd4d84cfb7f5b5e5a08a` | `0a245fae78de0800c58b6508672cfe48dc5399a2f77c173c74aa90ae1ebd932b` |
| `hdcube4compact-4x` | `c905ea951ab46499c6f6b5aaf2df538ded639bf6d95ed6eeb0b0e65285c0af35` | `2aec37f755c5f5ddc436d799664d4afbe78b25773646ff2686252129eea02ba8` |
| `lollypop-4x` | `7df23e0bb5ef516cd5740a36e24d5776b20cfca15de2dd4d84cfb7f5b5e5a08a` | `f0af4cca6a74f33fd4ada14940d706a341e21916f7c0119e0f69cedf26704940` |
| `pbrify-span-4x` | `1c1d8e76ee0329468d0cad6e7ad2423c3fe2c45f97266b45292a896180ca0e49` | `52b826f206dcb10a38925fa0dbb79782d12ecd95c2fb94845e757131c7b1ad83` |
| `realisticrescaler-4x` | `7df23e0bb5ef516cd5740a36e24d5776b20cfca15de2dd4d84cfb7f5b5e5a08a` | `abae1bc82587c487cb1d7832c5ac60fd5e799e4f6100ccbd65c813707cf7f5a0` |
| `realsr-4x` | `7df23e0bb5ef516cd5740a36e24d5776b20cfca15de2dd4d84cfb7f5b5e5a08a` | `d3d96b530f904e47bac38a776cd51152eb5f78e631fba83fea26356f5ada4acb` |

(Os cinco RRDB têm o mesmo `.param` — mesmo grafo, pesos diferentes.
RealisticRescaler e HDcube 4 Compact usam `params_ema`.)

Notas de arquitetura: HDcube 4 Compact é SRVGGNetCompact (PReLU +
PixelShuffle 4 + residual do input ampliado), não RRDB. PBRify SPAN:
os `eval_conv` salvos no arquivo são inicialização velha (não fundidos);
a conversão fundiu os ramos Conv3XC (sk + 1x1→3x3→1x1) pela fórmula
equivalente do traiNNer-redux, com atenção SPAB (SiLU, sigmoid−0,5) e
`conv_cat([out_feature, conv_2(out_b6), out_b1, mid_b6])`, sem
normalização (`no_norm` presente = norm desligado), entrada/saída
[0,1] como os demais.

## Validação (96x96 → 384x384, textura do rifle)

| Modelo | média | desvio | min | max | NaN |
|---|---|---|---|---|---|
| BSRGAN | 0,2071 | 0,1062 | −0,036 | 0,898 | não |
| RealSR | 0,2024 | 0,1060 | −0,041 | 0,953 | não |
| HDcube 3 | 0,2287 | 0,1095 | −0,004 | 0,846 | não |
| HDcube 4 Compact | 0,2113 | 0,1107 | −0,058 | 1,042 | não |
| Lollypop | 0,2010 | 0,1110 | −0,056 | 0,833 | não |
| RealisticRescaler | 0,2101 | 0,0996 | −0,015 | 0,906 | não |
| PBRify SPAN | 0,2139 | 0,1158 | −0,294 | 0,903 | não |

Referências atuais na mesma entrada: x4plus média 0,1995, LSDIRplusC
0,2012, Superscale 0,2120, UltraMix 0,2111, LSDIR Compact 0,2070,
Siax 0,2163. Montagem visual: `comparativo.png` (original + 7 novos +
6 atuais). Leitura visual: todos plausíveis, sem artefato de conversão;
PBRify com grão de madeira e metal bem definidos.

## Critério do Cleilton — só entra diferença real

Nitidez = variância do laplaciano (maior = mais detalhe/grão):
Siax 0,0118 · Superscale 0,0087 · **PBRify 0,0049** ·
**RealisticRescaler 0,0048** · **RealSR 0,0041** ·
**HDcube 4 Compact 0,0037** · LSDIRplusC 0,0034 · UltraMix 0,0033 ·
x4plus 0,0026 · LSDIR Compact 0,0023 · **BSRGAN 0,0022** ·
**HDcube 3 0,0015** · **Lollypop 0,0013**.

PSNR entre saídas (menor = mais diferente): BSRGAN×RealSR 29,1 dB;
BSRGAN×x4plus 30,9; RealSR×x4plus 28,6; Lollypop×RealisticRescaler
29,1; Lollypop×LSDIRplusC 31,4; RealisticRescaler×LSDIRplusC 28,2;
HDcube3×HDcube4Compact 29,3; HDcube3×Superscale 28,1;
HDcube3×LSDIRplusC 27,5; HDcube4Compact×LSDIRCompact 31,6;
PBRify×LSDIRplusC 28,0; PBRify×Superscale 27,1.

Vereditos:

- **BSRGAN — entra.** Diferença real: restauração limpa e fiel à cor,
  menos grão inventado que todos os atuais (nitidez 0,0022, abaixo do
  x4plus 0,0026), visualmente mais limpo que x4plus/UltraMix. É o mais
  próximo dos existentes (30,9 dB vs x4plus), mas o trabalho é outro:
  recuperar textura degradada sem inventar detalhe. Licença Apache-2.0
  (serve até para a loja).
- **RealSR — entra.** Diferença real: segura/inventa grão forte
  (nitidez 0,0041, acima do LSDIRplusC 0,0034), 29,1 dB vs BSRGAN e
  28,6 vs x4plus — não é o mesmo trabalho do BSRGAN nem do x4plus.
  Apache-2.0.
- **HDcube 3 — entra.** Diferença real: o mais distinto dos RRDB
  (27,5 dB vs LSDIRplusC), saída mais clara (média 0,2287 vs ~0,20) e
  limpa, feito para remover compressão DXT/paleta/dithering de textura
  de console — trabalho que nenhum atual faz. CC-BY-NC-SA (só pessoal).
- **HDcube 4 Compact — entra.** Diferença real: compacto rápido
  (1,25 MB) com nitidez 0,0037, 1,6× a do LSDIR Compact atual
  (0,0023), e especialização HDcube; 29,3 dB vs HDcube 3 — o 3 fica
  como qualidade máxima da família, o Compact como rápido. Só pessoal.
- **Lollypop — não entra.** Mesmo trabalho de suavizar que Remacri/
  RealESRNet já cobrem: menor nitidez de todos (0,0013), visualmente o
  mais lavado, e o mais parecido com um atual (31,4 dB vs LSDIRplusC).
  Convertido e validado fica salvo aqui se o Cleilton quiser rever.
- **RealisticRescaler — entra.** Diferença real: grão fotográfico forte
  (nitidez 0,0048, acima de LSDIRplusC/UltraMix), 28,2 dB vs
  LSDIRplusC e 29,1 vs Lollypop. WTFPL (serve para a loja).
- **PBRify SPAN — entra.** Diferença real: maior nitidez entre os novos
  (0,0049) com arquivo minúsculo (855 KB, rápido), saída distinta de
  todas as referências (27–28 dB), feito só para textura de jogo e
  licença CC0 (serve para a loja). Convertido de verdade para NCNN,
  sem precisar de motor ONNX.

## Arquivos

- Convertidos: `models-converted/<id>.param/.bin` (7 modelos).
- `comparativo.png`: montagem original + novos + atuais.
- `tools/`: parser restrito, conversor, validador, comparador.
- `src/`: `.pth` de origem (397 MB) — pode apagar depois de integrar;
  mantidos por enquanto caso o Cleilton queira baixar algum.
- Nenhum código do aplicativo foi editado e nenhum push foi feito.
