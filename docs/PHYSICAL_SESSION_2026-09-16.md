# Sessão física de 16/09/2026 — correção do envio RemoteInput

Estado: `PENDING_PHYSICAL_VALIDATION` para a mensageria corrigida. Este registro
complementa o relatório anterior; não aprova a matriz física nem o release comercial.

## Evidência e resultado observado

- Aparelho POCO X6 Pro 5G, Android 16, conectado e autorizado via ADB.
- Instalação anterior por `adb install -r` concluída; acesso às notificações
  concedido pelo usuário e listener vinculado, verificados no aparelho.
- Usuário relatou sucesso nos testes locais de criação, conflito de horário,
  reagendamento, cancelamento, confirmação pelo simulador, consulta e transferência
  humana/retomada. São resultados `PASS_USER_REPORTED`, sem captura independente
  de cada tela e sem implicar validação do WhatsApp.
- Teste técnico real: usuário informou que a resposta não chegou. Buffer de crash
  mostrou duas ocorrências de `NullPointerException` em `PendingIntent.send`,
  chamadas por `NotificationParser.reply` e `TestReplyProcessor`.
- O método nulo era `Context.getContentResolver()`: o código passava contexto nulo
  com um Intent contendo RemoteInput. Não foram coletados conteúdos de conversas,
  telefones, tokens ou identificadores pessoais para este diagnóstico.

## Correção e regressão

O serviço fornece contexto da aplicação aos adapters técnico e operacional.
O helper exige Context e o transmite ao PendingIntent. Falhas RuntimeException
viram `Failed` com mensagem fixa, sem revelar a exceção ou permitir retry de
resultado incerto; cancelamento continua propagado. As claims anteriores ao envio
permanecem persistidas. Não há instrumentação de teste no código de produção.

O shadow de teste exige Context no limite Android. Antes da correção,
`ReplyContextTest` compilou e executou dois testes, ambos falhando por contexto
nulo. A regressão também verifica payload RemoteInput, contexto nos dois adapters,
falha redigida, claim sem replay e propagação de cancelamento.

Validação executada após a correção:

- `gradlew.bat --no-daemon --max-workers=1 :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug`:
  sucesso em 1m40s; 236 testes, zero falhas/erros/skips; lint zero erros e 11 avisos.
- `bash scripts/check.sh`: testes Android passaram, mas o comando terminou com
  código 1 porque Supabase local não estava disponível em 127.0.0.1:54322.
  Não equivale a aprovação da suíte completa de backend.
- APK debug verificado com apksigner (assinatura v2); instalação por cima da
  versão anterior retornou `Success`. Nenhuma desinstalação ou limpeza de dados.
- Revisão independente do diff/testes sem bloqueantes, condicionada a reteste físico.

Artefato desta correção: `outputs/BarberFlow-notification-fix-debug.apk` no
diretório de entregas que contém este repositório. Os artefatos `latest` do
checkpoint anterior permanecem preservados; para este reteste usar o APK da correção.

## Reteste necessário

Instalar o APK corrigido com `adb install -r`, sem desinstalar nem limpar dados.
Com consentimento de teste mantido e bot ativo, enviar de outro telefone uma nova
mensagem `teste barber flow` ao WhatsApp Business. Respeitar o intervalo de 60
segundos por conversa. Conferir recebimento real da resposta e ausência de novo
crash. Aceite do PendingIntent sozinho não comprova entrega.

Mensagens já reivindicadas não devem ser reenviadas após atualização. A matriz de
`PHYSICAL_TEST_PLAN.md` continua pendente. O último diagnóstico pode ser substituído
por notificações posteriores; por isso o buffer de crash foi necessário nesta sessão.

## Reteste posterior e diagnóstico da recepção

Após atualizar, o listener ficou desconectado apesar da permissão concedida. O
usuário desativou/reativou o acesso pelas configurações; serviço vinculado e live
foram então verificados. Não houve novos crashes no buffer consultado. Mesmo assim,
o usuário relatou ausência da resposta. Permaneciam apenas as duas claims anteriores
à correção: não há evidência de nova tentativa de envio.

As imagens fornecidas pelo usuário e a inspeção restrita da notificação confirmam
o comando correto no WhatsApp Business, com ação Responder. Uma chamada simultânea
pertencia ao WhatsApp comum, que o adapter ignora. O array Android continha sete
mensagens, incluindo o comando exato; isso não comprova que o callback recebeu o
mesmo payload ou que a extração AndroidX leu todos os elementos.

O painel técnico agora mantém observação separada do resultado do processador:
horário de recebimento, leitura aceita/recusada, quantidades Android/compat,
reconhecimento booleano do comando e guardas de identidade. Não persiste texto,
contato, chave de conversa ou conteúdo da exceção. Resumos e outros pacotes não
substituem a observação individual. Essa mudança melhora o diagnóstico; não é
declarada correção da causa ainda desconhecida nem prova de entrega.

Validação deste incremento: 239 testes Android sem falhas; lint zero erros e 11
avisos; teste/lint/assemble concluídos em 1m48s. Regressões reproduziram ausência
de observação e divergência na normalização do remetente antes das correções.
`scripts/check.sh` continua bloqueado no Supabase local (54322), após testes Android
verdes. APK `BarberFlow-notification-diagnostics-debug.apk` verificado com apksigner
e instalado com `install -r` (`Success`). A atividade abriu; o serviço não apareceu
vinculado imediatamente após a atualização. Reativação pelo usuário e tentativa
medida permanecem pendentes.
