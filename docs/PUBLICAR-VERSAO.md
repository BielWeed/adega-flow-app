# Publicar uma versão no canal de atualização

Passo a passo para colocar uma versão nova do Adega Flow no ar, para os aparelhos que já têm o app se
atualizarem sozinhos (aba **Instalação → Atualizações**). Como o canal funciona por dentro:
`UPDATE_CHANNEL.md`. Como a chave de assinatura nasceu: `RELEASE_SIGNING.md`.

**Onde as coisas ficam**

| O quê | Onde | Observação |
|---|---|---|
| Pasta das chaves de publicação (fora do repositório) | `C:\Users\Gabriel\Documents\AdegaFlow-Release` | `release.keystore` + `keystore.properties` (assinam o APK), `chave-atualizacao.pk8` (assina o manifesto) e `chave-atualizacao.pub` (a única parte pública). Nunca abrir, copiar para o repositório, colar em conversa nem subir. Cópia da pasta inteira em pen drive. |
| Cofre de venda (outra coisa) | `Documents\AdegaFlow-Licencas` | Chave que assina códigos de ativação. Esta publicação não mexe nele. |
| Canal (manifesto assinado) | `https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json` | Branch `canal-atualizacao` do repositório público `BielWeed/adega-flow`, que só tem o arquivo `manifest.json` (e um `README.md`). |
| APK | Anexo de uma Release do mesmo repositório | `https://github.com/BielWeed/adega-flow/releases/download/v<versão>/android-app-release.apk` |

**Valores públicos de conferência** (se algum não bater, pare: o APK ou a chave estão errados)

- SHA-256 do certificado que assina o APK: `f2042c71b2b1a3a16bd652406cd85de2338462c0022b1766b49b27bc07f25107`
- Chave pública do canal (`chave-atualizacao.pub`, também embutida no APK):
  `MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEiwlErTPAkQO5IpF/a+9AGQ+4Eq3maQx4bU6r1ui6pJ3Pu0A2PwfII0IBvboCTLqUDXuccxNv7FewjeYhuGQs6w==`

Todos os comandos abaixo são PowerShell (Windows PowerShell 5.1), um por vez, de dentro da pasta do projeto,
no commit **exato** que vai ser publicado (`git rev-parse HEAD` anota qual é).

## 0. Antes de começar

- O `versionCode` em `android-app/build.gradle.kts` precisa ser **maior** que o do último manifesto
  publicado (o Android recusa downgrade e a ferramenta recusa `versionCode` menor ou igual ao `--anterior`).
  Quando este texto foi escrito o canal oferecia a `0.4.3` / `versionCode 25`: confira sempre o valor atual no arquivo.
- CI verde no commit, revisão aprovada, `scripts/check.sh` com `EXIT 0`.
- Variável de versão usada nos comandos (troque a cada versão):

```powershell
$v   = '0.4.4'                        # a versão NOVA, a que vai ao ar
$rel = 'C:\Users\Gabriel\Documents\AdegaFlow-Release'
$out = 'C:\wt\af12-publicar'        # pasta de trabalho; qualquer pasta vazia, SEM espaço no caminho
New-Item -ItemType Directory -Force $out | Out-Null
```

Assinar e enviar o manifesto é feito por um script, `scripts\canal-atualizacao.ps1`, que para com `PARE: ...` quando
algo não confere (inclusive quando o `git`, o `gh` ou o Gradle falham ou não existem). Ele confere sozinho:

- o **relógio do computador** contra o do GitHub antes de assinar (mais de 5 minutos de diferença, ou sem conseguir
  ler, ele para);
- a **chave**: só assina e só envia manifesto assinado com a chave pública da tabela acima, a que está nos aparelhos;
- o **APK da Release**: antes de enviar, baixa o APK publicado e exige o mesmo SHA-256 do manifesto;
- o **canal de agora**: carimbo e `versionCode`.

