# Definição de pronto

## Produto

- Serviços, profissionais, disponibilidade, clientes e agenda operam localmente.
- Reserva concorrente não produz sobreposição; cancelamento/reagendamento são idempotentes.
- Motor cobre caminho feliz, entradas inválidas, expiração, indisponibilidade e atendimento humano.
- Telas essenciais têm carregamento, vazio, erro, sucesso e confirmação destrutiva.

## Engenharia

- Build debug, testes unitários/de banco, lint e verificações de migrations/segredos passam.
- APK debug é gerado e identificado por versão/hash.
- Outbox, deduplicação, retry, rate limit e circuit breaker são testados.
- Migrações preservam dados; encerramento/reinício não perde estado confirmado.
- Nenhum segredo ou dado pessoal integral aparece em código, artefatos ou logs.

## Comercial e operação

- Trial de sete dias, planos mensal/vitalício, dispositivo e cache assinado são testados localmente.
- RLS impede acesso cruzado; webhook é autêntico, idempotente e tolerante a reordenação.
- Exportação/exclusão funcionam inclusive após expiração.
- Instalação, suporte, privacidade, termos e release estão documentados.

## Evidência obrigatória

Cada item exige teste automatizado, saída de comando, inspeção registrada ou teste físico datado. Sem aparelho, Supabase externo, credenciais Mercado Pago ou keystore de release, declarar respectivamente `PENDING_PHYSICAL_VALIDATION`, validação externa pendente ou assinatura pendente. O estado final só pode ser `CONCLUÍDO`, `CONCLUÍDO COM VALIDAÇÕES EXTERNAS PENDENTES` ou `BLOQUEADO`.
