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

## Pendências separadas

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
