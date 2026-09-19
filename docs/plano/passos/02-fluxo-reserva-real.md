---
passo: 2
titulo: Fluxo de reserva real com catálogo e horários reais
arquitetura: feature-dev
estado: em_andamento
progresso: |
  19/09/2026 17:0x — Menus numerados de data/horário implementados e publicados no aparelho
  (commit 1c02eba; 290 testes verdes). Dono ampliou o expediente do profissional e o menu de
  dias passou a oferecer os dias configurados. Fluxo real completo no WhatsApp: menu de dias
  → menu de horários livres (09:00–13:30, expediente respeitado) → revisão → "confirmar" →
  AGENDAMENTO CONFIRMADO E PERSISTIDO (corte do jaca, vilela maconhista, 21/09/2026 às 09:30,
  com template editado pelo dono + resumo factual). Falta para fechar: dono confirmar o
  agendamento na aba Agenda e exercitar reagendamento/cancelamento com os menus novos.
  Achado menor registrado: na revisão, o intro do template ("Confira os detalhes antes de
  confirmar:") soma-se ao corpo que já traz "Confira seu agendamento:" — mesma classe de
  redundância já corrigida nas outras mensagens, a polir em ciclo futuro.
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
