# FAQ e solução de problemas

**Estado atual:** versão de desenvolvimento. Agenda manual, simulador local e restauração de catálogo/agenda estão implementados; WhatsApp real está limitado ao SPIKE de resposta de teste. Conta/licença/checkout ainda não estão conectados ao aplicativo.

## O app lê todas as notificações?

O Android concede acesso amplo ao serviço, mas o Barber Flow deve filtrar somente pacotes configurados do WhatsApp Business e processar o mínimo necessário. A permissão pode ser revogada a qualquer momento.

## Ele inicia mensagens ou campanhas?

Não. O MVP responde a conversas recebidas e não oferece disparo em massa.

## Funciona sem internet?

Agenda e motor são locais. Envio pelo WhatsApp e validações comerciais periódicas dependem dos respectivos serviços. A tolerância offline da licença deve estar claramente configurada.

## Por que não respondeu?

Confira pausa, atendimento humano, acesso às notificações, bateria, licença e tela de diagnóstico. Algumas notificações não oferecem ação de resposta; siga o runbook e não habilite permissões alternativas sem documentação.

## O que acontece ao vencer a licença?

Esse é o comportamento exigido do produto comercial: pausar automação e manter dados/exportação. A fiscalização de licença ainda não está integrada ao Android; portanto não está validada nesta versão.

## Posso trocar de aparelho?

O fluxo de troca da licença/dispositivo ainda está pendente. A exportação JSON e a restauração local de catálogo/agenda já têm testes automatizados; aceitam até 5 MiB e 10 mil registros. Conversas e respostas antigas não são reativadas. A transferência entre aparelhos físicos ainda precisa ser validada, e esse arquivo não transfere conta nem licença.

## Onde ficam meus dados?

Os dados operacionais desta versão ficam no aparelho. O backend de conta, licença e pagamento está em desenvolvimento e ainda não está conectado ao aplicativo.
