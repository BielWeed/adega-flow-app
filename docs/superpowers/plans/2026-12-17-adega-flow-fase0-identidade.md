# Adega Flow — Fase 0 (identidade própria) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fazer o APK desta pasta virar o **Adega Flow**: um app que instala ao lado do Barber Flow
sem sobrescrever nada, com licença, canal de atualização, backup e nome próprios.

**Architecture:** Repete a troca de identidade já feita e provada no Salão em Dia (commits `b64d8e3`
e `451de89` de `Documents\salao-app`): muda só o que o celular e o usuário enxergam (`applicationId`,
nome, ícone, cor, canal, chaves, marcador do backup), e mantém o pacote Kotlin `com.barberflow.app`
para que esta sessão possa trazer, quando decidir, uma correção do Barber Flow por `cherry-pick` (mão única; ver anti-metas do desenho). Nenhuma regra de negócio muda
nesta fase: o app continua sendo, por dentro, a agenda; a troca para pedidos é das Fases 1–5.

**Tech Stack:** Kotlin, Gradle Kotlin DSL, Jetpack Compose, Robolectric/JUnit 4, ferramenta
`license-tool` (Kotlin JVM).

**Spec:** `docs/superpowers/specs/2026-12-17-adega-flow-design.md` (decisão D9 e §6 Fase 0).

**Roteiro das fases seguintes** (cada uma ganha o PRÓPRIO plano quando começar, conforme §6 do
desenho e `docs/adega/arquitetura-tecnica.md` §5): 1 porta fina + leitor de mídia/telefone + eco
`MANUAL_NOTIFY` · 2 banco e domínio de pedido · 3 motor de conversa · 4 telas · 5 tirar a agenda
e selar banco v1 · 6 prova no aparelho real. A Fase 2 em diante só começa depois que o Gabriel
decidir o ponto 3 de §9 do desenho (mostrar a conversa a adegas antes).

## Global Constraints

- `applicationId = "com.adegaflow.app"`; `namespace` continua `"com.barberflow.app"`.
- `versionCode = 1`, `versionName = "0.1.0"`.
- Nome visível: `Adega Flow` (com espaço); rótulo do serviço de notificações: `Adega Flow — mensagens`.
- Cor de destaque: `#8E2A3B` (`0xFF8E2A3B`).
- Variáveis de build: prefixo `ADEGA_FLOW_` no lugar de `BARBER_FLOW_` (`ADEGA_FLOW_RELEASE_DIR`,
  `ADEGA_FLOW_UPDATE_MANIFEST_URL`, `ADEGA_FLOW_UPDATE_PUBLIC_KEY`).
- Canal de atualização padrão: `https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json`.
  **Criar esse repositório ou publicar nele NÃO faz parte desta fase** (é "mandar para fora": decide o Gabriel).
- Pasta de chaves: `Documents\AdegaFlow-Licencas`; kid da chave de venda: `af-venda-2026-12`.
- **Nunca ler** arquivo `.pk8`, `keystore.properties` ou `release.keystore`; nunca colar chave
  privada em prompt, log ou commit. Só a chave PÚBLICA vai para `android-app/licensing-keys.json`.
- **Sem push** (a pasta não tem remoto de propósito) e nada de `bgod` em código de produção.
- Trabalhar numa worktree de caminho curto (ex.: `C:\wt\af0`): o Robolectric dá `CANTOPEN` no
  Windows com caminho acima de 260 caracteres.
