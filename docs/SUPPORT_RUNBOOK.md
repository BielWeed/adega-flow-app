# Runbook de suporte

## Triagem segura

Solicite versão do app/Android/WhatsApp Business, fabricante, horário aproximado e exportação diagnóstica redigida. Nunca peça senha, token, conteúdo integral, backup não criptografado ou chave privada.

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
