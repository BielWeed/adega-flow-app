---
passo: 2
titulo: Fluxo de reserva real com catálogo e horários reais
arquitetura: feature-dev
estado: em_andamento
progresso: |
  19/09/2026 16:32 — Primeira tentativa real de ponta a ponta: serviço, profissional, data
  (20/09), horário (17:00), revisão e tentativa de confirmação executados no WhatsApp real
  com catálogo real do dono. A confirmação recusou o horário como indisponível (20/09 é
  domingo; provável acerto da regra de expediente — a confirmar com o dono). Achados
  menores de texto a corrigir com teste antes da implementação: resposta de horário
  indisponível duplica a mensagem ("Esse horário não está mais disponível. Vamos escolher
  outro?" + "Esse horário está indisponível. Escolha outro horário ou digite voltar.") e a
  saudação de sessão expirada repete "Vamos começar novamente". Falta: uma confirmação que
  grave o agendamento de verdade, com slot dentro do expediente configurado.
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
