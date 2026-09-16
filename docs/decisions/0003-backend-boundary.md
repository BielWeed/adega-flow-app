# ADR 0003 — Backend comercial mínimo

**Status:** aceito

## Decisão

Supabase contém somente identidade, estabelecimentos, associações, dispositivos, licenças, assinaturas, pagamentos e auditoria comercial. Operações privilegiadas e webhooks usam Edge Functions; tabelas expostas usam RLS.

## Consequências

Reduz coleta e dependência de rede. Segredos permanecem no servidor e o app usa cache de licença assinado. Backup remoto e sincronização operacional não fazem parte do MVP.
