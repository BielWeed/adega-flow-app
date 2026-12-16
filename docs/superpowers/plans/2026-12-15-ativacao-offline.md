# Ativação offline (venda única) — Plano de implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Trocar conta/servidor por um código de ativação vitalício, offline e preso ao aparelho, que o dono gera no PC.

**Architecture:** Um módulo JVM `:licensing-core` (código do aparelho) é compartilhado pelo app e pela
ferramenta do dono `:license-tool` (gera chave e assina tokens ES256 no formato que o
`LicenseVerifier` já aceita). No app, um `ActivationController` substitui o `AccountController`
como fonte única de `automationAllowed`. O pacote `account/` e o backend `supabase/` saem.

**Tech Stack:** Kotlin 2.0.21, AGP 8.7.3, Compose/Material3, Robolectric 4.14.1, JUnit 4, JDK 17 (JBR do Android Studio), `java.security` (EC P-256 / SHA256withECDSA).

**Spec:** `docs/superpowers/specs/2026-12-15-ativacao-offline-design.md`

## Global Constraints

- Formato do token **inalterado**: header `{alg:"ES256",typ:"JWT",kid}`, claims exatamente `{version:1, licenseId, businessId, deviceId, plan, status, issuedAt, expiresAt}`; aqui `plan="lifetime"`, `status="active"`, `expiresAt=null`, `businessId == deviceId`. `LicenseVerifier.kt` **não muda**.
- `deviceId` = 16 primeiros bytes de `SHA-256(UTF-8("barber-flow/device/v1|" + ANDROID_ID + "|" + packageName))`, com `b[6] = (b[6] & 0x0f) | 0x80` (versão 8) e `b[8] = (b[8] & 0x3f) | 0x80` (variante RFC 4122).
- Código do aparelho = Base32 Crockford dos 16 bytes (26 caracteres, alfabeto `0123456789ABCDEFGHJKMNPQRSTVWXYZ`, big-endian, 128 bits + 2 bits zero à direita) + 1 caractere de conferência (`valor128 mod 37`, alfabeto de conferência = alfabeto Base32 + `*~$=U`), exibido em grupos de 5 separados por `-`. A leitura ignora `-`, espaços e caixa, e troca `O→0` e `I`/`L→1`.
- O app aceita **somente** `plan=lifetime`. Qualquer falha dá **travado** (fail-closed).
- Token guardado em `noBackupFilesDir/activation.v1` (UTF-8 puro, gravação atômica).
- Chave pública versionada em `android-app/licensing-keys.json` (`{"<kid>":"<SPKI base64>"}`); o build falha se o arquivo estiver vazio ou inválido; o `kid` `bf-teste-2026-09-a` **não** entra.
- Segredos só em `%USERPROFILE%\Documents\BarberFlow-Licencas\` (`chave-venda.pk8`, `release.keystore`, `keystore.properties`, `registro.csv`). Nunca impressos, nunca no repo. `nova-chave` recusa sobrescrever.
- Nenhum texto de mensagem do WhatsApp muda (`ConversationFrozenCopyTest` e testes de ouro verdes).
- Comandos de verificação: PowerShell 5.1, sem `&&`. Gradle sempre com `--no-daemon --max-workers=1` e o init script de `java.io.tmpdir` (`C:/bf-tmp`). APK debug assinado com `C:/Users/Gabriel/.android/debug.keystore`.

## Emendas do crítico (15/12, verificadas no código) — valem POR CIMA do texto das tasks

- **E1 Relógio:** `LicenseVerifier` recusa `issuedAt > now+300s`. Para `lifetime` o relógio não importa: o `ActivationController` chama `verify(token, id, id, ACTIVATION_CLOCK)` com a constante `Instant.parse("9999-01-01T00:00:00Z")` e exige `plan == "lifetime"`. Não há parâmetro `now` no controller. Teste: `phoneClockIn2020_stillUnlocked` (token emitido "hoje", verificado com relógio de 2020 → liberado).
- **E2 Código do aparelho sem símbolos:** troca o "mod 37" por **2 caracteres de conferência** dentro do próprio alfabeto Crockford = os 10 bits mais altos de `SHA-256(16 bytes)`. Total 28 caracteres, exibidos em **7 grupos de 4** (`XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX`). Nenhum `*~$=U` (quebram no WhatsApp e no `cmd`). Teste dourado: `deviceIdFor("0123456789abcdef","com.barberflow.app")` e o `format` dele ficam congelados em constantes no teste.
- **E3 Colagem do código de ativação:** `normalizeActivationInput` remove `\p{Cf}`, `\p{Z}`, quebras, `*`, `~` e `` ` `` (nunca `_` nem `-`, que fazem parte do token) e então **extrai** o token com a regex `[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{20,}` sobre o texto já sem invisíveis/espaços; sem casamento → `INVALID_CODE`. Teste RF1 inclui `"Seu código: *eyJ…*"` e o token partido em 3 linhas.
- **E4 Campo de colar:** `OutlinedTextField` multilinha (minLines 3), `KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Ascii)`, botão **Colar** que lê o `ClipboardManager`. No código do aparelho: **Copiar** e **Enviar pelo WhatsApp** (`Intent.ACTION_SEND`, `text/plain`, chooser).
- **E5 ANDROID_ID degenerado:** `trim().lowercase(Locale.ROOT)`; recusa vazio, `"9774d56d682e549c"` e qualquer valor com um único caractere repetido → `NO_DEVICE_ID`. Texto na aba Ativação: "Instale o Barber Flow no perfil principal do celular (fora de Apps Duplos ou Segundo Espaço)."
- **E6 Sem chave de teste versionada:** a cerimônia `nova-chave bf-venda-2026-12` roda **logo após a Task 1** (hub), e a Task 3 já nasce com a chave de venda real em `licensing-keys.json`. O `kid` `bf-dev` não existe.
- **E7 Ferramenta robusta:** o `.bat` usa `chcp 65001`; acha o Java em `JAVA_HOME` → JBR do Android Studio → `PATH`; instala a ferramenta em `BarberFlow-Licencas\bin\` (imune a `clean`); pergunta "Nome do cliente (opcional)". `registro.csv` = `data,cliente,codigo_aparelho,license_id,codigo_ativacao`. Assinatura com `SHA256withECDSAinP1363Format` (sem conversão DER à mão). A pasta `Documents` do dono foi conferida: **não** é redirecionada ao OneDrive (15/12).
- **E8 Gate nunca lança:** `ActivationRuntime.get()` nunca lança (falha → controller travado com `problem`); `initialize()` tenta de novo enquanto `problem == STORAGE`.
- **E9 Build:** `licensing-keys.json` lido com `providers.fileContents(...)`; pedir `assembleRelease`/`bundleRelease` sem `BARBER_FLOW_RELEASE_DIR` **falha** com mensagem clara (debug livre). `versionCode = 5`, `versionName = "0.4.0"`.
- **E10 Textos que sobram:** `MessagingPanel.kt:52` ("backend") e os textos de "7 dias grátis"/"verificação online" no `OnboardingPanel` entram na Task 4.
- **Fica como está (decidido):** resposta de teste "teste barber flow" continua sem trava (é o teste antes da compra); sem ofuscação R8 (risco de quebrar Room/Hilt sem defeito medido — limitação conhecida, registrada no README).

## Review Focus

1. Código de ativação colado com quebras de linha, espaços, aspas ou caracteres invisíveis (ZWSP U+200B, NBSP) vindos do WhatsApp: deve ativar.
2. Código do aparelho digitado com hífens/espaços/minúsculas/`O`/`I`/`L`: a ferramenta aceita; um caractere errado é **recusado** pela conferência (não gera código para aparelho errado).
3. Arquivo `activation.v1` corrompido, vazio ou gigante: o robô fica travado e a aba Ativação permite colar de novo (sem crash).
4. `ANDROID_ID` nulo/vazio: aba mostra erro, robô travado, app não quebra.
5. Atualização do APK antigo no celular do dono (existe `account.v1`): abre direto na área de trabalho, sem login, `account.v1` apagado, robô travado até ativar.

Cada item tem teste na tarefa dona (marcado **[RF n]**).

---

### Task 1: `:licensing-core` + `:license-tool` (ferramenta do dono)

**Files:**
- Modify: `build.gradle.kts` (raiz) — adicionar `id("org.jetbrains.kotlin.jvm") version "2.0.21" apply false`
- Modify: `settings.gradle.kts` — `include(":licensing-core", ":license-tool")`
- Create: `licensing-core/build.gradle.kts` (kotlin jvm, `jvmToolchain(17)`, junit 4.13.2 em teste)
- Create: `licensing-core/src/main/kotlin/com/barberflow/licensing/DeviceCode.kt`
- Create: `licensing-core/src/test/kotlin/com/barberflow/licensing/DeviceCodeTest.kt`
- Create: `license-tool/build.gradle.kts` (kotlin jvm + `application`, `mainClass = "com.barberflow.licensetool.MainKt"`, depende de `:licensing-core`)
- Create: `license-tool/src/main/kotlin/com/barberflow/licensetool/ActivationIssuer.kt`
- Create: `license-tool/src/main/kotlin/com/barberflow/licensetool/KeyVault.kt`
- Create: `license-tool/src/main/kotlin/com/barberflow/licensetool/Main.kt`
- Create: `license-tool/src/test/kotlin/com/barberflow/licensetool/ActivationIssuerTest.kt`
- Create: `license-tool/src/test/kotlin/com/barberflow/licensetool/KeyVaultTest.kt`
- Create: `Gerar-Codigo-de-Ativacao.bat` (raiz)

**Interfaces:**
- Produces:
  - `object DeviceCode { fun deviceIdFor(androidId: String, packageName: String): UUID; fun format(id: UUID): String; fun parse(text: String): UUID? }` (`parse` devolve `null` para entrada inválida ou conferência errada)
  - `class ActivationIssuer(private val kid: String, private val privateKey: ECPrivateKey, private val clock: () -> Instant = Instant::now, private val ids: () -> UUID = UUID::randomUUID) { fun issue(deviceId: UUID): String }`, que devolve o token compacto `header.claims.signature` (base64url sem padding; assinatura JOSE r‖s de 64 bytes)
  - `class KeyVault(private val dir: File) { fun create(kid: String): String /* devolve SPKI base64; lança IllegalStateException se chave-venda.pk8 existir */; fun load(): Pair<String, ECPrivateKey> /* kid lido de chave-venda.kid */; fun record(deviceCode: String, licenseId: String, token: String) /* acrescenta linha em registro.csv */ }`
  - CLI: `nova-chave <kid>` e `gerar <código-do-aparelho>`; pasta padrão `%USERPROFILE%\Documents\BarberFlow-Licencas`, sobrescrita por `--pasta <dir>` (usada em teste)

- [ ] **Step 1: Write failing tests `DeviceCodeTest`**
  - `format_roundTrips`: para 50 UUIDs aleatórios, `parse(format(id)) == id`; `format(id)` tem `27` caracteres úteis em grupos `XXXXX-XXXXX-XXXXX-XXXXX-XXXXX-XX`.
  - `parse_isLenient` **[RF 2]**: `parse(format(id).lowercase().replace("-", " ").replace('0','O').replace('1','I'))` (quando houver `0`/`1`) `== id`.
  - `parse_rejectsTypo` **[RF 2]**: trocar qualquer um caractere de dados por outro válido dá `null`; comprimento errado dá `null`; caractere fora do alfabeto dá `null`.
  - `deviceId_isStableAndVersioned`: `deviceIdFor("abc","com.barberflow.app")` é igual nas duas chamadas, diferente de `deviceIdFor("abd", ...)` e de outro pacote; `version() == 8`; `variant() == 2`.
  - `deviceId_rejectsBlank` **[RF 4]**: `deviceIdFor("", pkg)` e `deviceIdFor("   ", pkg)` lançam `IllegalArgumentException`.
- [ ] **Step 2: Run** `.\gradlew.bat --no-daemon --max-workers=1 :licensing-core:test` → FAIL (classe ausente).
- [ ] **Step 3: Implement `DeviceCode`** conforme Global Constraints (BigInteger para base32/mod 37).
- [ ] **Step 4: Run** `:licensing-core:test` → PASS.
- [ ] **Step 5: Write failing tests `ActivationIssuerTest` / `KeyVaultTest`**
  - `issue_hasExactContract`: decodificar o header → exatamente `{"alg":"ES256","typ":"JWT","kid":"bf-venda-test"}`; claims → exatamente as 8 chaves, `version==1`, `plan=="lifetime"`, `status=="active"`, `expiresAt==null`, `businessId==deviceId==<entrada>`, `issuedAt==clock()` em ISO-8601 UTC; assinatura verifica com `SHA256withECDSA` após converter r‖s → DER.
  - `issue_isCanonicalBase64Url`: os 3 segmentos só usam `[A-Za-z0-9_-]`, sem `=`.
  - `vault_createRefusesOverwrite`: segundo `create` lança e não altera o arquivo (mesmo hash).
  - `vault_createNeverPrintsPrivate`: `create` devolve a pública; o conteúdo de `chave-venda.pk8` não aparece em `System.out` capturado.
  - `vault_recordAppends`: duas chamadas → 2 linhas + cabeçalho `data,codigo_aparelho,license_id,codigo_ativacao`.
- [ ] **Step 6: Run** `:license-tool:test` → FAIL.
- [ ] **Step 7: Implement** `ActivationIssuer`, `KeyVault` (PKCS#8 via `KeyPairGenerator("EC")` + `ECGenParameterSpec("secp256r1")`; `chave-venda.kid` guarda o kid) e `Main` (mensagens em português simples; `gerar` imprime só o código de ativação e "Copiado para a área de transferência" se o `.bat` copiar; código do aparelho inválido → "Código do aparelho inválido. Peça para o barbeiro copiar de novo na aba Ativação." e exit 2; `nova-chave` termina com o aviso de copiar a pasta para um pen drive).
- [ ] **Step 8: Run** `:license-tool:test` → PASS.
- [ ] **Step 9: Create `Gerar-Codigo-de-Ativacao.bat`**: usa `"C:\Program Files\Android\Android Studio\jbr\bin\java.exe"` e o jar/`installDist` do `:license-tool`; se faltar a instalação, roda `gradlew.bat --no-daemon -q :license-tool:installDist` uma vez; pede o código com `set /p`, chama `gerar`, envia a saída para `clip` e mostra; `pause` no fim.
- [ ] **Step 10: Commit** `git add build.gradle.kts settings.gradle.kts licensing-core license-tool Gerar-Codigo-de-Ativacao.bat` + commit "Ferramenta do dono: codigo do aparelho e gerador de codigos de ativacao".

### Task 2: Remover backend e documentação do servidor

**Files:**
- Delete: `supabase/` (pasta inteira), `contracts/payment-event.schema.json`
- Keep: `contracts/license-claims.schema.json` (ainda é o contrato do token) e `contracts/README.md` (atualizar)
- Modify: `.github/workflows/ci.yml` — remover o job `backend`; o job `android` passa a rodar também `:licensing-core:test :license-tool:test`
- Modify: `scripts/check.sh`, `scripts/test.sh` e afins que chamam `supabase` (remover o passo de backend)
- Move: `docs/ACCOUNT_SETUP.md`, `docs/BACKEND_SETUP.md`, `docs/decisions/0007-checkout-intents.md` → `docs/arquivo/` com uma linha no topo: "Arquivado em 15/12/2026: o produto passou a venda única sem servidor (ver specs/2026-12-15-ativacao-offline-design.md)."
- Modify: `README.md` (modelo novo: sem backend, ativação por código, como gerar), `.env.example` (só as variáveis que restam: `JAVA_HOME`, `ANDROID_HOME`, `BARBER_FLOW_UPDATE_*`, `BARBER_FLOW_RELEASE_DIR`)

**Interfaces:** nenhuma de código. Só arquivos disjuntos dos das Tasks 1, 3 e 4.

- [ ] **Step 1:** `git grep -n -i "supabase\|mercado ?pago\|checkout\|SUPABASE_"` fora de `supabase/` → listar ocorrências em scripts/CI/docs vivos.
- [ ] **Step 2:** Aplicar remoções e mudanças acima.
- [ ] **Step 3: Verify** `git grep -n -i "supabase"` só retorna `docs/arquivo/`, `docs/VALIDATION_*`, `docs/FINAL_REPORT_*`, `docs/superpowers/`, `PROXIMO-PASSO.md` (histórico) e o código Android ainda não migrado (removido na Task 4). `bash -n` em cada script tocado passa.
- [ ] **Step 4: Commit** "Remove o backend Supabase: venda unica sem servidor".

### Task 3: Núcleo de ativação no app (gate fail-closed + chave versionada)

**Files:**
- Create: `android-app/licensing-keys.json` (preenchido no fim desta task com a chave pública gerada pelo **dono** via `nova-chave`; até lá, um par de **teste** gerado no próprio teste não serve aqui: o build exige arquivo válido. Executor: gerar um par de desenvolvimento descartável com `:license-tool` `nova-chave bf-dev --pasta <temp>` e versionar só a pública com kid `bf-dev`; a Task 6 troca pela chave de venda real e remove `bf-dev`.)
- Modify: `android-app/build.gradle.kts` — ler `licensing-keys.json` com a mesma validação canônica de hoje (linhas 26-45) em vez da variável de ambiente; remover `SUPABASE_URL`, `SUPABASE_PUBLIC_KEY` e a validação do publishable key; adicionar `implementation(project(":licensing-core"))` e `testImplementation(project(":license-tool"))`
- Create: `android-app/src/main/java/com/barberflow/app/activation/ActivationStore.kt`
- Create: `android-app/src/main/java/com/barberflow/app/activation/ActivationController.kt`
- Create: `android-app/src/main/java/com/barberflow/app/activation/ActivationRuntime.kt`
- Test: `android-app/src/test/java/com/barberflow/app/activation/ActivationControllerTest.kt`
- Test: `android-app/src/test/java/com/barberflow/app/activation/ActivationRuntimeTest.kt`

**Interfaces:**
- Consumes: `DeviceCode` (Task 1), `ActivationIssuer`/`KeyVault` (Task 1, só em teste), `LicenseVerifier` (existente, inalterado)
- Produces:
  - `interface ActivationStore { fun read(): String?; fun write(value: String); fun clear() }` e `class FileActivationStore(file: File) : ActivationStore` (máx. 16 KiB; leitura maior/ilegível lança `ActivationStorageException`)
  - `data class ActivationView(val initialized: Boolean, val deviceCode: String?, val activated: Boolean, val problem: ActivationProblem?) { val automationAllowed: Boolean get() = activated }`
  - `enum class ActivationProblem { NO_DEVICE_ID, STORAGE, INVALID_CODE, WRONG_DEVICE }`
  - `class ActivationController(store: ActivationStore, verifier: LicenseVerifier, deviceId: () -> UUID?, now: () -> Instant) { suspend fun initialize(); fun view(): ActivationView; suspend fun activate(input: String): ActivationResult; suspend fun deactivate() }`
  - `enum class ActivationResult { ACTIVATED, INVALID_CODE, WRONG_DEVICE, NO_DEVICE_ID, STORAGE }`
  - `fun normalizeActivationInput(raw: String): String` (top-level, mesmo arquivo do controller): remove todo whitespace Unicode, `\u200B-\u200D`, `\uFEFF`, `\u00A0` e aspas `"'“”` nas pontas
  - `object ActivationRuntime { fun get(context: Context): ActivationController }` — `deviceId` = `DeviceCode.deviceIdFor(Settings.Secure.ANDROID_ID, context.packageName)` (nulo/vazio → `null`); na primeira criação, **migração** best-effort: apaga `noBackupFilesDir/account.v1` (+ `.bak`/`.new`), a alias `barber_flow_account_v1` do AndroidKeyStore e as prefs `account_installation`

