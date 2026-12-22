# Canal de atualização dentro do app

Sem canal configurado no build, a aba **Instalação → Atualizações** informa que as atualizações automáticas ainda não foram ligadas neste aparelho e nenhuma requisição de rede é feita. O build exige as duas variáveis públicas juntas (ou nenhuma):

```powershell
$env:ADEGA_FLOW_UPDATE_MANIFEST_URL = 'https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json'
$env:ADEGA_FLOW_UPDATE_PUBLIC_KEY = '<chave pública X.509 SPKI em base64 gerada por atualizacao-chaves>'
.\scripts\barber-flow.ps1 build
```

> **Nota:** o repositório `BielWeed/adega-flow` existe e é público (branch `canal-atualizacao`). Os passos exatos para publicar uma versão estão em `PUBLICAR-VERSAO.md`.

A chave do manifesto de atualização é independente da chave de ativação (`chave-venda.pk8`) e da chave de assinatura Android (`release.keystore`). **Nunca** coloque a chave privada no repositório, em variáveis de build ou no APK.

## Hospedagem

O canal aponta para o repositório GitHub `BielWeed/adega-flow` (público; publicar nele é com o dono, pelo passo a passo de `PUBLICAR-VERSAO.md`):

- **Manifesto assinado:** `https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json`
  - Responde HTTP 200 diretamente. `UpdateClient` **não** segue redirecionamentos, limita a resposta a 16 KiB, usa `User-Agent: AdegaFlow`, aplica timeouts e não envia identificadores da barbearia nem dos clientes.
- **APK release:** anexo de um GitHub Release (o GitHub redireciona para o CDN de assets; `UpdateDownloader` segue manualmente até 5 redirecionamentos exclusivamente HTTPS na porta 443).

## Como funciona dentro do app

1. **Checagem automática silenciosa:** ao abrir o app (no máximo 1 vez a cada 1 hora, somente quando o canal está configurado), `UpdateAutoChecker` consulta o manifesto fora da thread principal; com o robô ligado, `UpdateBackgroundCheck` também consulta em segundo plano no máximo 1 vez a cada 1 hora (aproveitando o vigia do robô). Se houver versão mais nova válida, exibe um aviso discreto na tela inicial (e uma notificação única por versão quando detectada em segundo plano); qualquer falha de rede, validade ou segurança é ignorada silenciosamente na checagem automática e nenhum download começa sozinho.
2. **Verificação do manifesto (`UpdateVerifier`):**
   - Envelope JSON com exatamente `payload` e `signature` em Base64 padrão.
   - Assinatura `SHA256withECDSA` (ASN.1 DER, curva EC P-256 / `secp256r1`) sobre os bytes UTF-8 exatos do `payload`.
   - Campos exatos do `payload`: `packageName`, `versionCode`, `versionName`, `issuedAt`, `expiresAt`, `downloadUrl`, `sha256`.
   - **Validade máxima:** 180 dias (`expiresAt - issuedAt <= 180 dias`).
   - Se assinatura, estrutura, `packageName`, URL HTTPS ou hash falharem (ou `expiresAt - issuedAt > 180 dias`), a atualização é recusada com aviso de segurança.
   - Se a assinatura e todos os campos forem íntegros, mas o manifesto estiver fora da janela de validade (expirado ou `issuedAt` no futuro por relógio atrasado), a consulta manual exibe mensagem neutra (*"Não deu para confirmar a atualização agora. Tente mais tarde."*) sem tom de alarme.