A pasta de chaves é `%USERPROFILE%\Documents\AdegaFlow-Release`. Para usar uma cópia restaurada em outro lugar,
acrescente `-Cofre <caminho>`: a chave de lá tem de ser a mesma.

## 1. Gerar o APK assinado

Cole o bloco inteiro de uma vez. Ele só copia para `$out` o APK de um build que terminou bem.

```powershell
if (-not $rel -or -not $out) {
  'PARE: rode o bloco do passo 0 antes.'
} else {
  $env:ADEGA_FLOW_RELEASE_DIR = $rel
  if (Test-Path "$out\android-app-release.apk") { Remove-Item -Force "$out\android-app-release.apk" }
  if (Test-Path "$out\output-metadata.json") { Remove-Item -Force "$out\output-metadata.json" }
  .\gradlew.bat --no-daemon :android-app:assembleRelease
  if ($LASTEXITCODE -eq 0) {
    Copy-Item -Force android-app\build\outputs\apk\release\android-app-release.apk $out
    Copy-Item -Force android-app\build\outputs\apk\release\output-metadata.json $out
  } else {
    'PARE: o build falhou; nada foi copiado.'
  }
}
```

Sem `ADEGA_FLOW_RELEASE_DIR` (ou sem `chave-atualizacao.pub` nela) o Gradle **recusa** gerar o release.

## 2. Conferir o APK

```powershell
& "$env:ANDROID_HOME\build-tools\34.0.0\apksigner.bat" verify --verbose --print-certs "$out\android-app-release.apk"
Get-FileHash "$out\android-app-release.apk" -Algorithm SHA256
```

Tem de aparecer `Verifies`, um signatário só, e o `certificate SHA-256 digest` igual ao da tabela acima.
Anote o hash do arquivo: o manifesto vai amarrar exatamente este APK.

## 3. Gerar e assinar o manifesto

**Assine na hora de publicar:** faça os passos 3, 4 e 5 de uma sentada só. O manifesto leva um carimbo de quando
foi assinado (`issuedAt`), e um manifesto assinado ANTES de uma retirada (ou de outra publicação) e publicado
DEPOIS sai com o carimbo mais velho que o do canal: o aparelho com a 0.4.3 ou mais nova que já leu o mais novo o
recusa sem avisar ninguém. Se parou no meio, volte a este passo.

```powershell
.\scripts\canal-atualizacao.ps1 -Passo assinar -Modo publicar -Versao $v -Pasta $out
```

O script apaga o manifesto que tenha sobrado, baixa o canal (clone novo em `$out\canal`) e assina o APK de `$out`,
o mesmo que vai para a Release, com o manifesto do canal como `--anterior`. **Nada é enviado neste passo.**

- A ferramenta só assina se souber com o que comparar. Com `--anterior` ela recusa `versionCode` menor ou igual e
  carimbo `issuedAt` menor ou igual ao do canal, antes de abrir a chave e sem tocar no arquivo de saída. Sem
  `--anterior`, `--canal` ou `--primeira` ela recusa. `--primeira` é só para um canal que nunca teve manifesto
  (não é o caso do canal da Adega, que já tem versões publicadas).
- A recusa por carimbo mostra os dois horários. As causas: relógio do computador atrasado agora, ou adiantado
  numa publicação anterior (o carimbo do canal ficou no futuro).
- A ferramenta lê `chave-atualizacao.pk8` sozinha, nunca imprime a chave e **reabre o arquivo gravado**
  conferindo assinatura e validade com a mesma regra do app. Saída esperada: `Manifesto gerado e
  auto-conferido com sucesso`, depois `Assinado, nada foi enviado`, com a versão `$v`.
- Validade: 120 dias. Passando disso o app deixa de enxergar a versão: publicar antes uma versão nova ou
  reassinar a mesma (seção "Reassinar a mesma versão").

## 4. Conferir o manifesto (antes de subir)