Regra do `view()`: `activated = initialized && problem == null && token != null && verifier.verify(token, id, id, now()) ?.plan == "lifetime"`. Toda exceção dá `activated = false`. `activate()` normaliza, verifica antes de gravar, distingue `WRONG_DEVICE` (assinatura e kid ok, mas outro deviceId) de `INVALID_CODE`, e só grava se verificar.

- [ ] **Step 1: Write failing tests `ActivationControllerTest`** (Robolectric não é necessário; fakes em memória; par de chaves gerado com `KeyVault` em pasta temporária; `LicenseVerifier(mapOf(kid to pub))`):
  - `noCode_isLocked`; `validLifetime_unlocks_andSurvivesNewController` (novo controller com o mesmo store = liberado: "reinício").
  - `otherDevice_isWrongDevice_andNotStored`; `unknownKid_isInvalid`; `trialOrMonthlyToken_isInvalid` (token assinado à mão com `plan="trial"`/`"monthly"` e expiresAt futuro → `INVALID_CODE`).
  - `pastedWithNoise_activates` **[RF 1]**: token com `\n` no meio, espaços, `\u200B`, `\u00A0` e aspas nas pontas → `ACTIVATED`.
  - `corruptedStore_isLocked_andCanReactivate` **[RF 3]**: store devolvendo lixo/lançando → `view().automationAllowed == false`, `problem == STORAGE` ou `INVALID_CODE`; depois `activate(válido)` → liberado.
  - `noDeviceId_isLocked` **[RF 4]**: `deviceId = { null }` → `problem == NO_DEVICE_ID`, `deviceCode == null`, `activate` → `NO_DEVICE_ID`.
  - `verifierThrows_isLocked`: qualquer exceção → travado.
