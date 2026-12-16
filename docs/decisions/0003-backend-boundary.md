# ADR 0003 — Backend comercial mínimo

**Status:** substituído em 15/12/2026 pela venda única sem servidor (docs/superpowers/specs/2026-12-15-ativacao-offline-design.md)

## Decisão

Supabase contém somente identidade, estabelecimentos, associações, dispositivos, licenças, assinaturas, pagamentos e auditoria comercial. Operações privilegiadas e webhooks usam Edge Functions; tabelas expostas usam RLS.

## Consequências

Reduz coleta e dependência de rede. Segredos permanecem no servidor e o app usa cache de licença assinado. Backup remoto e sincronização operacional não fazem parte do MVP.
