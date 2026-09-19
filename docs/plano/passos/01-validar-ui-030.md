---
passo: 1
titulo: Validação no aparelho da versão 0.3.0
arquitetura: feature-dev
estado: concluido
progresso: |
  19/09/2026 16:31 — CONCLUÍDO. APK 0.3.0 configurado instalado por atualização com dados
  preservados; UI validada pelo dono ("os dados estão lá, tá tudo certo"); automação exercida
  no WhatsApp real: resposta automática funcionou (16:29) e o fluxo de reserva exibiu os
  abridores novos — "Perfeito! Vamos agendar um horário." e "Boa escolha! Agora o
  profissional." — sem a pergunta de seleção duplicada, confirmado pelo dono com log da
  conversa real e catálogo real. Evidência: docs/VALIDATION_2026-09-19.md. Achados menores
  registrados para o passo 2: duplicação de texto na resposta de horário indisponível e na
  saudação de sessão expirada (cosméticos; classe do mesmo defeito da pendência 4).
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