- Testes do app rodam com o Gradle wrapper do Windows: `.\gradlew.bat ...` (PowerShell, sem `&&`).
- Commits terminam com `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. Build de venda apontado para a pasta do Barber Flow (por nome, por caminho absoluto ou por
   junção que resolve para `BarberFlow-Licencas`) tem de **recusar** com mensagem clara — Task 1.
2. Código de ativação assinado com a chave do Barber Flow (`bf-venda-2026-12`) **não** pode ativar
   o Adega Flow — Task 4.
3. Backup exportado pelo Barber Flow **não** pode ser restaurado no Adega Flow (e vice-versa) —
   Task 2.
4. O APK não pode conter `bgod` nem `com.barberflow.app` como id instalado — Task 1 (verificação no
   APK) e Task 5.
5. Barber Flow e Adega Flow instalados no mesmo celular: um não substitui o outro nem lê os dados
   do outro — Task 5 (verificação no emulador).

---

### Task 1: Identidade de build e manifesto

**Files:**
- Modify: `android-app/build.gradle.kts:62` (URL padrão do canal), `:102-166` (variáveis
  `BARBER_FLOW_*` → `ADEGA_FLOW_*`, trava de pasta), `:158-165` (applicationId e versões)
- Modify: `settings.gradle.kts:8` → `rootProject.name = "AdegaFlow"`
- Modify: `android-app/src/main/AndroidManifest.xml` (label do app, label do serviço, ícone)
- Modify: `android-app/src/main/java/com/barberflow/app/update/UpdateDownloader.kt` (`USER_AGENT = "AdegaFlow"`)
- Test: `android-app/src/test/java/com/barberflow/app/update/UpdateInstallerTest.kt`,
  `UpdateManifestRoundTripTest.kt` (só onde afirmam o nome/agente antigo)

**Interfaces:**
- Produces: `BuildConfig.APPLICATION_ID == "com.adegaflow.app"`; variáveis `ADEGA_FLOW_*`
  usadas pela Task 4 e pela documentação da Task 5.

- [ ] **Step 1: Escrever o teste que falha**

Em `UpdateInstallerTest` (ou teste novo `android-app/src/test/java/com/barberflow/app/IdentityTest.kt`):

```kotlin
@Test fun appIdentityIsAdegaFlow() {
    assertEquals("com.adegaflow.app", BuildConfig.APPLICATION_ID)
    assertEquals("AdegaFlow", UpdateDownloader.USER_AGENT)
}
```
(`BuildConfig.UPDATE_MANIFEST_URL` fica vazio no debug de propósito, então o canal se prova no Step 5b, não aqui.)

- [ ] **Step 2: Rodar e ver falhar**

Run: `.\gradlew.bat :android-app:testDebugUnitTest --tests "com.barberflow.app.IdentityTest"`
Expected: FAIL (`com.barberflow.app` ≠ `com.adegaflow.app`).

- [ ] **Step 3: Implementar** — copiar o diff de `build.gradle.kts` do commit `b64d8e3` do salão
  trocando `SALAO_EM_DIA`→`ADEGA_FLOW`, `salao-em-dia`→`adega-flow`, `SalaoEmDia-Licencas`→`AdegaFlow-Licencas`
  e a mensagem da trava para: `"Esta pasta é do Barber Flow. O Adega Flow tem chaves próprias em Documents\\AdegaFlow-Licencas; nunca assine o Adega Flow com a chave do Barber Flow."`
  A trava confere nome cru, caminho absoluto **e** `canonicalPath`. Manifesto:
  `android:label="Adega Flow"`, serviço `"Adega Flow — mensagens"`, `android:icon="@drawable/ic_adega_flow"`
  (o ícone nasce na Task 3; até lá, manter `ic_barber_flow` e trocar na Task 3).

- [ ] **Step 4: Rodar e ver passar**

Run: o mesmo comando do Step 2. Expected: PASS.

- [ ] **Step 5: Provar a trava de pasta (sem ler chave nenhuma)**

Run (PowerShell): `$env:ADEGA_FLOW_RELEASE_DIR = "$env:USERPROFILE\Documents\BarberFlow-Licencas"; .\gradlew.bat :android-app:assembleRelease; Remove-Item Env:ADEGA_FLOW_RELEASE_DIR`
Expected: `BUILD FAILED` com a mensagem "Esta pasta é do Barber Flow...". Nenhum arquivo da pasta é aberto antes da trava.

- [ ] **Step 5b: Provar que o canal antigo sumiu** — `git grep -n "bgod" -- android-app license-tool settings.gradle.kts` → vazio.

- [ ] **Step 6: Commit** — `Adega Flow: identidade de build, manifesto e canal proprios`

### Task 2: Textos de identidade e marcador do backup

**Files:**
- Modify (texto "Barber Flow" → "Adega Flow", sem mexer em palavras de barbearia — isso é Fase 5):
  `activation/ActivationPanel.kt`, `HealthPanel.kt`, `instalacao/BateriaGuia.kt`,
  `instalacao/BateriaScreen.kt`, `instalacao/CopiaScreen.kt`, `instalacao/NotificationAccessGuide.kt`,
  `instalacao/RoboGuiaScreen.kt`, `messaging/MessagingSettings.kt`,
  `messaging/WhatsAppNotificationService.kt`, `OperationalConversationsPanel.kt`,
  `update/UpdatePresentation.kt`, `LocalDataTransfer.kt` (linhas 36, 300, 485, 493, 516, 606)
- Test: os testes que hoje afirmam "Barber Flow": `ActivationPanelTest`, `ExportBackupTempCleanupTest`,
  `BateriaGuiaTest`, `NotificationAccessGuideTest`, `LocalDataTransferTest`, `BateriaScreenTest`,
  `OperationalConversationsPanelTest`, `RoboGuiaScreenTest`, `UpdatePresentationTest`

**Interfaces:**
- Produces: `LocalDataTransfer` grava `"application": "Adega Flow"` e recusa qualquer outro valor;
  `BackupValidationError.NOT_BARBER_FLOW` renomeado para `NOT_ADEGA_FLOW("Arquivo não é uma cópia do Adega Flow.")`.

- [ ] **Step 1: Trocar as expectativas nos testes listados** de "Barber Flow" para "Adega Flow" e
  acrescentar em `LocalDataTransferTest`:

```kotlin
@Test fun refusesBackupExportedByBarberFlow() {
    val file = backupWithApplication("Barber Flow")   // helper do próprio teste: JSON mínimo válido
    val e = assertThrows(BackupValidationException::class.java) { validate(file) } // mesma chamada de validação que o teste já usa
    assertEquals(BackupValidationError.NOT_ADEGA_FLOW, e.error)
}
```

- [ ] **Step 2: Rodar e ver falhar** — `.\gradlew.bat :android-app:testDebugUnitTest --tests "*LocalDataTransferTest" --tests "*ActivationPanelTest" --tests "*UpdatePresentationTest"` → FAIL.
- [ ] **Step 3: Trocar o texto nos arquivos de produção listados.**
- [ ] **Step 4: Rodar os 9 testes listados** → PASS. Conferir:
  `git grep -n "Barber Flow" -- android-app/src/main` → só sobra o que fala do OUTRO app
  (a trava da Task 1 e mensagens que citam o Barber Flow de propósito), nada de nome do próprio app.
- [ ] **Step 5: Commit** — `Adega Flow: nome do app em telas, robo e copia de seguranca`

### Task 3: Cor e ícone

**Files:**
- Create: `android-app/src/main/res/drawable/ic_adega_flow.xml` (vetor 108dp: fundo `#8E2A3B`,
  garrafa branca no centro — mesmo traço da aba "Adega" desenhada em `docs/design/2026-12-adega/03-adega.png`)
