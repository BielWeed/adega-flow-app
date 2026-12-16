> Arquivado em 15/12/2026: o produto passou a venda única sem servidor (ver docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

# Conta no Android

A aba **Conta** usa Supabase Auth por HTTPS, com cadastro, confirmação de email quando exigida pelo servidor, login, renovação e saída. O APK sem configuração continua usando agenda, catálogo, exportação e simulador locais. Nenhum teste automatizado desta entrega cria conta, envia email ou efetua pagamento real.

## Configuração pública do build

Aplicar todas as migrations de `supabase/migrations/` e implantar as funções de `supabase/functions/` quando esses ambientes forem configurados. Conferir os contratos em `contracts/` e as variáveis de `.env.example`. Não apontar o APK para um projeto sem RLS e funções instaladas. Para o Android, usar uma chave **publishable** do projeto; a chave `service_role` e a chave privada ES256 pertencem exclusivamente ao backend.

O Gradle lê somente estas variáveis do processo, sem carregar `.env` automaticamente:

```powershell
$env:BARBER_FLOW_SUPABASE_URL = 'https://SEU_PROJETO.supabase.co'
$env:BARBER_FLOW_PUBLIC_SUPABASE_KEY = 'SUA_CHAVE_sb_publishable_'
$env:BARBER_FLOW_LICENSE_KEYS_JSON = Get-Content -Raw 'C:\CAMINHO\license-public-keys.json'
$env:JAVA_HOME = 'C:/Program Files/Android/Android Studio/jbr'
./scripts/barber-flow.ps1 check
```

Substitua os três valores de configuração antes de executar. O arquivo público tem formato `{"ID_DA_CHAVE":"BASE64_DO_SPKI_DER_PUBLICO"}`. O ID precisa corresponder ao `LICENSE_SIGNING_KEY_ID` do backend. O build aceita somente chaves públicas EC P-256 em SPKI e recusa JWK privado, PKCS#8 e chave Supabase secreta. Não colocar material privado nesse arquivo. Consulte [chaves Supabase](https://supabase.com/docs/guides/getting-started/api-keys).

## Comportamento e recuperação

O cadastro de barbearia/dispositivo é repetível por chave de solicitação. Uma consulta autenticada por instalação recupera os IDs após perda da sessão local, sem iniciar outro trial. Instalação usa UUID aleatório com SHA-256, sem IMEI. Revogação e identidades ambíguas são recusadas. Reinstalar o aplicativo perde essa identidade; entre como proprietário e use “Consultar minhas barbearias” para confirmar a transferência para a nova instalação.

Tokens ficam em arquivo privado fora do backup Android, cifrados com AES-GCM e chave do Android Keystore. Senhas não são persistidas. Erro de leitura/gravação bloqueia a licença até recuperação explícita. A saída remove sessão e cache local antes da revogação remota e informa quando esta não foi confirmada. Agenda local é preservada.

O cache só autoriza após verificação ES256 com chave pública fixada e IDs esperados. Licenças finitas expiram usando relógio monotônico no mesmo boot; após reinício, exigem consulta online. Vitalícia válida pode continuar offline após boot, mas consulta que confirme revogação remove o cache. Relógio atrasado além da tolerância bloqueia a autorização. Essa política conservadora não protege aparelho comprometido/root nem substitui validação física.

Checkout abre somente domínio HTTPS permitido do Mercado Pago e reaproveita a solicitação em caso de incerteza. A reconciliação já verifica recursos e concede licença contratualmente, com testes locais; um checkout cujo recurso se perdeu antes de persistir exige investigação privilegiada. **Validação sandbox, mensageria operacional e fluxo comercial físico de ponta a ponta continuam pendentes.** Não distribuir esta versão para cobrar clientes. Configuração: `BACKEND_SETUP.md`.

O teste técnico consentido `teste barber flow` permanece separado. A aba Conversas conecta o motor à notificação atual com licença válida, consentimento explícito e vínculo manual de cliente; validação do comportamento real do WhatsApp continua pendente.

## Troca de aparelho e checkout existente

No novo aparelho, entre com a conta proprietária, consulte as barbearias e confirme o destino. A chave da operação é salva antes da requisição; em falha de rede, repita a mesma solicitação. Enquanto o resultado estiver pendente, ativação, checkout novo e atualização da licença antiga ficam bloqueados. Não crie outra barbearia para contornar uma resposta incerta.

A transferência preserva plano, prazo e histórico financeiro, sem renovar o trial. Outros dispositivos são revogados no servidor. Um cache já emitido pode continuar válido offline até expirar ou verificar revogação, especialmente no plano vitalício; não há desativação remota instantânea. Checkout creating/uncertain e bloqueio administrativo exigem resolução antes da troca.

A agenda é transferida separadamente por exportação/restauração local. A confirmação remove vínculos locais de conversas e desativa consentimento operacional; os agendamentos locais são preservados. Confira a agenda antes de vincular clientes e autorizar novamente. Use “Retomar checkout existente” para abrir o mesmo recurso pronto no Mercado Pago, inclusive quando iniciado no aparelho anterior, sem criar outra intenção. Um resultado sem checkout pronto não prova ausência de operação incerta no provedor.

## Evidência ainda necessária

- Android Keystore, tela Conta e ciclo de vida em aparelho real.
- Confirmação de email e refresh/revogação contra Supabase hospedado.
- Cache assinado pelo Edge real e validado no aparelho.
- Checkout sandbox, webhook e concessão comercial de licença.

Testes com transporte substituível e chaves efêmeras verificam contratos e falhas; não representam validação externa.
