# Fase 1 — Lote por pasta (MVP da seção 04)

Commit: ver `git log` / run do CI no GitHub (head f50c298 + este lote).

## O que foi feito

- **Pastas por SAF** (`BatchManager`): `ACTION_OPEN_DOCUMENT_TREE`
  para entrada e saída, permissão persistível
  (`takePersistableUriPermission`) lembrada em SharedPreferences e
  restaurada ao abrir o app. Saída = entrada é bloqueada na tela e no
  início do lote.
- **Varredura** (`BatchManager.scan`): recursiva com `DocumentFile`,
  só `.png`, ordem alfabética por caminho relativo, dimensões por
  `BitmapFactory` (bounds). O que já existe na saída já nasce `PULADA`
  ("já existe na saída").
- **Fila sequencial**: um arquivo por vez, mesma instância do modelo
  (carregado uma vez no início do lote). Estados por item: PENDENTE →
  PROCESSANDO → CONCLUÍDA, com PULADA e FALHOU (motivo registrado).
  Uma falha não para o lote.
- **Upscale por item**: reutiliza o caminho `nativeUpscalePng`
  (PNG em bytes → PNG 4x). 2x é a saída 4x reduzida pela metade
  (bilinear), igual ao teste rápido. Antes/depois do último item
  concluído (miniaturas até 512 px).
- **Saída**: mesmo nome do arquivo de entrada, subpastas preservadas,
  gravação via temporário (`.tmp-<nome>`) + renomear — interrupção no
  meio nunca deixa um PNG pela metade.
- **Ampliar todas**: botão na tela; pular existentes é a política fixa
  desta fase — re-tocar "Ampliar todas" retoma de onde parou.
  Pausar (termina o item atual e para), retomar, cancelar (mantém o
  que já foi gravado). Relatório final: concluídas, puladas, falhas
  com motivo, tempo total.
- **Segundo plano** (`BatchService`): serviço em primeiro plano
  (`foregroundServiceType="dataSync"`) + notificação com progresso
  ("X de N — nome") e ações Pausar/Retomar/Cancelar. O lote continua
  com a tela apagada; a UI observa o mesmo `BatchManager.state`.
  A notificação mostra o relatório final por 8 s ao terminar.
- **Preservado**: seletor Vulkan/CPU (padrão Vulkan, fallback CPU),
  seletor 2x/4x, erro detalhado na tela, tile 256 Vulkan / 128 CPU,
  blob `data`→`output`, carregamento por AAsset, marcador de crash.
  Nenhuma mudança no C++ e nenhuma mudança na API JNI.
- **Teste rápido**: a textura fixa da Fase 0 continua no fim da tela
  ("Teste rápido"), com o mesmo fluxo de antes.

## Arquivos

- Novos: `domain/BatchItem.kt`, `batch/BatchManager.kt`,
  `batch/BatchService.kt`, `FASE1.md`.
- Alterados: `MainActivity.kt`, `ui/MainScreen.kt`,
  `AndroidManifest.xml` (permissões de serviço em primeiro plano +
  serviço), `app/build.gradle.kts` (documentfile, versão 0.2.0-fase1),
  `gradle/libs.versions.toml` (documentfile 1.0.1).
- Não tocado: `.github/workflows/android.yml`, todo o C++.

## Testar no aparelho (Red Magic 11 Air)

1. Escolher uma pasta com alguns PNGs (pode ser uma pasta pequena de
   teste, com 3–5 texturas, incluindo uma dentro de subpasta) e uma
   pasta de saída diferente.
2. "Listar PNGs": conferir nomes, dimensões e subpastas.
3. "Ampliar todas" (4x, Vulkan): conferir que a saída tem os mesmos
   nomes e subpastas, que o relatório final bate com a lista e que a
   notificação acompanha o progresso com a tela apagada.
4. Tocar "Ampliar todas" de novo: tudo deve vir como "pulada" em
   segundos (retomada).
5. Testar Pausar/Retomar e Cancelar no meio de um lote.
6. Se algum item falhar, mandar o motivo que aparece na lista/relatório.

## Correção: lote parava com o celular bloqueado (2026-12-09)

Relato: com a tela bloqueada o lote funcionava por um tempo e depois
parava (run #14). Causas encontradas no código:

1. `BatchService` retornava `START_NOT_STICKY` — se o sistema matasse o
   processo, o serviço não voltava e o lote morria em silêncio, sem
   retomada. Corrigido: `START_STICKY` + lote rodando persistido em
   SharedPreferences; ao reiniciar, o serviço reconstrói a fila do disco
   (`rescanSync`) e retoma — o que já existe na saída é pulado.
2. O wake lock só era adquirido como efeito colateral de emissões de
   estado (coletor da notificação); o Doze pode adiar essas emissões e
   o lock podia nunca chegar. Corrigido: adquirido direto no início do
   lote (`startBatch`).
3. O app nunca pedia isenção da otimização de bateria — aparelhos com
   gerenciamento agressivo (RedMagic) matam o app mesmo com serviço em
   primeiro plano. Corrigido: botão na tela ("Permitir rodar com a tela
   bloqueada", `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, com
   fallback para a tela de configurações) + estado mostrado na tela.
4. Tipo do serviço `dataSync` tem limite de 6 h por dia no Android 14+
   — um pacote grande passa disso. Corrigido: `specialUse` com
   `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` (mesma escolha do port do MOH).
5. Se o serviço não voltar sozinho, ao abrir o app aparece o aviso de
   lote interrompido com a retomada manual a um toque.

Testar no aparelho: tocar "Permitir rodar com a tela bloqueada" e
confirmar a isenção; iniciar um lote, bloquear o celular por 15–20 min
e conferir se termina; se parar de novo, anotar a que horas/minutos
parou e quantos itens fez.