- Delete: `android-app/src/main/res/drawable/ic_barber_flow.xml` (depois de trocar as referências)
- Modify: `ui/theme/BarberTheme.kt:34,52` → `Color(0xFF8E2A3B)`; `res/values/styles.xml` →
  `colorAccent #8E2A3B`; `AndroidManifest.xml` → `@drawable/ic_adega_flow`
- Test: testes de tema/tela existentes que citem a cor antiga (procurar `B4532A` em `src/test`; hoje não há)

- [ ] **Step 1:** `git grep -n "ic_barber_flow\|B4532A" -- android-app` para listar as referências.
- [ ] **Step 2:** Criar o ícone, trocar as referências e as duas cores.
- [ ] **Step 3: Verificar** — `.\gradlew.bat :android-app:assembleDebug` → `BUILD SUCCESSFUL`, e
  `git grep -n "ic_barber_flow\|B4532A" -- android-app` → vazio.
- [ ] **Step 4: Commit** — `Adega Flow: cor de vinho e icone proprio`

### Task 4: Ferramenta de licença e chave de venda própria

**Files:**
- Modify: `license-tool/src/main/kotlin/com/barberflow/licensetool/Main.kt:27-30` (`AdegaFlow-Licencas`),
  mensagem de exemplo `nova-chave af-venda-2026-12`, texto "barbeiro" → "cliente";
  `KeyVault.kt:77-80` e `UpdateKeyVault.kt` (nome da pasta na mensagem)
- Rename: `Gerar-Codigo-de-Ativacao.bat` → `Gerar-Codigo-Adega-Flow.bat` (pasta e textos)
- Modify: `scripts/criar-keystore-release.ps1` (pasta e nomes)
- Modify: `android-app/licensing-keys.json` → **só** `{"af-venda-2026-12":"<chave pública>"}`
- Test: `license-tool/src/test/kotlin/com/barberflow/licensetool/KeyVaultTest.kt`,
  `UpdateManifestToolTest.kt`, `android-app/src/test/java/com/barberflow/app/activation/ActivationRuntimeTest.kt:151-160`

**Interfaces:**
- Consumes: `ADEGA_FLOW_RELEASE_DIR` (Task 1).
- Produces: kid `af-venda-2026-12` em `BuildConfig.LICENSE_KEYS_JSON`.

- [ ] **Step 1: Testes que falham** — em `ActivationRuntimeTest`, trocar `bf-venda-2026-12` por
  `af-venda-2026-12` nas linhas 151–160 e acrescentar:

