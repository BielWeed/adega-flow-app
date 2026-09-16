# FAQ e solução de problemas

**Estado atual:** versão de desenvolvimento. Agenda manual e simulador local estão implementados; WhatsApp real está limitado ao SPIKE de resposta de teste. Conta/licença/checkout no aplicativo e restauração ainda não estão disponíveis.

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

O fluxo comercial de troca e a restauração ainda estão pendentes. Atualmente é possível exportar os dados em JSON, mas isso não constitui uma transferência restaurável validada.

## Onde ficam meus dados?

Dados operacionais permanecem localmente no MVP. Conta, licença e pagamento usam o backend conforme o aviso de privacidade.
