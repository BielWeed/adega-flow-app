# Adega Flow — por onde continuar

Escrito em 15/12/2026. O texto antigo deste arquivo (modelo com servidor, login e assinatura
mensal) foi trocado por este. A versão anterior continua no histórico do git
(`git log -- PROXIMO-PASSO.md`).

## Como o produto funciona agora (venda única, sem servidor)

- O cliente (adega/disque bebida) compra **uma vez** (permanente) ou contrata um plano com prazo
  (**mensal**, **trimestral** ou **semestral**), e também pode fazer **teste grátis** (padrão de
  7 dias; `--dias 1..30` na CLI). Não existe login nem servidor.
- O app abre direto na tela principal. O **robô do WhatsApp** só liga depois que o app é **ativado**.
- Ativar = o cliente manda o **código do aparelho** dele para você, e você devolve um **código de
  ativação**. Esse código só funciona **naquele celular** (vitalício no plano permanente, ou até o
  fim do dia em horário de Brasília no teste grátis e nos planos de 1, 3 ou 6 meses).
- Quem emite os códigos é só você, com a **pasta de venda** `AdegaFlow-Licencas`
  (`C:\Users\Gabriel\Documents\AdegaFlow-Licencas`: `chave-venda.pk8`, `chave-venda.kid`,
  `registro.csv` e a pasta `bin`). A chave de assinatura do APK e do canal de atualização fica em
  **outra pasta**: `AdegaFlow-Release` (`C:\Users\Gabriel\Documents\AdegaFlow-Release`:
  `release.keystore`, `keystore.properties`, `chave-atualizacao.pk8` e `chave-atualizacao.pub`).
  Essas duas pastas **nunca** vão para o git, para o WhatsApp nem para a internet.

## Receita 1 — vender: gerar o código de ativação

1. O barbeiro instala o **APK de venda** (receita 2) no celular dele e abre o app.
2. Ele abre **Instalação › Ativação** (pílula **Instalação**, no alto à direita; o primeiro item da
   lista, "Ativar o aparelho", também leva lá) e toca em **Enviar pelo WhatsApp** (ou **Copiar**).
   Isso manda para você o código do aparelho dele, parecido com
   `GR9T-PAS9-3J6K-Q96N-01C6-M800-V8QA`.
3. No seu computador, abra a pasta do projeto `adega-bot` e dê **duplo clique** em
   `Gerar-Codigo-Adega-Flow.bat`.
4. Na janela preta: escolha o tipo (**1** Permanente, **2** Teste grátis 7 dias, **3** Mensal,
   **4** Trimestral ou **5** Semestral), cole o código do aparelho e aperte **Enter**. Depois digite
   o nome do cliente (pode deixar em branco) e aperte **Enter**. Nos planos **3**, **4** e **5**, se
   o aparelho já tiver plano pago válido no registro, a ferramenta pergunta se o novo código **soma**
   (`S`) ou conta de hoje (`N`).
5. Aparece **"PRONTO! O codigo de ativacao foi COPIADO"**. Abra o WhatsApp do barbeiro, cole
   (**Ctrl + V**) e envie. É um texto longo, e está certo ser longo.
6. O barbeiro copia a mensagem, abre **Instalação › Ativação**, toca em **Colar** e depois em **Ativar**. Pode
   colar a mensagem inteira, com "Pronto, tá liberado" junto: o app acha o código sozinho. Deve
   aparecer **"Pronto! Adega Flow ativado neste aparelho."**
7. Cada código emitido fica anotado em `AdegaFlow-Licencas\registro.csv` (data, cliente, código
   do aparelho e código de ativação).

Se aparecer **"Este código é de outro aparelho"**: o código de ativação foi feito para outro
celular. Peça o código do aparelho de novo (em **Instalação › Ativação** do celular certo) e gere outro.

Na primeira vez depois de uma atualização do projeto, o `.bat` escreve "Atualizando a ferramenta"
e demora alguns segundos. É normal.

## Receita 2 — montar o APK de venda

No PowerShell, dentro da pasta do projeto `adega-bot`:

