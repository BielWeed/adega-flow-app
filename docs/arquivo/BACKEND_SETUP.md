> Arquivado em 15/12/2026: o produto passou a venda única sem servidor (ver docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

# Configuração externa e validação sandbox

Estes comandos são instruções para o responsável pelo ambiente. **Não foram executados contra projeto hospedado nesta entrega.** Escolha primeiro um projeto de teste, sem clientes reais. Backend e aplicativo usam configurações distintas; nunca copiar secrets de Edge para Gradle.

## Supabase de teste

Na raiz do repositório, com Supabase CLI instalado e conta autorizada:

```powershell
supabase login
supabase link --project-ref SEU_PROJECT_REF_DE_TESTE
supabase db push --dry-run
```

Revise as migrations 001–007 e o projeto mostrado pelo CLI. Depois de autorizar a aplicação ao projeto de teste:

```powershell
supabase db push
Copy-Item supabase/backend-secrets.example .env.backend
```

Preencha o arquivo ignorado `.env.backend` localmente: JWK privado ES256 P-256 e seu `kid`, credenciais sandbox do Mercado Pago, ID numérico do recebedor da mesma conta, segredo de webhook e URL HTTPS de retorno controlada pelo responsável. A chave pública correspondente é SPKI DER em base64, configurada separadamente no Android conforme `ACCOUNT_SETUP.md`. Não inventar IDs/credenciais nem compartilhar arquivo privado.

```powershell
supabase secrets set --env-file .env.backend
supabase functions deploy license-cache
supabase functions deploy checkout
supabase functions deploy mercado-pago-webhook
```

`config.toml` exige JWT para conta/licença/checkout. O webhook usa `verify_jwt=false` porque autentica o provedor por HMAC próprio; essa exceção não deve ser copiada para outros endpoints. As funções de conta também verificam o usuário no Auth. [Autorização de Edge Functions](https://supabase.com/docs/guides/functions/auth-headers).

Configure confirmação de email e entrega de email do projeto. O usuário confirma pelo link do Supabase e volta para entrar no aplicativo; não há concessão de licença via deep link.

## Mercado Pago sandbox

Cadastre o endpoint `https://SEU_PROJECT_REF.supabase.co/functions/v1/mercado-pago-webhook` no ambiente de teste e os tópicos `payment`, `subscription_preapproval` e `subscription_authorized_payment`. Verifique que a notificação entrega `data.id` na query, `x-request-id` e `x-signature`, conforme contrato do provedor. Não executar compras com credenciais de produção.

Validar na conta de teste: autorização sem pagamento não libera licença; pagamento aprovado mensal/vitalício libera somente a intenção correta; duplicatas não estendem prazo; rejeição, estorno parcial/total e chargeback atualizam a contribuição; outra compra paga não é apagada por um estorno antigo. Mandato cancelado não apaga período já quitado. Testar a assinatura da licença no aparelho e o preço mostrado no checkout.

O trial dura sete dias desde a ativação; checkout pago fica bloqueado durante esse período. Não há cobrança automática ao terminar o trial. Preço vitalício ausente desabilita essa compra. Período mensal é ancorado na data da fatura, em UTC, conforme `contracts/PAYMENT_RECONCILIATION.md`; revisar essa regra e a oferta antes de piloto.

## Evento pendente

O webhook mantém evento pendente quando não encontra vínculo comprovado e retorna erro para permitir nova entrega. A ferramenta abaixo permite inspecionar um evento específico. Configure no processo `SUPABASE_URL`, `SUPABASE_SERVICE_ROLE_KEY`, `MERCADO_PAGO_ACCESS_TOKEN` e `MERCADO_PAGO_COLLECTOR_ID`, sem imprimi-los. Execute a partir de `supabase/`:

```powershell
deno run --allow-env --allow-net tools/reconcile-pending.ts --event-id UUID_DO_EVENTO
```

O comando acima só consulta o estado salvo. Após conferir a pendência, a aplicação explícita reconsulta os recursos do provedor e usa as mesmas RPCs transacionais do webhook:

```powershell
deno run --allow-env --allow-net tools/reconcile-pending.ts --event-id UUID_DO_EVENTO --apply
```

Não cria nem repete checkout/cobrança. Código 0 significa aplicado/já processado, 2 continua pendente, 1 indica erro redigido. Um checkout `creating/uncertain` cujo recurso nunca foi persistido ainda exige investigação privilegiada no provedor; não apagar intenção nem gerar outra chave para tentar novamente. Um período ainda futuro não autoriza antecipadamente e deve ser reconsultado após seu início.

O stack hospedado, credenciais sandbox, emails e teste físico permanecem pendentes. Os testes locais usam fixtures e PostgreSQL isolado; não comprovam estes passos externos.
