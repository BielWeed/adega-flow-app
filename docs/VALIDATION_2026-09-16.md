# Evidência do incremento: ações de conversa e restauração

Verificado localmente em 16/09/2026. Este é um marco de implementação, não uma versão comercial concluída.

## Android

Com JDK 21 do Android Studio e SDK local configurado:

```powershell
$env:JAVA_HOME='C:/Program Files/Android/Android Studio/jbr'
./scripts/barber-flow.ps1 check
```

Resultado: `BUILD SUCCESSFUL in 27s`; **106 testes, zero falhas, erros ou ignorados**. Lint: zero erros e 11 avisos. APK debug gerado em `android-app/build/outputs/apk/debug/android-app-debug.apk`.

SHA-256 deste APK: `5B9D8C1E17B24BC8BC39DCD33B41965C0BF9D23140FC3C92104774BC24FECEFC`.

Testes cobrem ações restritas ao cliente, confirmação explícita, conflitos, repetição tardia de reagendamento, cancelamento anterior descartado após seleção inválida, migração Room 3→4, restauração atômica, limites, histórico, falha de inserção e distinção entre restauração concluída e falha posterior nas preferências. A revisão independente releu código e resultados antes do commit.

## Limite do script Bash e do backend

`bash ./scripts/check.sh` foi executado: a etapa Android passou, mas o script encontrou Supabase CLI e tentou conectar ao serviço completo em `127.0.0.1:54322`, que não estava ativo. O comando terminou com código 1 por conexão recusada. **Não é registrado como aprovado.**

Antes deste incremento Android, o runner `supabase/tests/run-isolated-postgres.sh` executou as migrations e **24 testes pgTAP aprovados** em PostgreSQL 16 temporário no WSL. Não depende de Docker. Isso verifica banco e políticas com um esquema Auth mínimo; não é uma execução do stack Supabase completo. Docker Desktop falhou ao acessar/remover o socket `sailor-ingest.sock`; a causa é indeterminada. Não foi restaurado nem reiniciado.

## Pendências naquele incremento de 106 testes (histórico)

- Internas: integração de conta/licença/checkout no Android, reconciliação comercial, motor nas notificações reais, recuperação operacional e atualização segura.
- Externas: teste físico WhatsApp Business (`PENDING_PHYSICAL_VALIDATION`), Supabase hospedado, Mercado Pago sandbox, chave de assinatura de release e revisão jurídica.

Não houve envio real de mensagem, cobrança, deploy ou instalação em aparelho nesta verificação.

## Incremento seguinte: verificador isolado de licença

Após acrescentar o verificador ES256, o mesmo comando PowerShell terminou com `BUILD SUCCESSFUL in 27s`: **111 testes, zero falhas/erros/ignorados**, lint sem erros e APK recompilado. SHA-256 deste novo APK: `3D66FDB68AC1DED63B3D284B1F6E49243BC19844C61112EDBF6682574203A3FB`.

O teste de assinatura usa o formato P1363 do provedor JVM; a revisão independente também confirmou em Deno que WebCrypto emite assinatura JOSE de 64 bytes. Ainda não foi executado um teste completo de Edge Function hospedada até Android físico. As integrações de conta/cache/automação continuam pendentes conforme ADR 0006.

## Incremento seguinte: criação protegida de checkout

O coordenador executou `deno task check`, `deno task test` e `deno lint` a partir de `supabase`: três entrypoints verificados, **9 testes aprovados** e oito arquivos verificados pelo lint. Contratos Python: **4 testes aprovados**.

O runner isolado passou **53 asserções pgTAP** (24 da base e 29 de checkout) e um teste de concorrência com duas conexões PostgreSQL reais: `PASS concurrent trial and checkout: no deadlock, trial active, no provider claim`. A revisão encontrou ativação de trial após checkout aberto e um deadlock por ordem de locks; ambos foram reproduzidos antes da correção. As guardas agora cobrem ambas as ordens, e os locks seguem perfil antes de estabelecimento. O script de concorrência recusa execução fora do cluster temporário configurado pelo runner; a recusa foi exercitada antes de qualquer `psql`.

Esses testes não chamam Mercado Pago nem Supabase hospedado. O endpoint entrega somente intenção/link de checkout: não vincula webhook, não concede licença e não confirma pagamento. Trial vigente impede criação de checkout pago. Recuperação de resultado incerto é manual e privilegiada; não há repetição automática do POST ao provedor. Detalhes e configuração: `contracts/CHECKOUT.md`.

## Incremento seguinte: conta Android e recuperação