```powershell
$env:JAVA_HOME = 'C:/Program Files/Android/Android Studio/jbr'
$env:ANDROID_HOME = 'C:/Users/Gabriel/Documents/android_RN14/android'
$env:ADEGA_FLOW_RELEASE_DIR = "$env:USERPROFILE\Documents\AdegaFlow-Release"
.\gradlew.bat --no-daemon --max-workers=1 :android-app:assembleRelease
```

O APK pronto fica em `android-app\build\outputs\apk\release\android-app-release.apk`. É esse arquivo
que você manda para o cliente.

- Sem a linha do `ADEGA_FLOW_RELEASE_DIR` (ou sem `release.keystore`, `keystore.properties` e
  `chave-atualizacao.pub` em `AdegaFlow-Release`), o Gradle **para** (e também recusa se apontar
  para `BarberFlow-Licencas`). É a trava de segurança: nunca sai APK de venda sem a sua assinatura e
  sem a chave pública de atualização.
- O APK de venda é assinado com o `release.keystore` da pasta `AdegaFlow-Release`. **Todas as
  atualizações futuras** precisam ser assinadas com ele, senão o Android recusa atualizar por cima.

## Aviso importante — APK de teste não é APK de venda

O código do aparelho **muda** conforme a assinatura do APK. O mesmo celular mostra um código no
**APK de teste** (debug, o que sai de `assembleDebug`) e **outro código** no **APK de venda**.
Portanto, um código de ativação gerado para o APK de teste **não funciona** no APK de venda (e o
contrário também). Para vender, sempre peça o código **depois** de instalar o APK de venda.
(Medido em 15/12: no emulador, o debug mostrou `GR9T-...-V8QA` e o de venda mostrou
`3JHZ-...-10EY`; o código de um foi recusado no outro.)

## Receita 3 — backup das pastas de chaves no pen drive (faça hoje)

**Perder `AdegaFlow-Licencas` = não conseguir mais emitir códigos de ativação. Perder
`AdegaFlow-Release` = não conseguir mais assinar atualizações do app nem manifestos do canal.**
Não existe segunda cópia em lugar nenhum. Faça pelo menos uma cópia das **duas pastas** em pen drive
e guarde em local seguro (não deixe o pen drive plugado e não mande as pastas por WhatsApp, e-mail
ou nuvem).

1. Espetar o pen drive e descobrir a letra dele (por exemplo `E:`):

   ```powershell
   Get-PSDrive -PSProvider FileSystem
   ```

2. Copiar as duas pastas inteiras (troque `E:` pela letra do seu pen drive):

   ```powershell
   foreach ($nome in 'AdegaFlow-Licencas', 'AdegaFlow-Release') {
       $origem  = "$env:USERPROFILE\Documents\$nome"
       $destino = "E:\$nome"
       New-Item -ItemType Directory -Force $destino | Out-Null
       Copy-Item -Recurse -Force "$origem\*" $destino
   }
   ```

3. Conferir que tudo chegou igual nas duas pastas:

   ```powershell
   $falhas = 0
   foreach ($nome in 'AdegaFlow-Licencas', 'AdegaFlow-Release') {
       $origem  = "$env:USERPROFILE\Documents\$nome"
       $destino = "E:\$nome"
       "=== $nome ==="
       Get-ChildItem -Recurse -File $origem | ForEach-Object {
           $relativo = $_.FullName.Substring($origem.Length)
           $copia = Join-Path $destino $relativo
           $igual = (Test-Path $copia) -and ((Get-FileHash $_.FullName).Hash -eq (Get-FileHash $copia).Hash)
           if (-not $igual) { $falhas++ }
           '{0}  {1}' -f $(if ($igual) { 'OK    ' } else { 'FALTOU' }), $relativo
       }
   }
   if ($falhas -eq 0) { 'TUDO CERTO: todos os arquivos chegaram iguais.' } else { "ATENCAO: $falhas arquivo(s) nao chegaram. Repita a copia." }
   ```

   Tem que aparecer **TUDO CERTO**, com:
   - em `AdegaFlow-Licencas`: `chave-venda.pk8`, `chave-venda.kid` e `registro.csv` (mais a pasta `bin`);
   - em `AdegaFlow-Release`: `release.keystore`, `keystore.properties`, `chave-atualizacao.pk8` e
     `chave-atualizacao.pub`.
   Se aparecer `FALTOU` em algum, repita o passo 2.