- [ ] **Step 2: Write failing tests `ActivationRuntimeTest`** (Robolectric sdk 28): `migration_deletesLegacyAccountFile` **[RF 5]** (cria `account.v1`, `.bak`, prefs `account_installation`; após `get()` tudo some e `view().automationAllowed == false`); `fileStore_roundTrip_and_oversizeRejected` **[RF 3]** (arquivo de 17 KiB → `ActivationStorageException`).
- [ ] **Step 3: Run** `.\gradlew.bat --no-daemon --max-workers=1 --init-script <bf-init.gradle> :android-app:testDebugUnitTest --tests "com.barberflow.app.activation.*"` → FAIL.
- [ ] **Step 4: Implement** store, controller, runtime e a mudança do `build.gradle.kts`.
- [ ] **Step 5: Run** o mesmo comando → PASS.
- [ ] **Step 6: Commit** "Ativacao offline: gate fail-closed e chave publica versionada".

### Task 4: Trocar a conta pela aba Ativação e remover o pacote `account/`

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/activation/ActivationPanel.kt`
- Modify: `AppEntry.kt` (sem rota LOGIN; inicializa `ActivationRuntime` e chama `AppStartup.recover`; abre direto `OperationalApp(db)`; remove `AccountUiOperation`/`LocalAccountUiOperation` se nada mais usar)
- Delete: `EntryPolicy.kt`, `EntryPolicyTest.kt`
- Modify: `AppStartup.kt` (remove `shouldAutoRefreshLicense` e o refresh; `recover` = só `rebindListener`; KDoc atualizado), `AppStartupTest.kt` (remove os 5 testes de refresh; mantém os 2 do toggle)
- Modify: `messaging/WhatsAppNotificationService.kt` (linhas 16, 31-33, 58, 61: `ActivationRuntime` no lugar de `AccountRuntime`, mesma semântica e mesmas duas re-checagens)
- Modify: `OperationalConversationsPanel.kt:14,58,74,81` (texto "Ativação pendente na aba Ativação")
- Modify: `HealthPanel.kt:16,36-40`, `OnboardingPanel.kt:27-28,62,75,109-149` (passo "5. Ativação": resumo `"Ativado neste aparelho"` / `"Falta ativar: abra a aba Ativação"` / `"Não foi possível ler o código deste aparelho"`; botão "Abrir ativação" → `onNavigate(6)`), `OperationalApp.kt:85` (texto) e `:233` (`6 -> ActivationPanel()`), `AppNavigation.kt:15` (`"Conta"` → `"Ativação"`)
- Delete: `account/CommercialApi.kt`, `account/HttpsCommercialTransport.kt`, `account/AccountController.kt`, `account/AccountPanel.kt`, `account/AccountRuntime.kt`, `account/AccountStorage.kt` e os testes `account/AccountControllerTest.kt`, `account/CommercialApiTest.kt`, `account/AccountStorageTest.kt`
- Modify: `diagnostics/*` só se referenciar tipos removidos (a chave `"licenseAllowed"` continua igual)

**Interfaces:**
- Consumes: `ActivationRuntime.get(context)`, `ActivationController.view()/activate()/deactivate()`, `ActivationView`, `ActivationResult` (Task 3)

Aba Ativação (seguir o estilo das abas existentes, Material3, `Column` com `spacedBy(12.dp)`):
título "Ativação"; estado ("Ativado neste aparelho ✓" ou "Ainda não ativado: o robô do WhatsApp fica desligado até ativar"); bloco "Código deste aparelho" com o código em fonte mono e botão **Copiar** (ClipboardManager); campo "Código de ativação" + botões **Colar** e **Ativar**; mensagens por resultado: ACTIVATED "Pronto! Barber Flow ativado neste aparelho.", INVALID_CODE "Código inválido. Confira se copiou o código inteiro.", WRONG_DEVICE "Este código é de outro aparelho. Mande o código deste aparelho para quem te vendeu.", NO_DEVICE_ID "Não foi possível ler o código deste aparelho.", STORAGE "Não foi possível salvar. Tente de novo."; aviso fixo "Guarde o código de ativação: se reinstalar o app neste celular, ele vale de novo."

- [ ] **Step 1:** Atualizar/remover os testes listados e escrever `ActivationPanelTest` (Robolectric + compose-ui-test **somente se** já houver dependência; senão um teste do mapeamento `ActivationResult → texto` numa função pura `activationMessage(result: ActivationResult): String`).
- [ ] **Step 2:** Run `:android-app:testDebugUnitTest` → FAIL de compilação esperado.
- [ ] **Step 3:** Implementar as trocas e remoções.
- [ ] **Step 4: Verify** `git grep -n "AccountRuntime\|AccountController\|CommercialApi\|AccountPanel\|EntryRoute"` em `android-app/` → **0**; `git grep -n "Conta\b" android-app/src/main` → 0 ocorrências de navegação para conta.
- [ ] **Step 5: Run** `:android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug` → PASS (incluindo `ConversationFrozenCopyTest`).
- [ ] **Step 6: Commit** "Aba Ativacao no lugar de Conta; app abre sem login".

### Task 5: Assinatura de release (keystore do dono)

**Files:**
- Create: `scripts/criar-keystore-release.ps1` — usa `keytool` do JBR; cria `release.keystore` (RSA 4096, validade 10000 dias, alias `barberflow`) em `BarberFlow-Licencas`, com senha aleatória de 32 bytes (`[Security.Cryptography.RandomNumberGenerator]`) gravada só em `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); recusa sobrescrever; não imprime a senha.
- Modify: `android-app/build.gradle.kts` — `signingConfigs.create("release")` lido de `$BARBER_FLOW_RELEASE_DIR/keystore.properties` **somente se** a variável existir; `release { signingConfig = ... }` nesse caso. Sem a variável, release fica sem assinatura e debug não muda.

- [ ] **Step 1:** Rodar o script com `-Pasta <temp>` → arquivos criados; segunda execução recusa (exit ≠ 0); a saída não contém a senha (comparar com o conteúdo do `.properties`).
- [ ] **Step 2:** `$env:BARBER_FLOW_RELEASE_DIR=<temp>; .\gradlew.bat --no-daemon --max-workers=1 :android-app:assembleRelease` → `apksigner verify --print-certs` mostra o certificado do keystore temporário.
- [ ] **Step 3:** Sem a variável, `:android-app:assembleDebug` continua assinando com o keystore debug original (certificado SHA-256 igual ao do APK de 20/09 no celular do dono).
- [ ] **Step 4: Commit** "Assinatura de release a partir da pasta de chaves do dono".

### Task 6: Cerimônia de chaves e verificação de ponta a ponta (hub)

- [ ] **Step 1:** Rodar `nova-chave bf-venda-2026-12` e `criar-keystore-release.ps1` na pasta real do dono (`%USERPROFILE%\Documents\BarberFlow-Licencas`). Trocar `licensing-keys.json` pela chave pública de venda (remover `bf-dev`). Commit.
- [ ] **Step 2:** Suíte inteira `:licensing-core:test :license-tool:test :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug` + `assembleRelease` assinado. Colar a saída.
- [ ] **Step 3:** Emulador: `install -r` do debug, abrir a aba Ativação, copiar o código, gerar pelo `.bat`, colar e ativar; Conversas mostra "Licença válida". Código gerado para outro código de aparelho → "Este código é de outro aparelho". Prints em `.adb/` (ignorado).
- [ ] **Step 4:** Atualizar `PROXIMO-PASSO.md` (estado novo e a receita de backup em pen drive).

### Task 7: Conferir o conjunto (`diretor`)

- [ ] Despachar o `diretor` com o pedido do dono nas palavras dele ("vamos vender isso ai por venda unica"; "faça isso autonomamente"; "seja paralelo"), o spec, este plano e o SHA final. Ele confere se o conjunto ainda é o pedido e se o que foi dado por verificado tem lastro.

## Ondas (paralelismo, máx. 3 em voo)

- **Onda A:** Task 1 ‖ Task 2 (arquivos disjuntos).
- **Onda B:** Task 3 (precisa do `:licensing-core`).
- **Onda C:** Task 4 ‖ Task 5 (a 4 não toca `build.gradle.kts`; a 5 só toca `build.gradle.kts` e `scripts/`).
- **Depois:** Task 6 (hub) → revisão **Opus** do SHA final (risco: licença = dinheiro) → Task 7.
- Gradle roda **um de cada vez** (RAM do PC): executores entregam patch, a hub roda a verificação.
