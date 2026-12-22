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
  Versão atual desta linha: `0.2.4` / `versionCode 6` (no canal desde 18/12/2026: 0.2.0 / 2).
- CI verde no commit, revisão aprovada, `scripts/check.sh` com `EXIT 0`.
- Variável de versão usada nos comandos (troque a cada versão):

```powershell
$v   = '0.2.4'
$rel = 'C:\Users\Gabriel\Documents\AdegaFlow-Release'
$out = 'C:\wt\af12-publicar'        # pasta de ensaio; qualquer pasta vazia serve
New-Item -ItemType Directory -Force $out | Out-Null
```

## 1. Gerar o APK assinado

```powershell
$env:ADEGA_FLOW_RELEASE_DIR = $rel
.\gradlew.bat --no-daemon :android-app:assembleRelease
Copy-Item -Force android-app\build\outputs\apk\release\android-app-release.apk $out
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
DEPOIS sai com o carimbo mais velho que o do canal: o aparelho com a 0.4.2 ou mais nova que já leu o mais novo o
recusa sem avisar ninguém. Se parou no meio, volte a este passo.

Primeiro baixe o manifesto que está no ar (clone novo, é ele o `--anterior`) e apague o manifesto que tenha
sobrado de uma tentativa antiga; depois assine:

```powershell
$canal = "$out\canal"
if (Test-Path $canal) { Remove-Item -Recurse -Force $canal }
git clone --branch canal-atualizacao --single-branch https://github.com/BielWeed/adega-flow.git $canal
if (Test-Path "$out\manifest.json") { Remove-Item -Force "$out\manifest.json" }
.\gradlew.bat --no-daemon :license-tool:run --args="atualizacao-manifesto --apk $($PWD.Path -replace '\\','/')/android-app/build/outputs/apk/release/android-app-release.apk --metadata $($PWD.Path -replace '\\','/')/android-app/build/outputs/apk/release/output-metadata.json --url https://github.com/BielWeed/adega-flow/releases/download/v$v/android-app-release.apk --dias 120 --anterior $($canal -replace '\\','/')/manifest.json --saida $($out -replace '\\','/')/manifest.json --pasta $($rel -replace '\\','/')"
```

- Os caminhos precisam ser **absolutos** (o Gradle roda a ferramenta de dentro de `license-tool`) e **sem
  espaço** (o Gradle parte o `--args` em cada espaço).
- A ferramenta só assina se souber com o que comparar. Com `--anterior` ela recusa `versionCode` menor ou igual e
  carimbo `issuedAt` menor ou igual ao do canal, antes de abrir a chave e sem tocar no arquivo de saída. Sem
  `--anterior`, `--canal` ou `--primeira` ela recusa. `--primeira` é só para um canal que nunca teve manifesto
  (não é o caso do canal da Adega, que já tem versões publicadas).
- A recusa por carimbo mostra os dois horários. A causa costuma ser o relógio do computador atrasado.
- A ferramenta lê `chave-atualizacao.pk8` sozinha, nunca imprime a chave e **reabre o arquivo gravado**
  conferindo assinatura e validade com a mesma regra do app. Saída esperada: `Manifesto gerado e
  auto-conferido com sucesso`, com a versão `0.2.4 (6)` e o SHA-256 do APK.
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

```powershell
gh release create "v$v" "$out\android-app-release.apk" --repo BielWeed/adega-flow --title "Adega Flow $v" --notes "Versão $v"
```

Confira que o endereço baixa (resposta 302 para o CDN do GitHub é normal):

```powershell
(Invoke-WebRequest "https://github.com/BielWeed/adega-flow/releases/download/v$v/android-app-release.apk" -Method Head -MaximumRedirection 5 -UseBasicParsing).StatusCode
```

**5b. Manifesto no canal**

Assine na hora de publicar: se passou tempo desde o passo 3, ou se houve uma retirada ou outra publicação no
meio, volte ao passo 3. Cole o bloco inteiro de uma vez: ele atualiza o clone do passo 3, confere o carimbo contra
o canal **de agora** e só copia e sobe se o `issuedAt` e o `versionCode` novos forem maiores.

```powershell
git -C $canal pull --ff-only
function Get-Carimbo($arq) {
  $b64 = (Get-Content $arq -Raw | ConvertFrom-Json).payload
  [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($b64)) | ConvertFrom-Json
}
$velho = $null
$novo  = $null
$velho = Get-Carimbo "$canal\manifest.json"
$novo  = Get-Carimbo "$out\manifest.json"
"canal: versionCode $($velho.versionCode) issuedAt $($velho.issuedAt)"
"novo : versionCode $($novo.versionCode) issuedAt $($novo.issuedAt)"
if ($velho.issuedAt -and $novo.versionName -eq $v -and $novo.issuedAt -gt $velho.issuedAt -and $novo.versionCode -gt $velho.versionCode) {
  Copy-Item -Force "$out\manifest.json" "$canal\manifest.json"
  git -C $canal add manifest.json
  git -C $canal commit -m "Canal: versao $v"
  git -C $canal push origin canal-atualizacao
} else {
  'PARE: nada foi enviado. Assine de novo (passo 3).'
}
```

Se o push for recusado (`rejected`), o canal mudou enquanto isso: volte ao passo 3. **Nunca** use `--force` nem
faça `git pull` seguido de `push` do mesmo manifesto.

## 6. Conferir no ar

O `raw.githubusercontent.com` guarda cópia por até uns 5 minutos; repita se vier o arquivo antigo ou 404.

```powershell
$no_ar = (Invoke-WebRequest "https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json" -UseBasicParsing).Content
$local = Get-Content "$out\manifest.json" -Raw
if ($no_ar.Trim() -eq $local.Trim()) { 'IGUAL: o canal esta com o manifesto desta versao' } else { 'DIFERENTE: esperar o cache e repetir' }
```

Depois, num celular com o app anterior e o canal ligado: **Instalação → Atualizações → Procurar atualização**
deve oferecer a versão nova; o aviso espontâneo aparece em até 1 hora.

## Reassinar a mesma versão (validade vencendo)

Publica de novo a versão que já está no canal, só com carimbo e validade novos. O APK tem de ser o **mesmo da
Release** (compilar de novo sai diferente byte a byte), e a ferramenta compara com `--canal`, não com
`--anterior`, que recusa `versionCode` igual. Precisa da chave de atualização, como numa publicação normal, e da
autorização do dono para o push. Cole um bloco de cada vez.

```powershell
$rel  = 'C:\Users\Gabriel\Documents\AdegaFlow-Release'
$base = Join-Path $env:SystemDrive 'adega-tmp'
if ($base -match '\s') { throw "Use uma pasta sem espaço no nome: $base" }
$re    = "$base\reassinar"
$canal = "$base\canal"
if (Test-Path $re) { Remove-Item -Recurse -Force $re }
if (Test-Path $canal) { Remove-Item -Recurse -Force $canal }
New-Item -ItemType Directory -Force $re | Out-Null
git clone --branch canal-atualizacao --single-branch https://github.com/BielWeed/adega-flow.git $canal
function Get-Carimbo($arq) {
  $b64 = (Get-Content $arq -Raw | ConvertFrom-Json).payload
  [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($b64)) | ConvertFrom-Json
}
$velho = $null
$velho = Get-Carimbo "$canal\manifest.json"
gh release download "v$($velho.versionName)" --repo BielWeed/adega-flow --pattern android-app-release.apk --dir $re
(Get-FileHash "$re\android-app-release.apk" -Algorithm SHA256).Hash -eq $velho.sha256
```

A última linha tem de responder `True` (o APK baixado é o que o canal amarra). Se não, pare. Depois, os metadados
e a assinatura:

```powershell
@{ applicationId = 'com.adegaflow.app'; elements = @(@{ outputFile = 'android-app-release.apk'; versionCode = $velho.versionCode; versionName = $velho.versionName }) } | ConvertTo-Json -Depth 3 | Set-Content -Encoding UTF8 "$re\output-metadata.json"
.\gradlew.bat --no-daemon :license-tool:run --args="atualizacao-manifesto --apk $($re -replace '\\','/')/android-app-release.apk --metadata $($re -replace '\\','/')/output-metadata.json --url $($velho.downloadUrl) --dias 120 --canal $($canal -replace '\\','/')/manifest.json --saida $($re -replace '\\','/')/manifest.json --pasta $($rel -replace '\\','/')"
```

E, na hora, a conferência e o push (o bloco inteiro de uma vez):

```powershell
git -C $canal pull --ff-only
$velho = $null
$novo  = $null
$velho = Get-Carimbo "$canal\manifest.json"
$novo  = Get-Carimbo "$re\manifest.json"
"canal: versionCode $($velho.versionCode) issuedAt $($velho.issuedAt)"
"novo : versionCode $($novo.versionCode) issuedAt $($novo.issuedAt)"
if ($velho.issuedAt -and $novo.issuedAt -gt $velho.issuedAt -and $novo.versionCode -eq $velho.versionCode -and $novo.sha256 -eq $velho.sha256) {
  Copy-Item -Force "$re\manifest.json" "$canal\manifest.json"
  git -C $canal add manifest.json
  git -C $canal commit -m "Canal: reassina a versao $($novo.versionName)"
  git -C $canal push origin canal-atualizacao
} else {
  'PARE: nada foi enviado.'
}
```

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
de assinar. O passo R4 confere de novo, porque o canal pode ter mudado depois da assinatura.

```powershell
$retirada = '0.3.9'                               # versão com defeito, a tirar do canal
$ant   = '0.3.8'                                  # versão a voltar a oferecer (a que tem Release v$ant)
$rel   = 'C:\Users\Gabriel\Documents\AdegaFlow-Release'
# Caminho SEM espaço: o `--args` do R3 vai numa linha só e o Gradle a parte em cada espaço. `$env:TEMP` costuma ficar dentro da
# pasta do usuário, que pode ter espaço no nome ("C:\Users\Maria Souza\..."), e aí o caminho do APK vira dois argumentos.
$base  = Join-Path $env:SystemDrive 'adega-tmp'
if ($base -match '\s') { throw "Use uma pasta sem espaço no nome: $base" }
$ret   = "$base\retirada"                          # pasta vazia só para isto
if (Test-Path $ret) { Remove-Item -Recurse -Force $ret }
New-Item -ItemType Directory -Force $ret | Out-Null
$canal = "$base\canal"
if (Test-Path $canal) { Remove-Item -Recurse -Force $canal }
git clone --branch canal-atualizacao --single-branch https://github.com/BielWeed/adega-flow.git $canal
```

**R0. Apagar a Release da versão retirada, ANTES de tudo.** O app guarda por até 1 hora a versão que leu no
canal e, ao toque em "Atualizar agora", baixa o APK direto, sem consultar o canal de novo. Com a Release apagada,
esse download dá 404, o app limpa a oferta e volta a consultar o canal:

```powershell
gh release delete "v$retirada" --repo BielWeed/adega-flow --cleanup-tag --yes
```

**R1. Baixar o APK da versão anterior** (o arquivo que os aparelhos baixariam; o manifesto amarra o SHA-256 dele,
então não serve recompilar: o APK sairia diferente byte a byte):

```powershell
gh release download "v$ant" --repo BielWeed/adega-flow --pattern android-app-release.apk --dir $ret
& "$env:ANDROID_HOME\build-tools\34.0.0\aapt2.exe" dump badging "$ret\android-app-release.apk" | Select-String '^package:'
```

Tem de aparecer `name='com.adegaflow.app'` e o `versionCode`/`versionName` da versão anterior. Anote os dois.

**R2. Metadados.** A ferramenta lê `output-metadata.json` ao lado do APK. O do build antigo não fica guardado
(a partir da próxima publicação, copie-o junto do APK no passo 1: `Copy-Item android-app\build\outputs\apk\release\output-metadata.json $out`).
Sem ele, escreva o mínimo com os valores do `aapt2` acima (troque `20` e `0.3.8` pelos seus):

```powershell
@'
{"applicationId":"com.adegaflow.app","elements":[{"outputFile":"android-app-release.apk","versionCode":20,"versionName":"0.3.8"}]}
'@ | Set-Content -Encoding UTF8 "$ret\output-metadata.json"
```

**R3. Gerar e assinar, na hora de publicar** (o passo 3, mas com o APK e os metadados de `$ret` e **`--canal`** no
lugar de `--anterior`):

```powershell
.\gradlew.bat --no-daemon :license-tool:run --args="atualizacao-manifesto --apk $($ret -replace '\\','/')/android-app-release.apk --metadata $($ret -replace '\\','/')/output-metadata.json --url https://github.com/BielWeed/adega-flow/releases/download/v$ant/android-app-release.apk --dias 120 --canal $($canal -replace '\\','/')/manifest.json --saida $($ret -replace '\\','/')/manifest.json --pasta $($rel -replace '\\','/')"
```

Saída esperada: `Manifesto gerado e auto-conferido com sucesso`, com a versão anterior.

**R4. Conferir o carimbo antes de subir.** O manifesto novo tem de ter `issuedAt` MAIOR que o do que está no canal
(o da versão retirada); se não for, o aviso não sai da bandeja:

```powershell
git -C $canal pull --ff-only
function Get-Carimbo($arq) {
  $b64 = (Get-Content $arq -Raw | ConvertFrom-Json).payload
  [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($b64)) | ConvertFrom-Json
}
$velho = $null
$novo  = $null
$velho = Get-Carimbo "$canal\manifest.json"
$novo  = Get-Carimbo "$ret\manifest.json"
"canal: versionCode $($velho.versionCode) issuedAt $($velho.issuedAt)"
"novo : versionCode $($novo.versionCode) issuedAt $($novo.issuedAt)"
if ($novo.issuedAt -gt $velho.issuedAt -and $novo.versionCode -lt $velho.versionCode) { 'OK: carimbo novo e versao anterior' } else { 'PARE: nao suba este manifesto' }
```

**R5. Subir e conferir**, logo em seguida e só com o `OK` do R4 (como o passo 5b e o passo 6, com o manifesto de
`$ret`). Se o push for recusado, o canal mudou: recomece a retirada, sem `--force`.

```powershell
Copy-Item -Force "$ret\manifest.json" "$canal\manifest.json"
git -C $canal add manifest.json
git -C $canal commit -m "Canal: retirada da versao posterior a $ant"
git -C $canal push origin canal-atualizacao
```

Depois do cache de uns 5 minutos do `raw.githubusercontent.com`, o conteúdo do canal tem de ser igual ao de `$ret\manifest.json`
(passo 6). Aparelho que já tinha o aviso da versão retirada gravado por uma versão do app **anterior à 0.3.9** (sem carimbo
guardado) não tira o aviso por retirada: ele sai quando o aparelho instalar uma versão igual ou maior que a avisada ou quando
sair uma versão maior ainda.

## Se a chave se perder

`chave-atualizacao.pk8` perdida: os aparelhos já instalados não aceitam manifestos de outra chave; só
reinstalação manual de um APK novo (compilado com a chave pública nova) recupera o canal.
`release.keystore` perdida: o Android recusa atualizar por cima, só desinstalando antes (perde os dados locais).
Por isso a cópia em pen drive da pasta `AdegaFlow-Release` inteira é parte da publicação, não opcional.