```kotlin
@Test fun barberFlowSaleKeyIsNotAccepted() {
    assertFalse(BuildConfig.LICENSE_KEYS_JSON.contains("bf-venda-2026-12"))
    // token válido assinado por um kid fora do arquivo já é recusado (linha 144): reaproveitar esse caso com kid "bf-venda-2026-12"
}
```
  Em `KeyVaultTest`: a pasta padrão termina em `AdegaFlow-Licencas`.
- [ ] **Step 2: Rodar e ver falhar** — `.\gradlew.bat :license-tool:test` e
  `.\gradlew.bat :android-app:testDebugUnitTest --tests "*ActivationRuntimeTest"` → FAIL.
- [ ] **Step 3: Ajustar a ferramenta** (pasta, mensagens, `.bat`, script).
- [ ] **Step 4: Cerimônia da chave** — rodar a ferramenta para criar a chave de venda
  `af-venda-2026-12` dentro de `Documents\AdegaFlow-Licencas` (comando `nova-chave` da própria
  ferramenta). A chave PRIVADA nasce e fica na pasta: **não abrir, não copiar, não citar**. Copiar
  para `licensing-keys.json` apenas a chave PÚBLICA que a ferramenta imprime. Lembrar o Gabriel
  de fazer a cópia de segurança da pasta num pen drive (sem a pasta não se gera código de ativação).
- [ ] **Step 5: Rodar os testes** do Step 2 → PASS.
- [ ] **Step 6: Gerar um código de teste ponta a ponta** — gerar com a ferramenta um código para um
  código-de-aparelho de teste e ativar no teste de ativação existente (`ActivationRuntimeTest`
  ou `ActivationControllerTest`, no caso de "código válido"), com o kid novo → PASS.
- [ ] **Step 7: Commit** — `Adega Flow: ferramenta de licenca e chave de venda propria` (o commit
  NÃO contém nada de `Documents\AdegaFlow-Licencas`; conferir `git show --stat`).

### Task 5: Documentos, suíte inteira e prova no emulador

**Files:**
- Modify: `README.md`, `ADEGA-LEIA.md` (marcar os itens 1–3 como feitos, deixando o item 4 "sem
  remoto"), `docs/UPDATE_CHANNEL.md`, `docs/RELEASE_SIGNING.md`, `docs/COMMERCIAL.md` (nome, pasta,
  variáveis), `.gitignore` (ignorar `AdegaFlow-Licencas` caso alguém copie para dentro do repositório)

- [ ] **Step 1:** Atualizar os documentos listados.
- [ ] **Step 2: Suíte inteira** (em segundo plano; demora): `bash scripts/check.sh` → testes, lint
  e build verdes. Colar o resumo da saída.
- [ ] **Step 3: Conferir o APK** — `& "$env:ANDROID_HOME\build-tools\<versão>\aapt2.exe" dump badging android-app\build\outputs\apk\debug\android-app-debug.apk | Select-String "package:|application-label"`
  → `package: name='com.adegaflow.app' versionCode='1' versionName='0.1.0'` e `application-label:'Adega Flow'`.
  E `Select-String -Path android-app\build\intermediates\**\BuildConfig.java -Pattern bgod` → vazio.
- [ ] **Step 4: Prova no emulador** — instalar o APK debug do Barber Flow (de `Documents\barber-flow`)
  e o do Adega Flow no mesmo emulador: os dois aparecem na gaveta, cada um com seu nome e ícone,
  abrir um não mostra dados do outro. Print das duas telas iniciais em `docs/design/2026-12-adega/fase0-lado-a-lado.png`.
- [ ] **Step 5: Commit** — `Adega Flow 0.1.0: documentos da identidade propria`

### Task 6: Conferir o conjunto (`diretor`)

- [ ] **Step 1:** Despachar o `diretor` com: as palavras do Gabriel (*"fazer um bot para adega,
  disque de bebida (...) a estrutura do Barber Flow (...) a gente pode modificar (...) para
  reaproveitar"*), este plano, o desenho, os SHAs das Tasks 1–5, e as provas coladas (saída da
  suíte, `aapt2 dump badging`, a trava recusando a pasta do Barber Flow, o print lado a lado).
- [ ] **Step 2:** Pergunta que ele responde: "o APK desta pasta já é um app separado que não
  ameaça o Barber Flow do Gabriel nem os clientes dele?" Veredito `SEGUE` / `CORRIGE` / `PARA`.
- [ ] **Step 3:** `CORRIGE` volta como tarefa nova; `SEGUE` fecha a Fase 0 e atualiza o bastão.