3. **Download dentro do app (`UpdateDownloader`):** após toque explícito em **Atualizar agora**, o app baixa o APK para `filesDir/updates/<versionCode>.apk.part` (somente HTTPS, até 5 redirects HTTPS, limite de 150 MB, prazo de 10 minutos, `User-Agent: AdegaFlow`), calcula o **SHA-256** em streaming (comparação em tempo constante contra o hash do manifesto assinado) e só renomeia para `<versionCode>.apk` se o hash bater. Em qualquer falha o `.part` é apagado. Ao abrir o app, `UpdateCleanup` apaga `.part` antigos e APKs com versão menor ou igual à instalada.
4. **Conferência do APK antes de instalar (`UpdateApkValidator`):** antes de entregar o arquivo ao sistema, o app lê o APK baixado e exige:
   - mesmo `packageName` do app instalado;
   - `versionCode` maior que o instalado **e** igual ao do manifesto assinado;
   - **mesmo certificado de assinatura** do app instalado (API 28+: `GET_SIGNING_CERTIFICATES`, com fallback para `GET_SIGNATURES` caso `signingInfo` venha nulo no `getPackageArchiveInfo`; API 26–27: `GET_SIGNATURES`).
   - Qualquer divergência apaga o APK baixado imediatamente.
5. **Instalação via `PackageInstaller` (`UpdateInstaller`):**
   - Se o aparelho ainda não liberou "Instalar apps desconhecidos" para o Adega Flow, a tela leva o usuário para o ajuste do Android e retoma ao voltar.
   - Abandona qualquer sessão pendente anterior (`abandonSession`) antes de criar a nova sessão `MODE_FULL_INSTALL` com `USER_ACTION_REQUIRED` (sempre exige confirmação explícita do usuário na tela oficial do Android; nunca há instalação silenciosa).
   - No Android 10+, se o app estiver em segundo plano quando `STATUS_PENDING_USER_ACTION` chegar, o `UpdateRuntime` guarda o `confirmIntent` e abre a tela de confirmação do Android uma única vez quando o usuário retornar ao painel de Atualizações (`ON_RESUME`) ou tocar no botão da tela.

## Formato do manifesto

```json
{"payload":"<base64 padrão do JSON abaixo>","signature":"<base64 padrão da assinatura SHA256withECDSA ASN.1 DER>"}
```

Payload UTF-8 (datas em Unix milissegundos):

```json
{"packageName":"com.adegaflow.app","versionCode":25,"versionName":"0.4.3","issuedAt":1700000000000,"expiresAt":1710368000000,"downloadUrl":"https://github.com/BielWeed/adega-flow/releases/download/v0.4.3/android-app-release.apk","sha256":"<64 caracteres hexadecimais minúsculos do APK>"}
```

## Ferramenta de publicação (`license-tool`)

As chaves e o manifesto são gerados localmente pelo módulo `:license-tool`, usando uma pasta de chaves passada em `--pasta <diretorio>` (a de publicação é `%USERPROFILE%\Documents\AdegaFlow-Release`; o cofre de venda `AdegaFlow-Licencas` não é o lugar da chave de atualização):

A ferramenta roda com a pasta atual em `license-tool/`: todo caminho passado a ela tem de ser **absoluto** e **sem espaço** (o Gradle parte o `--args` em cada espaço). `atualizacao-chaves` e `atualizacao-manifesto` exigem `--pasta` e recusam rodar sem ela. Os comandos abaixo rodam na raiz do repositório.

1. **Criar o par de chaves de atualização (uma única vez; o do Adega Flow já existe):**

```powershell
.\gradlew.bat --no-daemon :license-tool:run --args="atualizacao-chaves --pasta C:/Users/Gabriel/Documents/AdegaFlow-Release"
```

- Grava a chave privada EC P-256 em `chave-atualizacao.pk8` dentro da pasta de `--pasta` (recusa sobrescrever se já existir).
- Imprime **apenas** a chave pública X.509 SPKI em base64 (o valor exato para `ADEGA_FLOW_UPDATE_PUBLIC_KEY`).
- Se os arquivos da chave do Adega Flow sumirem, **restaure do pen drive; não crie outra**: os aparelhos recusam.

2. **Gerar e assinar `manifest.json` a partir do APK release e do `output-metadata.json` do Gradle.** O script `scripts\canal-atualizacao.ps1` baixa o canal (o `--anterior` é o manifesto que está no ar), assina com `--pasta` na pasta de publicação e não envia nada. A pasta passada em `-Pasta` é a que recebeu o APK e o `output-metadata.json` no passo 1 de `PUBLICAR-VERSAO.md`, que tem o passo a passo completo (Release do APK, conferência e envio):

