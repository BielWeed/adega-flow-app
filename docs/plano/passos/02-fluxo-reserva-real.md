---
passo: 2
titulo: Fluxo de reserva real com catálogo e horários reais
arquitetura: feature-dev
estado: concluido
progresso: |
  19/09/2026 ~17:20 — CONCLUÍDO. Fluxo real completo no WhatsApp com menus numerados de
  data e horários livres (build novo, commit 1c02eba, 290 testes verdes): agendamento
  confirmado e persistido (21/09 09:30), REAGENDADO pelos menus para 10:30 e CANCELADO com
  confirmação explícita — tudo com catálogo e expediente reais. Dono confirmou (1) que a
  aba Agenda reflete o agendamento e (2) que o reagendamento foi pelos menus novos. Dono
  ampliou o expediente e o menu de dias passou a oferecê-los automaticamente. Evidência:
  prints/log da conversa real registrados nesta sessão; docs/VALIDATION_2026-09-19.md.
  Achados de polimento para ciclo futuro (redundância template+corpo): revisão e
  cancelamento.pedido: |
  Após a UI da 0.3.0 ser validada (passo 1), executar no aparelho do dono o fluxo completo de
  reserva com catálogo e horários reais: saudação com nome do cliente (já confirmada pelo dono
  na 0.2.1), seleção de serviço com menu numérico sem duplicação, seleção de horário,
  confirmação, cancelamento e reagendamento. Usar o modo Conversas somente com vínculo
  explícito, consentimento e licença válida. Conferir que o agendamento aparece na agenda
  local, que conflitos/sobreposições são rejeitados e que os estados de erro têm mensagem
  clara. Registrar evidência datada (capturas/relato do dono) em `docs/` e ajustar
  `PROXIMO-PASSO.md`. Defeitos de conversa devem ser corrigidos com o fluxo /feature-dev
  (explorar, propor abordagens, implementar com testes, revisar) sem alterar o protocolo de
  licença/autenticação. Concluído somente com o fluxo real executado e registrado pelo dono.
