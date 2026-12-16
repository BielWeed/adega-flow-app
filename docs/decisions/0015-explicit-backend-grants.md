# ADR 0015 — Privilégios explícitos com exposição automática desativada

Data: 2026-09-16. Estado: substituído em 15/12/2026 pela venda única sem servidor (docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

O projeto Supabase foi criado com exposição automática de novas tabelas e depois
teve essa opção desativada antes das migrations. A inspeção de `pg_default_acl`
confirmou ausência dos grants CRUD automáticos, com privilégios não CRUD residuais.
O runner isolado anterior concedia ALL por padrão e mascarava a dependência de
`service_role` para inserir/consultar eventos e registrar erros de reconciliação.

A migration 008 substitui explicitamente a ACL de `payment_events` para esse papel:
SELECT, INSERT e UPDATE apenas em `processing_error`. Conclusão de evento e mudanças
de licença continuam em RPCs privilegiadas. Revoga também o acesso direto à
sequência de auditoria, usada pelos RPCs como proprietário. Nenhum acesso extra é
concedido a `anon` ou `authenticated`; RLS permanece habilitado.

O runner passa a reproduzir os privilégios residuais sem conceder CRUD. A nova
suíte exerce operações como `service_role`, além de checar recusas; antes da
correção houve nove falhas em 24 asserções, incluindo erro PostgreSQL 42501. Com a
migration, a suíte completa e os três cenários concorrentes passaram no PostgreSQL
isolado. Verificação hospedada deve confirmar ACLs, RLS e histórico de migrations
após aplicação; o dry-run sozinho não comprova execução.

Referência: https://supabase.com/changelog/45329-breaking-change-tables-not-exposed-to-data-and-graphql-api-automatically
