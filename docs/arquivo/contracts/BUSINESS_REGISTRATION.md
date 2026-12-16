> Arquivado em 15/12/2026: o produto passou a venda única sem servidor (ver docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

# Provisionamento idempotente de estabelecimento

RPC autenticada `register_business`, via POST
`/rest/v1/rpc/register_business`, com Bearer Supabase e chave pública `apikey`.
Não recebe actor_id: o servidor usa exclusivamente `auth.uid()`.

```json
{
  "p_request_key": "UUID persistido antes da primeira tentativa",
  "p_name": "Nome do estabelecimento",
  "p_timezone": "America/Sao_Paulo",
  "p_installation_hash": "64 caracteres hexadecimais SHA-256"
}
```

A resposta é objeto JSON, não array:

```json
{"business_id":"UUID do estabelecimento","device_id":"UUID do dispositivo"}
```

O aplicativo deve persistir a chave e o payload antes da chamada e reutilizá-los
após timeout/erro de rede. Nome tem espaços nas extremidades removidos, deve ter
1 a 160 caracteres; hash aceita letras maiúsculas e é normalizado em minúsculas.
Fuso deve corresponder a `pg_timezone_names`; não há fallback silencioso.
Mesma chave por usuário e mesmo payload normalizado retornam os mesmos IDs.
Mudar nome, fuso ou hash com a mesma chave produz conflito. Chave é isolada por
usuário: não identifica cadastro de outra conta. Uma chave nova representa novo
estabelecimento e não deve ser usada apenas para repetir uma chamada incerta.

Cria atomicamente negócio, vínculo owner, dispositivo e registro de pedido.
Não ativa trial/licença nem cria cobrança. O registro de pedidos permite somente
leitura pelo ator; escrita é exclusiva da RPC privilegiada. Repetir um pedido
cujo dispositivo foi revogado é recusado e não o reativa.

Erros PostgreSQL `P0001`, com `message` estável:

| Mensagem | Significado |
|---|---|
| `not authenticated` | Sessão sem usuário autenticado |
| `invalid input` | Chave, nome, fuso ou hash inválidos/nulos |
| `profile missing` | Perfil de usuário ausente; requer correção no backend |
| `request conflict` | Chave já usada com payload diferente |
| `device revoked` | Pedido existente aponta para dispositivo revogado |

Role `anon` não tem EXECUTE (pode receber `42501` antes do corpo da função).
Erros de banco não previstos são propagados e a transação é revertida; cliente
deve mostrar mensagem genérica, sem exibir SQL/payload, e preservar chave para
repetição. A função legada `create_business` permanece por compatibilidade;
cliente novo usa exclusivamente esta RPC para tolerar repetição.

Validação local: `business_registration.sql` executa no PostgreSQL temporário do
runner `supabase/tests/run-isolated-postgres.sh`, cobrindo sucesso, repetição,
entrada inválida, isolamento, grants, revogação e rollback após falha de inserção
do dispositivo. Não houve execução em Supabase hospedado nem envio de email.

## Recuperação após perda da sessão

Antes de criar um novo registro, o Android chama `recover_business` com
`{"p_installation_hash":"SHA256 da instalação"}` usando a sessão autenticada.
A resposta é `{"found":false}` ou um objeto com `found: true`, `business_id`,
`device_id`, `request_key`, `name` e `timezone`. Os dados recuperados substituem
a entrada de novo cadastro; nenhuma licença é concedida pela recuperação.

A consulta exige a mesma conta e instalação. Dispositivo revogado, perda do
vínculo owner e mais de um cadastro para a mesma combinação geram erro;
o aplicativo não deve criar outra barbearia em resposta a esses erros.
Uma instalação nova não recupera automaticamente o aparelho anterior.
`business_recovery.sql` cobre esse contrato, isolamento e ausência de concessão.