`./scripts/barber-flow.ps1 check`: `BUILD SUCCESSFUL in 40s`, **148 testes, zero falhas/erros/ignorados**; lint **0 erros e 11 avisos**; APK SHA-256 `6A9241886B4EDEBBEAB5A00CA8E9486ACD168CBEAE16535277C062499C848E70`. Inclui 17 testes de controlador, 10 de contrato HTTP e 10 de armazenamento. Os demais testes anteriores continuam aprovados.

Regressões reproduzidas antes de corrigir: publicação de arquivo que indicava sucesso sem gravar no SDK34; licença vitalícia que sobrevivia à resposta definitiva de revogação/ausência; perda de identidade ao limpar sessão ou trocar A→B→A; plano indisponível que bloqueava outra escolha sem haver intenção criada. Criptografia dos testes usa chave AES efêmera JVM; Android Keystore físico permanece pendente.

PostgreSQL 16 isolado: **84 asserções pgTAP** (24 base, 29 checkout, 22 cadastro, 9 recuperação) e concorrência real aprovadas pelo coordenador. Uma primeira tentativa falhou na preparação do download de pgTAP; nenhuma asserção rodou nela. A execução seguinte reproduziu o RED da recuperação ainda ausente; após implementar a função, a suíte passou. Docker Desktop não foi iniciado nem restaurado por este incremento.

`deno task check`, `deno task test` (9 aprovados), `deno lint functions` (8 arquivos) e contratos Python (4 aprovados) passaram. Configuração sintética inválida de chave de licença foi recusada pelo Gradle antes de gerar código. `git diff --check` passou.

`bash ./scripts/check.sh` foi repetido: Android aprovado, stack Supabase local indisponível em 54322, código 1. Essa verificação completa continua **não aprovada**; os 84 testes isolados têm escopo distinto e não equivalem ao stack Supabase completo. Nenhuma chamada real de cadastro, email, checkout ou webhook foi realizada.

Revisão independente cobriu os arquivos da conta, build público, armazenamento e RPCs. A aba Conta compila e trata estados de configuração, autenticação, erro, recuperação e checkout; ainda não houve inspeção visual em aparelho. Configuração e limitações: `ACCOUNT_SETUP.md`. Permanecem trabalho interno de reconciliação comercial/mensageria operacional e validações externas, não apenas bloqueios externos.

## Incremento seguinte: reconciliação financeira

Coordenador executou `deno task check` (três funções e operador), `deno task test` (**25 aprovados**) e `deno lint` (**15 arquivos**, sem achados). O normalizador foi testado inicialmente em RED pelo implementador e após correções de estorno de tentativa antiga e alias `canceled`. O adaptador compartilhado usa Supabase SDK real com fetch substituído nos testes; não conecta a serviço externo.

PostgreSQL isolado: **121 asserções pgTAP aprovadas**, incluindo **37 financeiras**. Função/ledger ausentes foram observados em RED antes da implementação. Dois testes de conexões concorrentes terminaram com PASS: trial × checkout e pagamento aprovado mais novo × pendente antigo. O segundo verifica ledger, versão, licença única, vencimento e dois eventos processados no banco após commit.

O mesmo comando Android `./scripts/barber-flow.ps1 check` terminou com `BUILD SUCCESSFUL in 1s` usando cache; não houve mudança Android neste incremento. Mantém evidência de 148 testes e APK SHA-256 `6A9241886B4EDEBBEAB5A00CA8E9486ACD168CBEAE16535277C062499C848E70`. O limite do `check.sh` com stack Supabase ausente continua o descrito acima.

Revisor independente reexecutou Deno, conferiu logs SQL e fluxo financeiro. Gitleaks local sobre histórico: seis commits, nenhum segredo encontrado. Documentação de ambiente externo: `BACKEND_SETUP.md`; contrato: `contracts/PAYMENT_RECONCILIATION.md`. Ferramenta de evento pendente somente foi verificada por typecheck/ajuda/testes do adaptador; não foi aplicada a evento real.

Limites: sandbox, Supabase hospedado, Keystore/aparelho e WhatsApp reais continuam pendentes. Checkout cujo recurso nunca foi persistido exige investigação privilegiada; esta entrega não repete cobrança incerta. O motor operacional ainda não está conectado ao WhatsApp. Não é release comercial concluída.

Gitleaks também verificou a árvore integral preparada para commit: nenhum segredo encontrado. A primeira análise confundiu a linha seguinte de variáveis vazias dos exemplos com valor secreto; comentários separaram esses campos, sem excluir regras ou arquivos da análise. Contratos Python continuam com quatro testes aprovados.

