> Arquivado em 15/12/2026: o produto passou a venda única sem servidor (ver docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

# Reconciliação de pagamento — contrato normalizado

`reconcilePaymentEvent({ type, resourceId }, deps)` recebe apenas tópico e ID
do envelope já autenticado. Não recebe status, valor ou identidade comercial do
webhook. `deps.get(path)` deve executar GET autenticado e limitado exclusivamente
na API do Mercado Pago, com timeout e sem redirects. O módulo não faz HTTP por
conta própria. `collectorId` é configuração obrigatória e confiável do vendedor;
`now()` fornece milissegundos UTC.

Callbacks de banco confiáveis:

- `findIntent(externalReference)` → `CheckoutIntent | null`: `id`, `plan`
  monthly/lifetime, `amount_cents`, `currency`, `provider_resource_id`, `state`.
- `findPayment(paymentId)` → `{ intent, invoiceId } | null`: vínculo já
  comprovado, necessário para reconsultar a fatura de um pagamento mensal.
  Nunca preencher com dados arbitrários do envelope.

Resultado discriminado:

| kind | Dados | Ação permitida |
|---|---|---|
| payment | `payment: NormalizedPayment` | Aplicar snapshot em transação idempotente |
| mandate | `checkout_id`, `provider_resource_id`, `status`, `provider_updated_at` | Registrar mandato; nenhuma concessão |
| deferred | `reason` | Manter pendência e reconsultar; nenhuma concessão |

`NormalizedPayment` contém exatamente: `checkout_id`, `payment_id`,
`invoice_id` (null no vitalício), `status`, `provider_updated_at`, `amount_cents`,
`refunded_cents`, `currency` (BRL), `period_start`, `period_end` (ambos null no
vitalício), `provider_resource_id` (preapproval mensal ou preferência vitalícia).

Status: approved, pending, rejected, cancelled, refunded, charged_back.
Autorização de pagamento ainda não capturado normaliza para pending. Qualquer
valor reembolsado normaliza para refunded, mantendo charged_back quando presente.
Uma contribuição exige approved e refunded_cents=0; o banco ainda precisa
conferir todos os vínculos e calcular o direito a partir dos pagamentos válidos.

Regras verificadas:

- Mensal: fatura autenticada → preapproval persistido → pagamento autenticado.
  Validar referências à intenção, IDs, preço, BRL, frequência mensal e recebedor.
  Evento payment mensal sem vínculo anterior de fatura devolve
  invoice_binding_missing; nunca adivinhar uma fatura ou somar mês por pagamento.
  Para pagamento já vinculado no ledger, a fatura pode apontar para uma tentativa
  posterior; o vínculo anterior autoriza reconsultar/reverter o payment ID antigo,
  preservando verificações de fatura, intenção, preapproval, preço e recebedor.
  O tópico de fatura usa sempre seu payment ID atual. Vários pagamentos podem
  referenciar uma fatura, mas o mesmo período nunca deve ser somado novamente.
- Vitalício: pagamento autenticado → merchant order autenticado; pedido deve
  conter aquele payment ID e a preference_id persistida, além de referência e
  recebedor corretos. Ausência de dados necessários falha fechada.
- Valores decimais aceitam string ou número JSON finito com no máximo duas
  casas; conversão em centavos sem arredondamento. Expoente textual, casas extras,
  negativo, excesso e valor divergente são recusados.
- Datas exigem ISO8601 com horário e fuso explícito, ano≥2000, dia válido e no
  máximo cinco minutos no futuro. Fim de período é derivado, portanto pode ser
  futuro. O período mensal usa debit_date em UTC mais um mês-calendário, mantendo
  horário e limitando o dia ao último do mês. Ex.: 31/01 → 28/02 ou 29/02.
- Intenção com recurso ainda não persistido/confirmado devolve checkout_not_bound.
  Estado closed permite reconsultar pagamentos antigos e seus estornos.

Outras pendências: intent_not_found e invoice_payment_missing. Rejeições de
contrato lançam `ReconciliationError("invalid_provider_resource")`, sem incluir
payloads. Erros dos callbacks devem ser tratados/redigidos pelo chamador.
Persistência, ordem de eventos e aplicação financeira pertencem à RPC do banco;
este módulo não concede licença e não marca evento processado sozinho.

Validação local utiliza fixtures e criptografia/autenticação em camadas separadas.
Sem chamadas reais ou credenciais. Formatos e configuração de notificações ainda
exigem validação sandbox antes de cobrar.

Fontes oficiais consultadas:
- https://www.mercadopago.com.br/developers/pt/reference/online-payments/subscriptions/get-authorized-payment/get
- https://www.mercadopago.com.br/developers/pt/reference/online-payments/subscriptions/get-preapproval/get
- https://www.mercadopago.com.br/developers/pt/reference/online-payments/checkout-api-payments/get-payment/get
- https://www.mercadopago.com.br/developers/pt/reference/online-payments/checkout-pro-preferences/merchant-orders/get-merchant-order/get
