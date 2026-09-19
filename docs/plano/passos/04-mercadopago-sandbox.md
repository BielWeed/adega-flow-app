---
passo: 4
titulo: Mercado Pago em sandbox ponta a ponta
arquitetura: github-spec-kit
estado: pendente
pedido: |
  Validar em sandbox a integração comercial com o Mercado Pago usando o fluxo github-spec-kit
  (/spec-init, /spec-requirements, /spec-design, /spec-tasks, /spec-impl): credenciais de
  sandbox emitidas externamente pelo dono, segredos configurados nas Edge Functions conforme
  `docs/BACKEND_SETUP.md` (nunca no APK, Gradle ou commits), webhook autenticando origem,
  idempotente e tolerante a eventos fora de ordem, trial de sete dias iniciando na ativação
  real do negócio, planos mensal/vitalício, checkout com retorno e recuperação de checkout
  existente, e expiração pausando a automação sem bloquear exportação. As migrações e políticas
  RLS do Supabase devem ser testadas contra o stack local (ou sandbox) antes da validação
  hospedada. Cada verificação só conta com saída de comando registrada. Atualizar
  `docs/PAYMENT_RECONCILIATION_PLAN.md`, `docs/ACCOUNT_SETUP.md` e o roadmap. Concluído
  somente com a validação sandbox registrada; hospedagem em produção continua pendente e deve
  ser declarada como tal.