4. Repita o passo 2 e 3 sempre que o `registro.csv` crescer (a cada venda ou emissão de código),
   para a cópia não ficar velha.

## O que já está pronto

- Ativação offline por código (venda única) no app, com a tela **Instalação › Ativação** no lugar da
  antiga aba Conta; o app abre sem login.
- Ferramenta do dono (`Gerar-Codigo-Adega-Flow.bat`) e a pasta de chaves criadas; a chave pública
  de venda (`af-venda-2026-12`) está em `android-app/licensing-keys.json`.
- A chave pública de teste antiga (`bf-teste-2026-09-a`) está **aposentada**: o build recusa
  qualquer APK que a contenha.
- Provado no emulador em 15/12: atualização do app antigo (com conta) por cima, sem perder a
  agenda; ativação com o `.bat`; recusa de código de outro aparelho; ativação com APK de venda.

## O que ainda falta

1. **Teste no celular do dono:** o app que está nele é o de TESTE (debug). O APK de venda tem outro
   selo e o Android NÃO deixa instalá-lo por cima: só desinstalando, o que apaga a agenda do
   celular. Por isso o celular de teste do dono continua no APK de teste: atualizar com
   `adb install -r` do debug novo (nunca desinstalar nem limpar dados), abrir **Instalação › Ativação**, gerar
   o código com o `.bat` a partir do código do aparelho que aparece NESSE app, e ativar. Conferir
   também que o app abre sem login (a conta antiga some sozinha).
2. **Backup do código do app:** o pen drive salva as pastas `AdegaFlow-Licencas` (chave de venda,
   registro e ferramenta) e `AdegaFlow-Release` (keystore de release e chaves do canal de
   atualização). Código do app: repositório remoto no GitHub (`BielWeed/adega-flow-app`). O canal
   público de atualização e os APKs de Release ficam em `BielWeed/adega-flow`.
3. Pendências de produto que continuam valendo desde setembro (nenhuma depende de servidor):
   matriz de mensagens C3/C1, reteste D1 (fechar das recentes, reabrir, mandar mensagem), onboarding guiado
   sem ADB (o barbeiro instala e configura tudo sozinho no celular) e revisão jurídica.
4. Preço da venda: decisão do dono.
5. Conta de desenvolvedor Google Play (US$ 25, taxa única) para entregar pela Play Store: tira o aviso do
   Play Protect e o "Acesso negado ao app". Decisão do dono em 16/12/2026: pagar em janeiro/2027. Contexto: desde
   30/09/2026 o Brasil exige desenvolvedor cadastrado nas lojas participantes; para app instalado por arquivo o
   Google prevê a exigência em 2027 (developer.android.com/developer-verification). A Play exige `targetSdk` 36.
6. Guia de instalação com fotos dos avisos do Android para mandar ao barbeiro junto com o APK.

## Ambiente de trabalho (Windows, PowerShell)

Este é um app Android em Kotlin/Compose. Não há `npm` nem servidor para subir.

```powershell
$env:JAVA_HOME = 'C:/Program Files/Android/Android Studio/jbr'
$env:ANDROID_HOME = 'C:/Users/Gabriel/Documents/android_RN14/android'
.\gradlew.bat --no-daemon --max-workers=1 :licensing-core:test :license-tool:test :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug
```

- Rode **um Gradle por vez** (o PC tem pouca memória) e não com o emulador ligado.
- O APK de teste (debug) tem que ser assinado com a chave debug original
  (`C:\Users\Gabriel\.android\debug.keystore`), senão o `adb install -r` recusa atualizar por cima.
- Instalar no celular de uso: **só** `adb install -r`. Nunca `uninstall`, `pm clear` ou
  `connectedDebugAndroidTest` nesse aparelho (apagam a agenda e a ativação).
- Quem desenvolve testa no **emulador** (`Pixel_3a_API_34_extension_level_7_x86_64`).
- Documentos de referência: o desenho em `docs/superpowers/specs/2026-12-15-ativacao-offline-design.md`
  e o plano em `docs/superpowers/plans/2026-12-15-ativacao-offline.md`.
- Repositório remoto do app: `BielWeed/adega-flow-app` (Releases e canal de atualização:
  `BielWeed/adega-flow`). As duas pastas de chaves ficam sempre fora do Git.
