# Assina e envia o manifesto do canal de atualizacao. Passo a passo: docs/PUBLICAR-VERSAO.md.
#
#   -Passo assinar  baixa o canal, apaga o manifesto antigo e assina o novo. NAO envia nada.
#   -Passo enviar   confere o manifesto novo contra o canal de agora e so entao faz o push.
#
#   -Modo publicar  APK e output-metadata.json em <Pasta>
#   -Modo retirar   APK e output-metadata.json em <Pasta>\retirada
#   -Modo reassinar baixa o APK da Release v<Versao> para <Pasta>\reassinar
#
#   -Versao e' a versao que fica no canal. -Pasta e' a pasta de trabalho, sem espaco no caminho.
#
# Sem acento de proposito: o Windows PowerShell 5.1 le .ps1 sem BOM como ANSI.
param(
  [Parameter(Mandatory = $true)][ValidateSet('assinar', 'enviar')][string]$Passo,
  [Parameter(Mandatory = $true)][ValidateSet('publicar', 'retirar', 'reassinar')][string]$Modo,
  [Parameter(Mandatory = $true)][ValidatePattern('^[0-9][0-9A-Za-z.+_-]*$')][string]$Versao,
  [Parameter(Mandatory = $true)][string]$Pasta,
  [ValidateNotNullOrEmpty()][string]$Cofre = "$env:USERPROFILE\Documents\AdegaFlow-Release",
  [ValidateNotNullOrEmpty()][string]$Repositorio = 'https://github.com/BielWeed/adega-flow.git'
)
$ErrorActionPreference = 'Stop'

function Parar([string]$motivo) {
  Write-Host "PARE: $motivo"
  exit 1
}

# Programa externo (git, gh, gradlew) que falha nao interrompe o script sozinho: confere o codigo de saida.
function Nativo([string]$falha, [scriptblock]$comando) {
  $ErrorActionPreference = 'Continue'
  & $comando
  if ($LASTEXITCODE -ne 0) { Parar "$falha (codigo $LASTEXITCODE)." }
}

# Todo campo que se compara tem de existir: no PowerShell, $null -eq $null e 5 -gt $null sao verdadeiros.
function Ler-Manifesto([string]$arquivo) {
  if (-not (Test-Path -LiteralPath $arquivo)) { Parar "nao achei o manifesto $arquivo. Nada foi enviado." }
  try {
    $b64 = (Get-Content -LiteralPath $arquivo -Raw | ConvertFrom-Json).payload
    $m = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($b64)) | ConvertFrom-Json
  } catch {
    Parar "nao consegui ler o manifesto $arquivo. Nada foi enviado."
  }
  foreach ($campo in 'versionCode', 'versionName', 'issuedAt', 'sha256', 'downloadUrl') {
    if (-not $m.$campo) { Parar "o manifesto $arquivo nao tem o campo $campo. Nada foi enviado." }
  }
  return $m
}

function Barra([string]$caminho) { return $caminho -replace '\\', '/' }

if ($Pasta -notmatch '^[A-Za-z]:[\\/]') { Parar "-Pasta precisa ser um caminho completo (C:\...). Nada foi feito." }
if ($Pasta -match '\s' -or $Cofre -match '\s') { Parar "-Pasta e -Cofre nao podem ter espaco no caminho. Nada foi feito." }

$raiz = Split-Path -Parent $PSScriptRoot
$Pasta = [IO.Path]::GetFullPath($Pasta)
$canal = Join-Path $Pasta 'canal'
$trabalho = switch ($Modo) {
  'publicar' { $Pasta }
  'retirar' { Join-Path $Pasta 'retirada' }
  'reassinar' { Join-Path $Pasta 'reassinar' }
}
$apk = Join-Path $trabalho 'android-app-release.apk'
$metadados = Join-Path $trabalho 'output-metadata.json'
$manifesto = Join-Path $trabalho 'manifest.json'
$noCanal = Join-Path $canal 'manifest.json'