## Incremento seguinte: integração operacional de conversas

`./scripts/barber-flow.ps1 check`: **BUILD SUCCESSFUL in 32s**, **185 testes, zero falhas/erros**, lint **0 erros e 11 avisos**. APK SHA-256: `0A9E78C01795ABA7784F833418A4B040EF03F069490FD6F2AF1C696C3DFAB62F`. As 37 verificações adicionais cobrem parser (9), processamento operacional (15), vínculo/backup (5), adaptador Android (2), gates do motor/outbox (3) e consentimento/limite/circuit breaker (3).

RED confirmado antes das correções: gates ignorados; parser ausente; vínculo ausente; processamento ausente; confirmações recebidas durante pausa reaproveitadas; rollback por snapshot alterado; confirmação fora de ordem; transferência humana desfeita por outra entrada do lote; resposta própria atrasada descartada pelo watermark; limite/circuit breaker ausentes. As correções passaram na suíte integrada. Dois erros de lint na conversão de Person foram corrigidos por API pública e guard de versão, sem baseline ou supressão da verificação.

Migrações legadas até Room v5 e restauração foram executadas: novos vínculos não são restaurados; agenda e dados comerciais permanecem exportáveis. O teste de adaptador usa PendingIntent de broadcast local em Robolectric e um shadow explícito do Binder de perfil; não é prova de WhatsApp real. Nenhuma mensagem externa foi enviada.

`bash ./scripts/check.sh` repetido: testes Android em cache aprovados, falha posterior de conexão ao stack Supabase ausente em `127.0.0.1:54322`, código 1. A verificação Bash completa segue não aprovada. Backend não foi alterado; resultados SQL/Deno do marco anterior não foram reexecutados nem apresentados como execução nova. `git diff --check` aprovado.

Revisão independente encontrou e acompanhou correções de snapshot antes de alterar agenda, geração de vínculo até o efeito, watermark e atendimento humano. Persistem limitações explícitas no ADR0010: pausa diante de mensagem própria inédita, compatibilidade física pendente e ausência de retry automático. Roteiro físico atualizado para a integração. Ainda existem pendências internas de produto; não é release comercial concluída.

## Incremento seguinte: backoff limitado e onboarding

`./scripts/barber-flow.ps1 check`: **BUILD SUCCESSFUL in 34s**, **192 testes, zero falhas/erros/ignorados**, lint **0 erros e 11 avisos**. APK SHA-256 `E63BE1E4E9F09DC1ADD8835F2BADBD83BB612F029C34584E1900B3699C898924`. Novos testes: dois de dispatcher (backoff/limite e proibição de repetir falha incerta), um de reabertura Room/recuperação sem repetir transição e quatro de prontidão do onboarding. RED reproduzido nos comportamentos novos antes de implementar; suíte integrada GREEN.

Room v6, migrações legadas e restauração até formato6 passaram. Revisão independente examinou snapshot, vínculo, limite de claims e guia inicial; nenhum bloqueante identificado. A orientação não inicia trial, cria dados fictícios ou autoriza mensagens. O reenvio é limitado a Unavailable comprovadamente sem efeito; o ADR0011 complementa a política anterior. Reinício precisa de nova notificação compatível, sem garantia de execução autônoma em segundo plano.

`bash ./scripts/check.sh` continua sem aprovação integral: Android passa, conexão ao stack Supabase inativo na porta54322 falha. Backend permanece no checkpoint de testes descrito anteriormente. Nenhuma mensagem, login, email ou cobrança externa foi realizada.

## Incremento seguinte: diagnóstico e transferência de aparelho

Coordenador executou `./scripts/barber-flow.ps1 check`: **BUILD SUCCESSFUL in 23s**, **204 testes, zero falhas/erros**. APK SHA-256 `9360FAE80C8D84362EA2C8F53BD9C7D308166248CEEB3D276CB2C06C57E8F114`. Os novos testes cobrem diagnóstico sem conteúdo pessoal, contratos HTTP, persistência da transferência pendente, recuperação sem novo checkout, registro protegido v1 e recusa de token do aparelho anterior.

PostgreSQL16 isolado: **180 asserções pgTAP aprovadas**, das quais59 novas. Passaram concorrência trial/checkout, reconciliação fora de ordem e transferência contra trial/checkout, outra transferência e pagamento. A nova suíte demonstra transferência primeiro; não demonstra a ordem inversa. Nenhum banco externo foi alterado. Contratos Python: quatro testes aprovados.

