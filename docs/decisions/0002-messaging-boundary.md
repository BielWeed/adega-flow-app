# ADR 0002 — Fronteira de mensageria substituível

**Status:** aceito; viabilidade física pendente

## Decisão

O domínio depende de `MessagingAdapter`. No Android, a primeira estratégia é `NotificationListenerService` e ação `RemoteInput`; testes usam fake. Accessibility não é estratégia primária.

## Consequências

Mudanças no WhatsApp ficam isoladas e o motor é testável. A entrega não é garantida quando a notificação omite resposta; aparelho real e várias versões/fabricantes precisam de validação.
