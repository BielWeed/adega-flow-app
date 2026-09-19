---
passo: 3
titulo: Matriz física completa das mensagens WhatsApp
arquitetura: cc-sdd
estado: pendente
pedido: |
  Encerrar o estado PENDING_PHYSICAL_VALIDATION da fase 1 do roadmap executando a matriz física
  completa de mensagens no aparelho do dono, seguindo `docs/PHYSICAL_TEST_PLAN.md`: concessão
  explícita de acesso a notificações, vínculo explícito do cliente, consentimento, licença
  válida, resposta via RemoteInput, expiração de licença pausando a automação sem apagar dados
  locais, e cenários de gerenciamento de bateria do Android. Especificar a matriz antes de
  executar (requisitos → desenho → tarefas) com o fluxo cc-sdd; se algo travar durante a
  validação, usar o investigador antes de mudar código. Não presumir comportamento do WhatsApp
  Business a partir de emulador ou testes de unidade; cada célula da matriz só é aprovada com
  evidência física datada. Registrar o resultado em `docs/PHYSICAL_SESSION_*.md` e atualizar o
  roadmap. Se uma célula depender de condição externa indisponível, declarar BLOQUEADO com o
  motivo, sem marcar o passo como concluído.
