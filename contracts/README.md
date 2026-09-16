# Contratos comerciais

Os esquemas JSON definem o cache de licença assinado e o envelope mínimo aceito do
webhook. As fixtures são dados sintéticos; não são respostas capturadas de clientes.

O cache é um JWS ES256. O aplicativo deve embutir somente a chave pública, validar
assinatura, `deviceId` e `expiresAt`, e pausar a automação se a validação falhar.

Para `plan=lifetime` e `status=active`, `expiresAt` é `null`: o direito vitalício
não exige reconexão periódica. Trial e mensal exigem uma data de expiração.
`null` em outro plano é inválido. O aplicativo deve verificar assinatura,
estabelecimento, dispositivo e status antes de interpretar essa ausência de prazo.
Uma consulta online pode detectar revogação; renovar o cache não condiciona o
uso offline da licença vitalícia. O backend nunca assina licença vitalícia com
status diferente de `active` ou com `revoked_at` preenchido.

## Verificação local e limites atuais

Em `supabase/`, execute `deno task check` e `deno task test`. Na raiz,
execute `python -m unittest discover -s contracts/tests -v`.
O teste Deno executa HMAC real com segredo sintético, verifica segundos e
milissegundos, replay, troca de recurso e expiração de licença. Não valida
entrega real de notificações do Mercado Pago.

O webhook exige `data.id` na query, igual ao recurso do corpo, e valida o
manifesto documentado pelo provedor. Referência:
https://www.mercadopago.com.br/developers/pt/docs/wallet-connect/notifications

A migração `20260916000200_security_hardening.sql` restringe atualizações de
marcadores de trial, identidade de dispositivo e papéis; serializa trials pelo
usuário proprietário; e aplica eventos e estados comerciais na mesma transação.
`supabase test db` verifica privilégios e isolamento entre dois usuários reais
de teste. Também há execução isolada via PostgreSQL 16 no Ubuntu WSL:
`bash supabase/tests/run-isolated-postgres.sh`. O script cria cluster temporário,
sem TCP, aplica migrations, executa pgTAP e encerra o servidor ao sair.
As verificações atuais estão registradas em
`supabase/tests/last-pgtap-result.txt`: RLS, privilégios, trial exato de sete dias,
repetição, duplicata de pagamento, ordenação e recusa de recurso não vinculado.
A tabela `auth.users` e `auth.uid()` são bootstrap mínimo compatível; o serviço
HTTP Supabase não foi exercitado. O runner também verifica concorrência com conexões reais para trial/checkout e reconciliação financeira.

O webhook usa o registro de pagamentos da migration 006. Confere a cadeia de
recursos autenticados, intenção persistida, preço, moeda e recebedor antes de
aplicar a contribuição paga. A RPC legada perdeu permissão para `service_role`.
Sem vínculo comprovado, preserva a pendência. Autorização do mandato não concede
período; a data da fatura determina o intervalo mensal. Detalhes em
`PAYMENT_RECONCILIATION.md`; operação externa em `docs/BACKEND_SETUP.md`.

Revogação impede emissão de novos tokens. Trial e mensal permanecem limitados
pela expiração assinada. Uma licença vitalícia já assinada não possui prazo:
revogação só pode ser observada quando o dispositivo se reconecta. Revogação
instantânea offline não é garantida.
