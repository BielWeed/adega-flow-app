# Arquitetura

## Visão geral

```text
Compose UI -> controladores/casos de uso -> Room e interfaces de domínio
                                       |-> motor de conversa puro
                                       |-> MessagingAdapter
Room/SQLite <- repositórios locais <- outbox/auditoria/deduplicação
AndroidNotificationMessagingAdapter <- NotificationListenerService/RemoteInput
ActivationController -> código de ativação assinado, conferido offline (sem servidor)
```

## Limites

- **Domínio:** Kotlin puro, datas inequívocas, fuso padrão `America/Sao_Paulo`, dinheiro em centavos, transições explícitas e sem dependência Android.
- **Dados locais:** Room, transações e índices para impedir sobreposição por profissional; repositórios expostos como interfaces; migrations testadas.
- **Mensageria:** `MessagingAdapter` possui implementação fake e Android. O listener filtra pacotes permitidos, normaliza, deduplica, localiza `RemoteInput` e responde via `PendingIntent`. Accessibility não integra o caminho primário.
- **Entrega:** outbox persistente com chave idempotente, retry com backoff limitado, limite por conversa e circuit breaker.
- **Sem servidor:** desde 15/12/2026 não há backend. A licença é um código de ativação ES256 emitido pela ferramenta do dono (`license-tool`) para o código do aparelho e conferido no aparelho, sem rede. Agenda, clientes e conversas não dependem da rede.

## Modelo operacional

O evento recebido é redigido antes de diagnóstico, deduplicado e rejeitado se globalmente pausado, em conversa humana ou reconhecido como resposta própria. O motor carrega estado, aplica uma transição determinística, persiste estado e mensagens da outbox na mesma fronteira transacional. O processador do listener despacha usando snapshot atual e registra somente metadados seguros. Não existe worker autônomo com garantia de entrega após reboot: nova notificação compatível é necessária.

## Segurança

- `service_role`, token do Mercado Pago e chave privada de licença ficam exclusivamente no backend.
- Licença é um documento assinado; o APK contém somente chave pública. Mensal possui tolerância offline configurável; vitalícia pode verificar revogação quando online.
- Checkout abre URL HTTPS validada no navegador; retorno não concede licença por parâmetros locais. O aplicativo consulta o backend explicitamente. Não há handler de deep link de autenticação/licença nesta versão.
- Webhooks validam autenticidade, armazenam hash/chave única e reconciliam eventos fora de ordem.
- Exportação e exclusão continuam disponíveis com licença expirada.

## Restrições conhecidas

A forma das notificações e a disponibilidade de `RemoteInput` são controladas pelo WhatsApp Business e pelo fabricante Android. A validação em aparelho real permanece obrigatória e o adaptador deve continuar substituível.

## Decisões

Consulte [`decisions/0001-offline-first.md`](decisions/0001-offline-first.md), [`decisions/0002-messaging-boundary.md`](decisions/0002-messaging-boundary.md) e [`decisions/0003-backend-boundary.md`](decisions/0003-backend-boundary.md).
