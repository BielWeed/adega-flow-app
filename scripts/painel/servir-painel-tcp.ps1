param(
  [Parameter(Mandatory=$true)][string]$HtmlPath,
  [Parameter(Mandatory=$true)][string]$JsonPath,
  [Parameter(Mandatory=$true)][string]$EnvPath,
  [int]$TimeoutMin = 15,
  [int]$Port = 8777
)
# R13/R15 — painel de decisão + recepção de chave service_role.
# TcpListener cru em 0.0.0.0 (LAN): GET /serve o HTML; GET /decidir grava a decisão;
# POST /chave grava a chave SUPABASE_SERVICE_ROLE_KEY= no .env (com backup). Encerra sozinho.
$utf8 = New-Object System.Text.UTF8Encoding($false)
$html = [System.IO.File]::ReadAllText($HtmlPath)
$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Any, $Port)
$listener.Start()
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$done = $false
function Send-Body($sock, [string]$corpo) {
  $cab = "HTTP/1.1 200 OK`r`nContent-Type: text/html; charset=utf-8`r`nContent-Length: " + $utf8.GetByteCount($corpo) + "`r`nConnection: close`r`n`r`n"
  $b = $utf8.GetBytes($cab + $corpo)
  try { $s = $sock.GetStream(); $s.Write($b, 0, $b.Length); $s.Flush(); $s.Close() } catch {}
  try { $sock.Close() } catch {}
}
function Grava-Chave([string]$chave) {
  $linhas = @()
  if ([System.IO.File]::Exists($EnvPath)) {
    $linhas = [System.IO.File]::ReadAllLines($EnvPath)
    Copy-Item $EnvPath ($EnvPath + ".bak") -Force
  }
  $achou = $false
  for ($i = 0; $i -lt $linhas.Count; $i++) {
    if ($linhas[$i] -like "SUPABASE_SERVICE_ROLE_KEY=*") { $linhas[$i] = "SUPABASE_SERVICE_ROLE_KEY=$chave"; $achou = $true }
  }
  if (-not $achou) { $linhas += "SUPABASE_SERVICE_ROLE_KEY=$chave" }
  [System.IO.File]::WriteAllLines($EnvPath, $linhas, $utf8)
}
while (-not $done -and $sw.Elapsed.TotalMinutes -lt $TimeoutMin) {
  $client = $listener.AcceptTcpClient()
  try {
    $stream = $client.GetStream()
    $buf = New-Object byte[] 16384
    $n = $stream.Read($buf, 0, $buf.Length)
    $req = $utf8.GetString($buf, 0, $n)
    if ($req -match "^(\w+) (\S+)") { $metodo = $Matches[1]; $alvo = $Matches[2] } else { $metodo = "GET"; $alvo = "/" }
    $corpo = $null
    if ($metodo -eq "POST" -and $alvo -like "/chave*") {
      $idx = $req.IndexOf("`r`n`r`n")
      $chave = if ($idx -ge 0) { $req.Substring($idx + 4).Trim() } else { "" }
      if ($chave.Length -ge 20 -and $chave -notmatch '\s') {
        Grava-Chave $chave
        $json = '{"decisao": "service_role recebida e gravada no .env", "hora": "' + (Get-Date -Format "yyyy-MM-dd HH:mm:ss") + '"}'
        [System.IO.File]::WriteAllText($JsonPath, $json, $utf8)
        $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#7dd487;text-align:center;padding-top:20vh'><h1>Chave recebida!</h1><p>O agente ja tem controle do Supabase. Pode fechar esta pagina.</p></body></html>"
        $done = $true
      } else {
        $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>Chave invalida</h1><p>Cole a chave completa (sem espacos) e envie de novo.</p></body></html>"
      }
    } elseif ($alvo -like "/decidir*") {
      $op = ""
      if ($alvo -match "[?]op=([^ ]+)") { $op = [System.Uri]::UnescapeDataString($Matches[1]) }
      $seguro = ($op -replace '\\', '\\\\') -replace '"', '\"'
      $json = '{"decisao": "' + $seguro + '", "hora": "' + (Get-Date -Format "yyyy-MM-dd HH:mm:ss") + '"}'
      [System.IO.File]::WriteAllText($JsonPath, $json, $utf8)
      $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#7dd487;text-align:center;padding-top:20vh'><h1>Decisao registrada!</h1><p>Pode fechar esta pagina.</p></body></html>"
      $done = $true
    } else {
      $corpo = $html
    }
    Send-Body $client $corpo
  } catch {
    try { $client.Close() } catch {}
  }
}
$listener.Stop()
