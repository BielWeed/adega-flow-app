param(
  [Parameter(Mandatory=$true)][string]$HtmlPath,
  [Parameter(Mandatory=$true)][string]$JsonPath,
  [int]$TimeoutMin = 15
)
# R13 — servidor mínimo do painel de decisão (HttpListener, só loopback).
# GET /        -> serve o HTML do painel
# GET /decidir -> grava a decisão em JSON e encerra
$listener = [System.Net.HttpListener]::new()
$listener.Prefixes.Add("http://127.0.0.1:8777/")
$listener.Start()
$html = [System.IO.File]::ReadAllText($HtmlPath)
$utf8 = New-Object System.Text.UTF8Encoding($false)
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$done = $false
while (-not $done -and $sw.Elapsed.TotalMinutes -lt $TimeoutMin) {
  $ctx = $listener.GetContext()
  $path = $ctx.Request.Url.AbsolutePath
  $resp = $ctx.Response
  if ($path -eq "/decidir") {
    $op = [System.Uri]::UnescapeDataString($ctx.Request.QueryString["op"])
    $seguro = ($op -replace '\\', '\\\\') -replace '"', '\"'
    $json = '{"decisao": "' + $seguro + '", "hora": "' + (Get-Date -Format "yyyy-MM-dd HH:mm:ss") + '"}'
    [System.IO.File]::WriteAllText($JsonPath, $json, $utf8)
    $msg = $utf8.GetBytes("<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#7dd487;text-align:center;padding-top:20vh'><h1>Decisao registrada!</h1><p>Pode fechar esta aba.</p></body></html>")
    $resp.ContentType = "text/html; charset=utf-8"
    $resp.OutputStream.Write($msg, 0, $msg.Length)
    $resp.OutputStream.Close()
    $done = $true
  } else {
    $bytes = $utf8.GetBytes($html)
    $resp.ContentType = "text/html; charset=utf-8"
    $resp.ContentLength64 = $bytes.Length
    $resp.OutputStream.Write($bytes, 0, $bytes.Length)
    $resp.OutputStream.Close()
  }
}
$listener.Stop()
