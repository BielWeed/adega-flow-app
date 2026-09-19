# Passagem para o ZCode — Barber Flow

## Estado da instalação física (19/09/2026)

APK 0.3.0/código 4 instalado no aparelho do dono por `adb install -r` (sem desinstalação;
`firstInstallTime` de 16/09 intacto, dados preservados — confirmação do dono: "os dados estão
lá, tá tudo certo"). Evidência completa, incluindo a divergência de SHA-256 do artefato frente
ao hash antes documentado (artefato original removido do disco; binário verificado por aapt,
apksigner e strings do conserto da pendência 4), em `docs/VALIDATION_2026-09-19.md`. Falta para
fechar o passo 1 do plano (`docs/plano/plano.md`): confirmação do dono do conserto da mensagem
de seleção duplicada em fluxo de reserva. O hash deste documento refere-se à cópia local em
`Documents/Codex/...`, que não existe mais; o APK atual desta sessão tem SHA-256
DD0BAEAB3512A994B486A9D7BBC11E1D7CEAC8A31013E43F792C3DAA4AC24E27.

## Repositório e branch

Pasta local: `C:/Users/Gabriel/Documents/Codex/2026-09-15/prior-conversation-with-codex-conversation-role/outputs/barber-flow`.
Branch de trabalho: `codex/jornada-navegacao`. O commit que contém este arquivo encerra a etapa; consulte `git log -1 --oneline`.
Nenhum merge ou deploy. Remoto origin: https://github.com/BielWeed/bgod.git, informado pelo Gabriel no fechamento. Branch de trabalho enviada. A main existente no remoto foi preservada; a branch local tem histórico próprio, não houve integração entre os históricos.

## Concluído nesta etapa

- Jornada semanal com chips de dias, seleção de horas 24h, intervalo opcional e seções expansíveis.
- Calendário e datas dd/MM/yyyy para folgas/bloqueios; dia inteiro respeitando o fuso local.
- Validação de sobreposição e salvamento atômico de vários dias; edição preserva janelas irmãs. Sem migração de banco.
- Menu lateral com todos os destinos; atalhos Painel, Agenda e Conversas no topo.
- Entrada de login antes da área operacional, sessão persistida reaproveitada e opção explícita de agenda local sem login.
- Transição de login/logout aguarda a operação de conta; não alterado protocolo de licença/autenticação.
- Versão preparada 0.3.0/código 4. Não instalada no telefone nesta etapa.
- Retificado o relato da 0.2.1: o runner instrumentado desinstalou o app e perdeu dados. A licença e o cliente foram recuperados pelo usuário; nunca repetir esse procedimento no aparelho de uso.

## Pendências (não iniciar automaticamente)

1. Validar visualmente menu, login, calendário, relógio, teclado, rotação e fonte ampliada. Não há declaração de teste visual completo.
2. Conferir preservação de conta, licença e registros ao instalar o APK com `adb install -r`; se falhar, investigar, nunca desinstalar para contornar.
3. A saudação com nome do cliente foi confirmada pelo usuário na 0.2.1. Repetir fluxo de reserva com catálogo/horários reais após validar a nova UI.
4. Mensagem de seleção de serviço duplicada e orientação numérica sem opções: CONSERTADO no código (18/09, causa: template padrão repetia a pergunta do menu; instrução "Responda com o número" permanecia com catálogo vazio — 4 testes novos em PromptDefectsTest, 284 testes JVM verdes, lint e build OK). Falta a confirmação visual do dono no aparelho; templates já editados pelo dono não são alterados.
5. Mercado Pago sandbox, matriz física completa, assinatura de release, revisão jurídica e piloto continuam pendentes. Não declarar produto comercial pronto.
6. Continuar somente na branch de trabalho; não integrar à main sem revisão dos históricos e autorização.

## Ambiente e execução — PowerShell

Este é um aplicativo Android Kotlin/Compose. Não existe package.json, npm install nem npm run dev para iniciar o app. Node.js é opcional para executar a CLI do Supabase; não substitui JDK/Android SDK/Gradle. Nenhum frontend Node foi criado.

Abra a pasta acima no ZCode. Para obter outra cópia usando Git:

```powershell
git clone --branch codex/jornada-navegacao https://github.com/BielWeed/bgod.git barber-flow
Set-Location barber-flow
```

Nesta máquina:

```powershell
$env:JAVA_HOME = 'C:/Program Files/Android/Android Studio/jbr'
$env:ANDROID_HOME = 'C:/Users/Gabriel/Documents/android_RN14/android'
.\scripts\barber-flow.ps1 prerequisites
.\gradlew.bat --no-daemon --max-workers=1 :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug
```

Instalar e abrir manualmente, depois de conferir dispositivo e dados (comandos fornecidos, não executados nesta etapa):

```powershell
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
& $adb devices
& $adb install -r 'android-app/build/outputs/apk/debug/android-app-debug.apk'
& $adb shell am start -n com.barberflow.app/.MainActivity
```

NÃO usar `connectedDebugAndroidTest` neste telefone: o runner observado configura uninstall_after_test:true. Teste instrumentado exige emulador/aparelho descartável. Não usar uninstall, pm clear ou reset de dados do aparelho de uso.

Backend local via Node.js, se necessário e com Docker disponível (não executado nesta etapa):

```powershell
node --version
npm --version
npx supabase --version
npx supabase start
npx supabase test db
npx supabase functions serve
```

Esses comandos usam a CLI via npx; podem baixar pacote e imagens. Não criam deploy hospedado. Confira a versão da CLI disponível antes de usar. Edge Functions usam Deno, não um servidor Node. O Supabase local estava indisponível em 127.0.0.1:54322; não presumir que o stack está ativo. Evitar db reset em ambientes com dados a preservar.

## Variáveis de ambiente — nomes, sem valores

Configure as variáveis públicas BARBER_FLOW_* antes do Gradle para integrar login/licença. Sem elas o APK compila em modo local. Arquivos .env não são carregados automaticamente pelo Gradle. Nunca incluir segredo do backend no APK ou no Git.

- `JAVA_HOME`
- `ANDROID_HOME`
- `SUPABASE_URL`
- `SUPABASE_ANON_KEY`
- `SUPABASE_DB_URL`
- `SUPABASE_SERVICE_ROLE_KEY`
- `LICENSE_SIGNING_PRIVATE_JWK`
- `LICENSE_SIGNING_KEY_ID`
- `MERCADO_PAGO_ACCESS_TOKEN`
- `MERCADO_PAGO_COLLECTOR_ID`
- `MERCADO_PAGO_WEBHOOK_SECRET`
- `MERCADO_PAGO_MONTHLY_PLAN_ID`
- `MERCADO_PAGO_LIFETIME_PRODUCT_ID`
- `CHECKOUT_RETURN_URL`
- `MONTHLY_PRICE_CENTS`
- `LIFETIME_PRICE_CENTS`
- `LICENSE_VERIFY_PUBLIC_KEY`
- `BARBER_FLOW_SUPABASE_URL`
- `BARBER_FLOW_PUBLIC_SUPABASE_KEY`
- `BARBER_FLOW_LICENSE_KEYS_JSON`
- `PUBLIC_WEBHOOK_BASE_URL`
- `BARBER_FLOW_UPDATE_MANIFEST_URL`
- `BARBER_FLOW_UPDATE_PUBLIC_KEY`

A cópia local possui arquivos ignorados de configuração; não copiar seus valores para este documento, chat ou commit. Configuração global de agente foi simplificada por pedido do Gabriel; não há central, fila ou despacho para aguardar.

## Verificações

- Gradle final: `:android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug` → BUILD SUCCESSFUL in 2m 9s.
- 280 testes JVM/Robolectric: zero falhas, erros ou ignorados (11 novos nesta etapa). RED registrado para regras de entrada/jornada e persistência antes da implementação.
- Lint: zero erros, 12 avisos e 1 informação. Novo aviso AppBundleLocaleChanges no calendário pt-BR: distribuição futura em AAB precisa tratar empacotamento de idiomas; entrega atual é APK, sem Play Store.
- `bash scripts/check.sh`: Android passou; comando integral falhou porque Supabase local recusou conexão em 127.0.0.1:54322. Nenhuma mudança backend nesta etapa.
- APK debug assinado/verificado, não instalado: `android-app/build/outputs/apk/debug/android-app-debug.apk`; cópia ao lado do repositório `../BarberFlow-0.3.0-debug.apk`.
- SHA-256: EC47649576EADBDA96848075BD524629E65EB72101063CD1BDDAD4115005A3FD.
- Logs locais: ../../work/ux-rules-red.log, ux-persistence-red.log, ux-final.log e ux-check.log. Não confundir esses logs com testes remotos de CI.
- Revisão de diff/segredos executada antes do commit; resultados registrados no fechamento da sessão.

Revisão independente: corrida de transição de conta, encoding e mensagens de validação corrigidos; revisão final sem novos achados acionáveis. Testes host não comprovam renderização/gestos no Android físico.
