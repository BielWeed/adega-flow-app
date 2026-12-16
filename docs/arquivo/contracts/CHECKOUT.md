> Arquivado em 15/12/2026: o produto passou a venda única sem servidor (ver docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

# Checkout — contrato local, validação sandbox pendente

POST `/functions/v1/checkout`, Bearer de usuário Supabase com email confirmado.
JSON exato: `businessId`, `deviceId`, `key` (UUID estável da tentativa), `plan`
(`monthly` ou `lifetime`). Campos extras, preço, email e URL enviados pelo cliente
são recusados. Admin (owner/manager) do estabelecimento e dispositivo ativo são
verificados no servidor. Staff não inicia nem lê checkout.

Configuração somente backend: `SUPABASE_URL`, `SUPABASE_ANON_KEY`,
`SUPABASE_SERVICE_ROLE_KEY`, `MERCADO_PAGO_ACCESS_TOKEN`, `CHECKOUT_RETURN_URL`
(HTTPS controlado pelo proprietário), `MONTHLY_PRICE_CENTS` (padrão 1990),
`LIFETIME_PRICE_CENTS` (ausente desabilita vitalício). Moeda BRL.
Não coloque access token/service role no aplicativo. As credenciais não estão
configuradas nesta entrega; não houve transação ou chamada real ao Mercado Pago.

Resposta: `intentId`, `state`, `checkoutUrl`, `trialUntil`, `providerValidation`.
HTTP200 ready entrega link HTTPS Mercado Pago Brasil validado. HTTP409
trial_active informa fim do trial: nenhuma assinatura é criada durante o teste.
Não há cobrança agendada no término do trial; usuário deve iniciar checkout
após seu término. HTTP409 creating/uncertain exige conciliação; mesma key não
repete POST. Nova key, plano ou dispositivo não contornam intenção aberta.

Mensal usa preapproval pending sem cartão; vitalício usa preferência de item
único. O provider recebe external_reference igual ao UUID da intenção. Echo
de preço/moeda/referência é conferido quando retornado. Ausência de echo não
prova conciliação: providerValidation permanece pending, mesmo em ready.
Autorização, link aberto ou retorno do navegador NUNCA concedem licença.

Recuperação de creating/uncertain é explicitamente manual e privilegiada:
localizar recurso no painel/API do provedor pela external_reference; verificar
business/ator/dispositivo, plano, valor, BRL, retorno e estado do recurso;
registrar evidência e então reconciliar no backend. Não apagar intenção nem
alterar key para tentar novamente. Se não for possível provar ausência de
recurso, manter bloqueada. Recuperação automatizada de checkout sem recurso
persistido permanece pendente. O webhook já aplica pagamentos comprovados por
cadeia autenticada, conforme `PAYMENT_RECONCILIATION.md`. Não alterar state para
closed antes de provar cancelamento/encerramento do recurso externo.

Limites atuais: apenas checkout contratado e testado com fetch injetado;
permissão e dispositivo são conferidos antes de criar o recurso remoto. Uma
revogação concorrente após o claim não cancela um POST já em voo; exige
conciliação/cancelamento do recurso, sem conceder licença automaticamente.
A aba Conta e a reconciliação de contribuições pagas têm testes locais; integração
real e cobranças não foram executadas. URLs diferentes de mercadopago.com.br/www.mercadopago.com.br falham
fechadas até evidência sandbox e revisão explícita. Não segue redirects de API.

Testes: em `supabase`, `deno task check`, `deno task test`, `deno lint functions`;
PostgreSQL isolado: `bash supabase/tests/run-isolated-postgres.sh` em Ubuntu com
PostgreSQL16. Asserções RLS/claims executam no banco, não por mock.

Fontes oficiais consultadas:
- https://www.mercadopago.com.br/developers/pt/docs/subscriptions/integration-configuration/subscription-no-associated-plan/pending-payments
- https://www.mercadopago.com.br/developers/en/reference/online-payments/checkout-pro-preferences/create-preference/post
