# Runbook de suporte

## Triagem segura

Solicite versão do app/Android/WhatsApp Business, fabricante, horário aproximado e exportação diagnóstica redigida. Nunca peça senha, token, conteúdo integral, backup não criptografado ou chave privada.

O operador pode abrir Saúde → Salvar diagnóstico sem dados pessoais. O arquivo contém somente estados e contagens; não contém a versão do WhatsApp nem nomes de fabricantes. Contagem SENT inclui o simulador e não comprova entrega de mensagens reais.

## Bot não recebe

Verifique botão global/conversa, acesso a notificações no sistema, pacote configurado, notificações habilitadas no WhatsApp Business e diagnóstico. Revogue/conceda novamente apenas com consentimento. Teste com uma conversa fictícia.

## Bot recebe, mas não responde

Verifique presença da ação `RemoteInput`, estado humano, licença/cache, rate limit, circuit breaker e outbox. Variação do WhatsApp/fabricante pode tornar o recurso indisponível; não habilite Accessibility como atalho.

## Duplicação ou loop

Pause imediatamente, preserve exportação diagnóstica redigida, registre versão/horário, e não reative até verificar deduplicação/chave de resposta própria. Trate envio à conversa errada como incidente crítico.

## Agenda/conflito

Pause automação, não edite SQLite manualmente, exporte backup e reproduza com horários/profissional sem dados pessoais. Reserva dupla confirmada é crítica.

## Licença/pagamento

Não conceda licença alterando banco local. Compare ID redigido, estado do dispositivo, expiração e evento no backend; execute reconciliação autorizada. Webhook repetido deve ser idempotente.

## Dados

Antes de restaurar, exporte o estado atual, confira versão/formato e valide em cópia. Exclusão é irreversível e requer confirmação. Escale suspeita de vazamento, preserve evidência mínima e evite ampliar a exposição.

## Ambiente de desenvolvimento: Docker Desktop não inicia

Na retomada local, o Docker Desktop apresentou `sailor-ingest.sock: The file cannot be accessed by the system` ao iniciar. Isso bloqueou o Docker; não é evidência de falha do APK. A causa do acesso ao socket não foi diagnosticada. Feche pelo botão **Quit**. Não use **Reset to factory defaults** para executar os testes deste projeto.

Os testes de migrations e RLS podem rodar em PostgreSQL temporário, sem iniciar Docker, com PostgreSQL 16 e ferramentas de download/descompactação disponíveis no WSL Ubuntu:

```powershell
# Na raiz do repositório, resolve o caminho Windows para WSL.
$repoWsl = (wsl.exe -d Ubuntu -- wslpath -a $PWD.Path).Trim()
wsl.exe -d Ubuntu -- bash "$repoWsl/supabase/tests/run-isolated-postgres.sh"
```

O script usa um diretório temporário próprio, socket privado e PostgreSQL sem TCP, aplica as migrations e executa pgTAP. Ao terminar, encerra somente o cluster que criou. Isso verifica o contrato de banco com um esquema Auth mínimo para testes; não substitui uma validação do Supabase completo, das Edge Functions hospedadas ou dos pagamentos sandbox. A saída fica em `supabase/tests/last-pgtap-result.txt`.