A conferência da assinatura é a do próprio app: `UpdateVerifier` aceita o manifesto com a chave pública acima,
devolve a versão e o hash do APK do passo 2, e recusa pacote errado, texto adulterado, chave de outro canal e
manifesto vencido. Para refazer a prova, copie temporariamente um teste que chame `UpdateVerifier` sobre
`$out\manifest.json` (foi o que se fez no ensaio de 18/12/2026; ele não fica no repositório porque depende de
caminhos desta máquina). Rápida, sem Gradle: o `sha256` dentro do manifesto tem de ser o hash do passo 2:

```powershell
$p = (Get-Content "$out\manifest.json" -Raw | ConvertFrom-Json).payload
[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($p))
```

Confira `packageName` = `com.adegaflow.app`, `versionCode`, `versionName`, `downloadUrl` (termina em
`v$v/android-app-release.apk`) e `sha256` = hash do passo 2. O carimbo contra o canal se confere no passo 5b,
imediatamente antes do push.

## 5. Publicar (só depois de tudo acima conferido, e com a autorização do dono)

A ordem importa: **primeiro o APK, depois o manifesto**. Manifesto no ar apontando para APK que ainda não existe
faz o aparelho oferecer uma atualização que não baixa.

**5a. Release com o APK**

Cole o bloco inteiro de uma vez:

```powershell
if (-not $v -or -not $out) {
  'PARE: rode o bloco do passo 0 antes.'
} else {
  $global:LASTEXITCODE = 1
  $saidaView = & gh release view "v$v" --repo BielWeed/adega-flow 2>&1
  $codigoView = $LASTEXITCODE
  if ($codigoView -eq 0) {
    "PARE: a Release v$v ja existe e NAO foi trocada. O passo 5b confere se o APK dela e o do manifesto."
  } elseif (($saidaView -join "`n") -match 'release not found|\bHTTP 404\b') {
    $global:LASTEXITCODE = 1
    gh release create "v$v" "$out\android-app-release.apk" --repo BielWeed/adega-flow --title "Adega Flow $v" --notes "Versão $v"
    if ($LASTEXITCODE -ne 0) { 'PARE: a Release nao foi criada. Nao siga para o 5b.' }
  } else {
    "PARE: nao foi possivel consultar a Release v$v (erro diferente de 404). Nada foi criado."
    $saidaView
  }
}
```

Confira que o endereço baixa (resposta 302 para o CDN do GitHub é normal):

```powershell
(Invoke-WebRequest "https://github.com/BielWeed/adega-flow/releases/download/v$v/android-app-release.apk" -Method Head -MaximumRedirection 5 -UseBasicParsing).StatusCode
```

**5b. Manifesto no canal**

Assine na hora de publicar: se passou tempo desde o passo 3, ou se houve uma retirada ou outra publicação no
meio, volte ao passo 3.

```powershell
.\scripts\canal-atualizacao.ps1 -Passo enviar -Modo publicar -Versao $v -Pasta $out
```

O script confere a assinatura do manifesto, baixa o APK da Release `v$v` e compara o SHA-256, atualiza o clone do
passo 3 e compara com o canal **de agora**: só copia e sobe se a versão for `$v` e o `issuedAt` e o `versionCode`
novos forem maiores. Qualquer outra coisa termina em `PARE: ...` sem enviar. Se o push for recusado (`rejected`), o canal mudou enquanto isso: volte ao passo 3. **Nunca** use `--force`
nem faça `git pull` seguido de `push` do mesmo manifesto.

## 6. Conferir no ar

O `raw.githubusercontent.com` guarda cópia por até uns 5 minutos; repita se vier o arquivo antigo ou 404.

Diga qual manifesto foi enviado (na publicação normal é o de `$out`; a retirada e a reassinatura dão a linha
delas):

```powershell
$assinado = "$out\manifest.json"
```

E compare:

```powershell
if (-not $assinado -or -not (Test-Path $assinado)) {
  'PARE: aponte $assinado para o manifesto que foi enviado.'
} else {
  $no_ar = (Invoke-WebRequest "https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json" -UseBasicParsing).Content
  if ($no_ar.Trim() -eq (Get-Content $assinado -Raw).Trim()) { 'IGUAL: o canal esta com este manifesto' } else { 'DIFERENTE: esperar o cache e repetir' }
}
```

Depois, num celular com o app anterior e o canal ligado: **Instalação → Atualizações → Procurar atualização**
deve oferecer a versão nova; o aviso espontâneo aparece em até 1 hora.

## Reassinar a mesma versão (validade vencendo)

Publica de novo a versão que já está no canal, só com carimbo e validade novos. O APK tem de ser o **mesmo da
Release** (compilar de novo sai diferente byte a byte), e a ferramenta compara com `--canal`, não com
`--anterior`, que recusa `versionCode` igual. Precisa da chave de atualização, como numa publicação normal, e da
autorização do dono para o envio. Troque `0.4.3` pela versão que está no canal:

```powershell
$v = '0.4.3'
$pasta = Join-Path $env:SystemDrive 'adega-tmp'
.\scripts\canal-atualizacao.ps1 -Passo assinar -Modo reassinar -Versao $v -Pasta $pasta
```

O script confere que o canal oferece essa versão, baixa o APK da Release `v$v`, confere o SHA-256 contra o do canal e
assina. Terminando em `Assinado`, envie (confere o canal de novo antes do push):

```powershell
.\scripts\canal-atualizacao.ps1 -Passo enviar -Modo reassinar -Versao $v -Pasta $pasta
```

Para o passo 6: `$assinado = "$pasta\reassinar\manifest.json"`.

## Como desfazer

- Tirar a versão do ar para quem ainda não atualizou: **publicar um manifesto NOVO, assinado agora, da versão
  anterior** (seção "Retirar uma versão do canal", logo abaixo). **Nunca** `git revert` no clone do canal: ele
  devolve o manifesto antigo com o carimbo `issuedAt` ANTIGO, e o app só tira o aviso "Nova versão" da bandeja
  quando o manifesto lido tem carimbo igual ou posterior ao do aviso (`UpdateNotification.clearIfWithdrawn`). Com o
  carimbo antigo o aviso da versão retirada fica preso na bandeja.
- A retirada começa SEMPRE apagando a Release da versão retirada (passo R0): enquanto o APK dela existir, um
  aparelho que leu o manifesto dela na última hora ainda a instala pelo botão "Atualizar agora".
- Quem **já** instalou a versão nova continua com ela: o Android não aceita instalar por cima uma versão com
  `versionCode` menor. A correção é sempre publicar uma versão com `versionCode` maior.

## Retirar uma versão do canal

**A partir de qual versão:** as regras de carimbo da caça K4 (um manifesto mais velho que o da oferta também não a
TROCA por outra versão, nem menor nem maior) valem para o aparelho que já roda a **0.4.2** ou mais nova. Quem ainda
está na 0.4.1 ou antes não as tem: numa retirada, conte com aparelhos dos dois tipos e nunca pule apagar a Release
primeiro.

Retirar a versão N é publicar de novo o manifesto da versão anterior (N-1, a que a maioria ainda tem), assinado
**agora**: o app lê um manifesto sem versão nova e, como o carimbo `issuedAt` dele é igual ou posterior ao do aviso e ao da oferta da N,
tira o aviso da bandeja e a oferta da tela (em até 1 hora, na abertura do app ou em "Procurar atualização").
Um manifesto MAIS VELHO que o da oferta (cache atrasado do CDN, ou uma consulta que começou antes de a versão ser
anunciada) não retira nada: a oferta, o APK já conferido e o aviso ficam, e a consulta seguinte decide.
Precisa do APK da N-1 (o mesmo que está na Release `v<N-1>`) e da chave de atualização, como numa publicação normal.

Por que **`--canal` em vez de `--anterior`**: com `--anterior` a ferramenta compara o `versionCode` do APK com o do
manifesto e recusa menor ou igual (`UpdateManifestPublisher.publish`, "precisa ser maior que a do manifesto
anterior"). Na retirada o `versionCode` é, de propósito, MENOR que o do canal. Com `--canal` (o manifesto que está
no ar) ela não compara `versionCode`: confere o pacote e exige o carimbo `issuedAt` novo maior que o do canal, antes
de assinar. O envio (R2) confere de novo, porque o canal pode ter mudado depois da assinatura.

```powershell
$retirada = '0.4.3'                               # versão com defeito, a tirar do canal
$ant   = '0.4.2'                                  # versão a voltar a oferecer (a que tem Release v$ant)
# Caminho SEM espaço: o `--args` do Gradle é partido em cada espaço. `$env:TEMP` costuma ficar dentro da pasta do
# usuário, que pode ter espaço no nome ("C:\Users\Maria Souza\...").
$base  = Join-Path $env:SystemDrive 'adega-tmp'
```

**R0. Apagar a Release da versão retirada, ANTES de tudo.** O app guarda por até 1 hora a versão que leu no
canal e, ao toque em "Atualizar agora", baixa o APK direto, sem consultar o canal de novo. Com a Release apagada,
esse download dá 404, o app limpa a oferta e volta a consultar o canal:

```powershell
if (-not $retirada) { 'PARE: rode o bloco de preparo da retirada.' } else { gh release delete "v$retirada" --repo BielWeed/adega-flow --cleanup-tag --yes }
```

**R1. Assinar, na hora de publicar** (nada é enviado):

```powershell
.\scripts\canal-atualizacao.ps1 -Passo assinar -Modo retirar -Versao $ant -Pasta $base
```

O script baixa o APK da Release `v$ant` (o arquivo que os aparelhos baixariam; recompilar sairia diferente byte a
byte), lê o `versionCode` e o `versionName` **do próprio APK** com o `aapt2` do Android SDK (`ANDROID_HOME`), confere
que é `com.adegaflow.app` na versão `$ant`, e assina com `--canal` no lugar de `--anterior`.

**R2. Conferir e subir**, logo em seguida:

```powershell
.\scripts\canal-atualizacao.ps1 -Passo enviar -Modo retirar -Versao $ant -Pasta $base
```

O script só sobe se o `issuedAt` novo for MAIOR que o do canal (senão o aviso não sairia da bandeja) e o
`versionCode` for menor. Qualquer outra coisa termina em `PARE: ...` sem enviar. Se o push for recusado, o canal
mudou: recomece a retirada, sem `--force`.

**R3. Conferir no ar.** Depois do cache de uns 5 minutos do `raw.githubusercontent.com`, o canal tem de ser igual ao
manifesto da retirada: rode `$assinado = "$base\retirada\manifest.json"` e o bloco de comparação do passo 6.

Aparelho que já tinha o aviso da versão retirada gravado por uma versão do app **anterior à 0.3.9** (sem carimbo
guardado) não tira o aviso por retirada: ele sai quando o aparelho instalar uma versão igual ou maior que a avisada ou quando
sair uma versão maior ainda.

## Testar o script de publicação

Depois de mexer em `scripts\canal-atualizacao.ps1` ou neste passo a passo. Não usa rede nem chave de verdade:

```powershell
.\gradlew.bat --no-daemon :license-tool:test
.\scripts\testar-canal-atualizacao.ps1
```

Tem de terminar em `FALHAS: 0`.

## Se a chave se perder

`chave-atualizacao.pk8` perdida: os aparelhos já instalados não aceitam manifestos de outra chave; só
reinstalação manual de um APK novo (compilado com a chave pública nova) recupera o canal.
`release.keystore` perdida: o Android recusa atualizar por cima, só desinstalando antes (perde os dados locais).
Por isso a cópia em pen drive da pasta `AdegaFlow-Release` inteira é parte da publicação, não opcional.