if ($Passo -eq 'assinar') {
  # Primeiro de tudo: se algo falhar daqui em diante, nao sobra manifesto antigo para enviar.
  if (Test-Path -LiteralPath $manifesto) { Remove-Item -LiteralPath $manifesto -Force }
  if (Test-Path -LiteralPath $canal) { Remove-Item -LiteralPath $canal -Recurse -Force }
  New-Item -ItemType Directory -Force $Pasta | Out-Null
  Nativo 'nao consegui baixar o canal (git clone)' { git clone --quiet --branch canal-atualizacao --single-branch $Repositorio $canal }
  $velho = Ler-Manifesto $noCanal

  if ($Modo -eq 'reassinar') {
    if ($velho.versionName -ne $Versao) {
      Parar "o canal oferece a versao $($velho.versionName), nao a $Versao. Reassinar vale so para a que esta no ar."
    }
    if (Test-Path -LiteralPath $trabalho) { Remove-Item -LiteralPath $trabalho -Recurse -Force }
    New-Item -ItemType Directory -Force $trabalho | Out-Null
    Nativo 'nao consegui baixar o APK da Release (gh)' {
      gh release download "v$Versao" --repo BielWeed/adega-flow --pattern android-app-release.apk --dir $trabalho
    }
    if (-not (Test-Path -LiteralPath $apk)) { Parar "o APK da Release nao foi baixado." }
    if ((Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -ne $velho.sha256) {
      Parar "o APK da Release nao e' o que o canal oferece (SHA-256 diferente)."
    }
    @{ applicationId = 'com.adegaflow.app'; elements = @(@{ outputFile = 'android-app-release.apk'; versionCode = $velho.versionCode; versionName = $velho.versionName }) } |
      ConvertTo-Json -Depth 3 | Set-Content -Encoding ASCII $metadados
    $url = $velho.downloadUrl
  } else {
    if (-not (Test-Path -LiteralPath $apk) -or -not (Test-Path -LiteralPath $metadados)) {
      Parar "faltam android-app-release.apk e output-metadata.json em $trabalho."
    }
    $url = "https://github.com/BielWeed/adega-flow/releases/download/v$Versao/android-app-release.apk"
  }

  $referencia = if ($Modo -eq 'publicar') { '--anterior' } else { '--canal' }
  $linha = "atualizacao-manifesto --apk $(Barra $apk) --metadata $(Barra $metadados) --url $url --dias 120 " +
    "$referencia $(Barra $noCanal) --saida $(Barra $manifesto) --pasta $(Barra $Cofre)"
  Push-Location $raiz
  try {
    Nativo 'a ferramenta nao assinou (motivo acima)' { .\gradlew.bat --no-daemon :license-tool:run "--args=$linha" }
  } finally {
    Pop-Location
  }

  $novo = Ler-Manifesto $manifesto
  if ($novo.versionName -ne $Versao) {
    Remove-Item -LiteralPath $manifesto -Force
    Parar "o APK e' da versao $($novo.versionName), nao da $Versao. O manifesto assinado foi apagado."
  }
  Write-Host "Assinado, nada foi enviado: $manifesto"
  Write-Host "  versao $($novo.versionName) ($($novo.versionCode)), issuedAt $($novo.issuedAt)"
  Write-Host "Proximo: o mesmo comando com -Passo enviar."
  exit 0
}

if (-not (Test-Path -LiteralPath (Join-Path $canal '.git'))) { Parar "rode antes com -Passo assinar. Nada foi enviado." }
Nativo 'nao consegui atualizar o canal (git pull). Nada foi enviado. Assine de novo' { git -C $canal pull --ff-only --quiet }
$velho = Ler-Manifesto $noCanal
$novo = Ler-Manifesto $manifesto
Write-Host "canal: versao $($velho.versionName) ($($velho.versionCode)) issuedAt $($velho.issuedAt)"
Write-Host "novo : versao $($novo.versionName) ($($novo.versionCode)) issuedAt $($novo.issuedAt)"

if ($novo.versionName -ne $Versao) { Parar "o manifesto assinado e' da versao $($novo.versionName), nao da $Versao. Nada foi enviado." }
if (-not ($novo.issuedAt -gt $velho.issuedAt)) { Parar "o carimbo novo nao e' mais novo que o do canal. Nada foi enviado. Assine de novo." }
switch ($Modo) {
  'publicar' {
    if (-not ($novo.versionCode -gt $velho.versionCode)) { Parar "publicacao pede versionCode maior que o do canal. Nada foi enviado." }
    $mensagem = "Canal: versao $Versao"
  }
  'retirar' {
    if (-not ($novo.versionCode -lt $velho.versionCode)) { Parar "retirada pede versionCode menor que o do canal. Nada foi enviado." }
    $mensagem = "Canal: retirada da versao posterior a $Versao"
  }
  'reassinar' {
    if ($novo.versionCode -ne $velho.versionCode -or $novo.sha256 -ne $velho.sha256) {
      Parar "reassinar pede o mesmo versionCode e o mesmo APK do canal. Nada foi enviado."
    }
    $mensagem = "Canal: reassina a versao $Versao"
  }
}

Copy-Item -LiteralPath $manifesto -Destination $noCanal -Force
Nativo 'git add falhou. Nada foi enviado' { git -C $canal add manifest.json }
Nativo 'git commit falhou. Nada foi enviado' { git -C $canal commit --quiet -m $mensagem }
Nativo 'o push falhou. Confira o canal (passo 6) e, se ele nao mudou, assine de novo. Nunca use --force' {
  git -C $canal push --quiet origin canal-atualizacao
}
Write-Host "Enviado. Confira no ar (passo 6)."
