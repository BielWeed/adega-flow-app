# Roadmap e estado dos portões

Estados são atualizados apenas com evidência de build/teste. Documentação criada não implica implementação.

| Fase | Entrega | Estado inicial |
|---|---|---|
| 0 | Fundação, projeto, CI, scripts e documentação | EM IMPLEMENTAÇÃO |
| 1 | Spike de notificações/RemoteInput | PENDING_PHYSICAL_VALIDATION após validação automatizada |
| 2 | Domínio e persistência local | EM IMPLEMENTAÇÃO |
| 3 | Motor determinístico e outbox | EM IMPLEMENTAÇÃO |
| 4 | Aplicativo operacional | EM IMPLEMENTAÇÃO |
| 5 | Auth, licença, trial, dispositivos e RLS | EM IMPLEMENTAÇÃO |
| 6 | Contrato Mercado Pago e webhooks | PENDENTE DE CREDENCIAIS para validação externa |
| 7 | Confiabilidade e operação | EM IMPLEMENTAÇÃO |
| 8 | Qualidade, CI e segurança | EM IMPLEMENTAÇÃO |
| 9 | Preparação comercial | EM IMPLEMENTAÇÃO; revisão jurídica pendente |

## Portões

- **A — Fundação:** build e testes básicos reproduzíveis.
- **B — Mensageria:** fake testado, Android compilado, APK debug e roteiro físico; teste real nunca presumido.
- **C — Agendamento:** persistência/máquina testadas; conflito, cancelamento e reagendamento.
- **D — Aplicativo:** fluxos administrativos funcionais e estados de erro.
- **E — Comercial:** licença local/RLS verificadas; Mercado Pago contratual, com validação externa identificada.
- **F — RC:** todas as verificações verdes, APK e checklist; bloqueios externos listados.

Nenhum portão deve ser marcado como concluído por este documento. O resultado dos comandos no relatório final e no CI é a fonte de verdade.

## Pós-MVP

Somente após os portões: backup remoto opt-in, publicação em loja, observabilidade consentida e eventual adaptador oficial de mensageria.
