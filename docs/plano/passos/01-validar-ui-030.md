---
passo: 1
titulo: Validação no aparelho da versão 0.3.0
arquitetura: feature-dev
estado: em_andamento
progresso: |
  19/09/2026 15:18 — APK 0.3.0/código 4 instalado por `adb install -r` no aparelho do dono
  (Xiaomi 2311DRK48G, único aparelho autorizado). Atualização de 0.2.1/código 3 com
  `firstInstallTime` intacto (16/09 21:10:49): sem desinstalação, dados preservados. Dono
  confirmou dados e UI ("os dados estão lá, tá tudo certo"). Evidência completa em
  `docs/VALIDATION_2026-09-19.md`, incluindo divergência de hash do APK investigada e
  registrada. Falta apenas a confirmação do dono do conserto da mensagem duplicada em fluxo
  de reserva (simulador ou conversa real).
pedido: |
  Instalar o APK 0.3.0/código 4 no aparelho de uso do dono por atualização (`adb install -r`),
  conferindo antes em `adb devices` que há exatamente um aparelho autorizado, e validar
  visualmente a nova UI: menu lateral com todos os destinos, atalhos no topo, entrada de login
  e agenda local sem login, jornada semanal com chips de dias e seleção de horas 24h, intervalo
  opcional, seções expansíveis, calendário e datas dd/MM/yyyy para folgas/bloqueios, rotação,
  fonte ampliada e teclado. Confirmar visualmente o conserto do defeito da mensagem de seleção
  de serviço duplicada (corrigido em código em 18/09; falta confirmação do dono; templates já
  editados pelo dono não devem ser alterados). Durante a instalação, conferir preservação de
  conta, licença e registros — se falhar, investigar, nunca desinstalar para contornar.
  Proibições no aparelho de uso: `connectedDebugAndroidTest`, `uninstall`, `pm clear`, reset de
  dados. Defeitos encontrados devem ser corrigidos com testes (RED antes da implementação,
  quando aplicável) usando o fluxo /feature-dev. Registrar a evidência datada em
  `docs/VALIDATION_*.md` e atualizar `PROXIMO-PASSO.md`. Concluído somente com a confirmação
  visual do dono registrada.