```powershell
.\scripts\canal-atualizacao.ps1 -Passo assinar -Modo publicar -Versao 0.4.4 -Pasta C:\wt\af12-publicar
```

- Lê `applicationId`, `versionCode` e `versionName` direto do `output-metadata.json` gerado pelo Android Gradle Plugin.
- Calcula o SHA-256 do APK exato.
- **Assine na hora de publicar.** Um manifesto assinado ANTES de uma retirada e publicado DEPOIS dela sai com o carimbo `issuedAt` mais velho que o do canal: a partir da 0.4.3, o aparelho que já leu o mais novo o recusa sem aviso, mesmo que a oferta já tenha saído dele (ver o fim desta seção). A ferramenta confere o carimbo antes de assinar e de gravar, mas só contra o arquivo que você passou e só naquele momento: uma retirada feita depois ela não vê. Por isso, em TODA publicação, confira o carimbo de novo imediatamente antes do push, com o canal atualizado (é o que o `-Passo enviar` do script faz, depois de conferir a assinatura e o APK da Release). Ela exige `--anterior <manifest.json>` (`versionCode` e `issuedAt` maiores), `--canal <manifest.json>` (confere o pacote e exige `issuedAt` maior sem comparar `versionCode`: para retirada ou para reassinar a MESMA versão, por exemplo com a validade vencendo) ou ambos; sem nenhum dos dois recusa, salvo com `--primeira` (apenas na primeira publicação de um canal).
- Retirar uma versão e reassinar a mesma versão têm seção própria em `PUBLICAR-VERSAO.md`: é o mesmo script, com `-Modo retirar` ou `-Modo reassinar`.
- Define `issuedAt = agora - 24h` (tolerância a relógios ligeiramente atrasados) e `expiresAt = issuedAt + dias` (padrão 120, máximo 180).
- Recusa publicar se `--anterior` tiver `versionCode >= novo` ou `issuedAt >= novo`.
- Assina com `chave-atualizacao.pk8` (`SHA256withECDSA`) e **auto-confere** o arquivo salvo reabrindo com a chave pública e rodando a mesma regra de validação do app.

**A partir da 0.4.3** o aparelho guarda o MAIOR `issuedAt` de manifesto válido que já leu (`max_manifest_issued_at`), que sobrevive à retirada e ao fim do processo. Todo manifesto mais velho que essa marca é ignorado por inteiro: não oferece versão, não retira, não conta como consulta feita (a próxima abertura lê de novo) e, em "Procurar atualização", a tela fica com a oferta que o canal ainda tem ou diz para tentar mais tarde; a recusa só acaba quando sai um manifesto de carimbo igual ou maior que a marca. Por isso o `issuedAt` publicado no canal só pode crescer. Então: assine na hora de publicar, com o relógio do computador certo, e, se sair um carimbo menor por engano, assine outro agora, maior que **todos** os já publicados.

## O que acontece se a chave do manifesto se perder

A chave pública (`ADEGA_FLOW_UPDATE_PUBLIC_KEY`) fica embutida dentro de cada APK instalado. Se o arquivo privado `chave-atualizacao.pk8` for perdido:

- Os aparelhos já instalados **não aceitarão** manifestos assinados por uma chave nova — a atualização dentro do app deixará de funcionar nesses aparelhos.
- A única maneira de recuperar o canal nos aparelhos já instalados é **reinstalação/atualização manual** enviando um novo APK compilado com a nova chave pública (desde que assinado com a mesma `release.keystore` do Android, os dados locais são preservados na atualização manual; se a `release.keystore` também se perder, o Android exigirá desinstalar antes de instalar).
- Por isso, faça cópia de segurança das **duas** pastas inteiras em mídia externa guardada fora do computador: `Documents\AdegaFlow-Release` (`release.keystore`, `keystore.properties`, `chave-atualizacao.pk8` e `chave-atualizacao.pub`) e `Documents\AdegaFlow-Licencas` (`chave-venda.pk8`, `chave-venda.kid` e `registro.csv`).

Debug e release assinados com chaves Android diferentes não se atualizam mutuamente. Hospedagem/IP e metadados de acesso precisam constar da política de privacidade.