Revisão independente sem bloqueantes remanescentes; texto de diagnóstico corrigido para indicar contagens que incluem simulador. Deno não mudou neste incremento; resultados anteriores não são nova execução. `bash scripts/check.sh` novamente passa Android e falha na conexão ao stack Supabase ausente em54322; não aprovado integralmente. Docker não foi reiniciado nem declarado corrigido. Validação hospedada, física e checkout sandbox continuam pendentes.

## Incremento seguinte: configuração, métricas e atualização

`./scripts/barber-flow.ps1 check`: **BUILD SUCCESSFUL in45s**, **222 testes Android sem falhas/erros**, lint **0 erros e11avisos**. SHA-256 APK `D5CD130391216BFAFC9FEC27B5C8B71FF0333CF3792C1C74354CBECE14CD1731`. As18adições cobrem9cenários de configuração/métrica/migração e9de atualização/verificação/transporte. RED observado na ausência do verificador e nas9falhas das configurações antes de implementar; GREEN direcionado e integrado registrados. A camada HTTP usa conexão substituída, sem acesso a servidor real.

Configuração inválida de chave pública de atualização foi recusada pelo Gradle antes do build, conforme esperado. Backup e migrações legadas atéRoom7 passaram na suíte. Métricas participam da transação e requerem consentimento; restauração não o reativa. Consulta de atualização não baixa APK e não compara seus bytes; limites explícitos em UPDATE_CHANNEL.md.

`bash scripts/check.sh` novamente passa Android e falha no stack Supabase inativo54322; sem aprovação integral. Backend não foi alterado nem reexecutado neste incremento. Revisão do conjunto identificou entidades locais de lembrete/auditoria ainda necessárias, portanto o produto não foi declarado concluído.

Revalidação final após texto de métricas e limite ASN.1 DER: BUILD SUCCESSFUL in33s, 222 testes verdes; revisão independente sem bloqueantes. APK final deste marco SHA-256: 25BF1C46C23D9F765C8917582BFC90A5D64128C5796520523F6457E3EC9639A2. Gitleaks na árvore integral preparada: nenhum segredo encontrado.

## Fechamento local: lembretes, auditoria e Hilt

Primeira integração Room8/Hilt passou em2m31s. Os9testes novos de dados foram observados em RED antes da implementação. Em seguida foram acrescentados consulta limitada de lembretes e verificação específica da identidade do banco injetado; o teste original de abertura da Activity API28 foi preservado, com novo teste API34.

A tentativa conjunta debug/release falhou internamente no analisador Kotlin FIR do lint, em AccountControllerTest não alterado. Não foi ignorada nem suprimida. O coordenador separou variantes e executou `./gradlew.bat --no-daemon --max-workers=1 :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug`: **BUILD SUCCESSFUL in1m37s**, **233 testes, zero falhas/erros/ignorados**, lint **0 erros e11avisos**.

APK debug SHA-256 `AACE1F1BB0C0C20323AA3190408C30F3D70F017770FA1DF1E1473050AE6DDF9F`. `apksigner verify --verbose` confirmou assinatura APKv2 com um signatário debug; isso não é assinatura comercial do proprietário. ADB novamente sem aparelhos. Revisor conferiu o resultado e encerrou os achados de aviso incompleto da restauração e consulta ilimitada de lembretes. Nenhum bloqueante conhecido remanescente nesse escopo.

Auditoria e reserva compartilham transação; cancelamento/reagendamento cancelam lembretes pendentes. Repetição não duplica registro, estados terminais não reativam. Restauração aceita2–8 e não importa acompanhamento/auditoria; diálogo informa exclusões e reset de consentimentos. Hilt2.52 resolveu e compilou com as versões escolhidas; motor continua independente de Android.

O comando separado `./gradlew.bat --no-daemon --max-workers=1 :android-app:assembleRelease` passou em1m2s e gerou APK **sem assinatura**; não é instalável/distribuível como release comercial. `bash scripts/check.sh` foi repetido antes do commit: Android em cache passou, stack Supabase54322 indisponível novamente, exit1. Não houve tentativa de reiniciar/resetar Docker. O diretor confirmou fechamento das duas lacunas da Fase2 e aprovou encerrar a entrega local com validações externas pendentes, mantendo o portão comercialF aberto.

Gitleaks sobre a árvore integral preparada para o commit final: nenhum segredo encontrado (960031 bytes analisados). `git diff --check` aprovado. A revisão e o diretor encerraram sem nova pendência interna essencial identificada; as limitações externas estão reunidas no relatório final.
