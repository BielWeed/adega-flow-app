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
  Versão atual desta linha: `0.2.3` / `versionCode 5` (no canal desde 18/12/2026: 0.2.0 / 2).
- CI verde no commit, revisão aprovada, `scripts/check.sh` com `EXIT 0`.
- Variável de versão usada nos comandos (troque a cada versão):

```powershell
$v   = '0.2.3'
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

```powershell
.\gradlew.bat --no-daemon :license-tool:run --args="atualizacao-manifesto --apk $($PWD.Path -replace '\\','/')/android-app/build/outputs/apk/release/android-app-release.apk --metadata $($PWD.Path -replace '\\','/')/android-app/build/outputs/apk/release/output-metadata.json --url https://github.com/BielWeed/adega-flow/releases/download/v$v/android-app-release.apk --dias 120 --saida $($out -replace '\\','/')/manifest.json --pasta $($rel -replace '\\','/')"
```

- Os caminhos precisam ser **absolutos** (o Gradle roda a ferramenta de dentro de `license-tool`).
- Da segunda versão em diante, acrescente `--anterior <caminho do manifest.json que está no canal>` (passo 5
  mostra como pegá-lo): a ferramenta recusa publicar `versionCode` menor ou igual ao já publicado.
- A ferramenta lê `chave-atualizacao.pk8` sozinha, nunca imprime a chave e **reabre o arquivo gravado**
  conferindo assinatura e validade com a mesma regra do app. Saída esperada: `Manifesto gerado e
  auto-conferido com sucesso`, com a versão `0.2.3 (5)` e o SHA-256 do APK.
- Validade: 120 dias. Passando disso o app deixa de enxergar a versão: republicar antes (novo manifesto, mesma
  versão ou nova).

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
`v$v/android-app-release.apk`) e `sha256` = hash do passo 2.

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

```powershell
$canal = "$env:TEMP\adega-canal"
if (Test-Path $canal) { Remove-Item -Recurse -Force $canal }
git clone --branch canal-atualizacao --single-branch https://github.com/BielWeed/adega-flow.git $canal
Copy-Item -Force "$out\manifest.json" "$canal\manifest.json"
git -C $canal add manifest.json
git -C $canal commit -m "Canal: versao $v"
git -C $canal push origin canal-atualizacao
```

(Para a segunda versão em diante, o `--anterior` do passo 3 é `$canal\manifest.json` clonado **antes** de gerar o
novo; clone primeiro, gere depois, copie por cima.)

## 6. Conferir no ar

O `raw.githubusercontent.com` guarda cópia por até uns 5 minutos; repita se vier o arquivo antigo ou 404.

```powershell
$no_ar = (Invoke-WebRequest "https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json" -UseBasicParsing).Content
$local = Get-Content "$out\manifest.json" -Raw
if ($no_ar.Trim() -eq $local.Trim()) { 'IGUAL: o canal esta com o manifesto desta versao' } else { 'DIFERENTE: esperar o cache e repetir' }
```

Depois, num celular com o app anterior e o canal ligado: **Instalação → Atualizações → Procurar atualização**
deve oferecer a versão nova; o aviso espontâneo aparece em até 1 hora.

## Como desfazer

- Tirar a versão do ar para quem ainda não atualizou: no clone do canal, `git revert HEAD` e `git push`
  (volta ao manifesto anterior; sem manifesto anterior o canal fica sem versão para oferecer).
- Apagar o APK: `gh release delete "v$v" --repo BielWeed/adega-flow --cleanup-tag --yes`.
- Quem **já** instalou a versão nova continua com ela: o Android não aceita instalar por cima uma versão com
  `versionCode` menor. A correção é sempre publicar uma versão com `versionCode` maior.

## Se a chave se perder

`chave-atualizacao.pk8` perdida: os aparelhos já instalados não aceitam manifestos de outra chave; só
reinstalação manual de um APK novo (compilado com a chave pública nova) recupera o canal.
`release.keystore` perdida: o Android recusa atualizar por cima, só desinstalando antes (perde os dados locais).
Por isso a cópia em pen drive da pasta `AdegaFlow-Release` inteira é parte da publicação, não opcional.
