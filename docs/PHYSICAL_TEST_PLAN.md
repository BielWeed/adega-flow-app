# Plano de teste físico — SPIKE-001

**Estado:** `PENDING_PHYSICAL_VALIDATION`. Nenhum aparelho ou comportamento real do WhatsApp Business foi validado apenas pela criação deste roteiro.

## Pré-requisitos

Use aparelho de teste, conta/conversa sem dados reais, WhatsApp Business suportado e APK debug do build atual. Registre modelo, Android, fabricante, versão do WhatsApp Business, versão/hash do APK, data e testador. Conceda acesso a notificações somente pela tela oficial do Android.

## Procedimento base

1. Instale o APK, abra Painel e confirme teste pausado.
2. Conceda acesso às notificações; confirme estado na UI.
3. Leia e marque o consentimento da resposta de teste; ative o teste. O pacote permitido é `com.whatsapp.w4b`.
4. Envie o texto exato `teste barber flow` em conversa individual de outro aparelho. Esta ação deve ser feita pelo testador autorizado, não pelo agente de desenvolvimento.
5. Confirme no máximo uma resposta determinística. Este SPIKE não cria agendamentos. O diagnóstico não deve incluir nome, telefone ou mensagem.
6. Repita a mesma notificação/atualização e confirme deduplicação.
7. Pause; envie mensagem; confirme ausência de resposta e preservação do diagnóstico seguro.

## Matriz obrigatória

Executar e registrar: tela ligada; tela apagada; app em segundo plano; encerramento do processo; reinício do aparelho; otimização de bateria ativa e desativada; conversa única; múltiplas conversas; notificação agrupada; mensagens rápidas e repetidas; payload incompleto; notificação atualizada; ausência de ação de resposta; resposta manual concorrente do atendente; `PendingIntent` cancelado quando reproduzível.

## Critérios de aprovação

- Somente pacotes autorizados são processados.
- Nenhum loop, duplicação ou resposta após pausa/transferência humana.
- Recuperação preserva deduplicação do SPIKE. Persistência de conversa/outbox operacional ainda precisa ser implementada e validada separadamente.
- Falhas são visíveis e redigidas; conteúdo/telefone completo não aparece em logs.
- Nenhuma Accessibility é solicitada.

Notificações ambíguas, grupos e resumos são ignorados. O parser exige MessagingStyle com remetente e timestamp da mensagem. Intervalo mínimo: 60 segundos por conversa; mensagens com mais de cinco minutos não disparam o teste. Três falhas de envio pausam o teste.

A tentativa é persistida antes do RemoteInput. Isso evita repetição, mas uma queda entre gravar e enviar pode perder a resposta. `Sent` indica aceite do PendingIntent, não entrega confirmada pelo WhatsApp.

## Registro

Para cada cenário: `PASS/FAIL/BLOCKED`, horário, passos, captura/log redigido e issue. Uma falha de loop, envio a conversa errada ou vazamento é crítica e impede o Portão B.
