---
passo: 2
titulo: Fluxo de reserva real com catálogo e horários reais
arquitetura: feature-dev
estado: em_andamento
progresso: |
  19/09/2026 17:14 — Fluxo real completo exercitado pelo dono no WhatsApp com menus numerados:
  agendamento confirmado e persistido (21/09 09:30), REAGENDADO para 10:30 e depois
  CANCELADO com confirmação explícita ("Confira os detalhes antes de confirmar: Cancelar
  ...? Digite confirmar para cancelar" → "Seu agendamento foi cancelado."). Catálogo e
  expediente reais; menu de dias só oferece dias com expediente. Falta para fechar: dono
  confirmar a aba Agenda (agendamento reagendado/cancelado refletido) e confirmar que o
  reagendamento foi feito pelos menus novos. Achados de polimento registrados (classe de
  redundância template+corpo): revisão ("Confira os detalhes antes de confirmar:" +
  "Confira seu agendamento:") e cancelamento (template do dono + "Agendamento cancelado.
  Para marcar outro horário, digite menu." + resumo factual).
pedido: |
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
