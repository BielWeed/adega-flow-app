# FAQ e solução de problemas

**Estado atual:** versão de desenvolvimento. Agenda manual, simulador e restauração são locais; WhatsApp real está limitado ao SPIKE de resposta de teste. A aba Conta implementa autenticação, licença e checkout com testes contratuais. Configuração, validação externa, reconciliação comercial e licença no motor real ainda precisam ser concluídas.

## O app lê todas as notificações?

O Android concede acesso amplo ao serviço, mas o Barber Flow deve filtrar somente pacotes configurados do WhatsApp Business e processar o mínimo necessário. A permissão pode ser revogada a qualquer momento.

## Ele inicia mensagens ou campanhas?

Não. O MVP responde a conversas recebidas e não oferece disparo em massa.

## Funciona sem internet?

Agenda e motor são locais. Envio pelo WhatsApp e validações comerciais periódicas dependem dos respectivos serviços. A tolerância offline da licença deve estar claramente configurada.

## Por que não respondeu?

Confira pausa, atendimento humano, acesso às notificações, bateria, licença e tela de diagnóstico. Algumas notificações não oferecem ação de resposta; siga o runbook e não habilite permissões alternativas sem documentação.

## O que acontece ao vencer a licença?

O controlador Android deixa de autorizar a licença vencida, preservando agenda e exportação. Essa autorização ainda precisa ser aplicada ao motor de mensagens reais; o SPIKE técnico é separado e não representa operação comercial.

## Posso trocar de aparelho?

O fluxo de troca da licença/dispositivo ainda está pendente. A exportação JSON e a restauração local de catálogo/agenda já têm testes automatizados; aceitam até 5 MiB e 10 mil registros. Conversas e respostas antigas não são reativadas. A transferência entre aparelhos físicos ainda precisa ser validada, e esse arquivo não transfere conta nem licença.

## Onde ficam meus dados?

Agenda, catálogo e conversas ficam no aparelho. Em um build configurado, a aba Conta usa o backend para autenticação, estabelecimento, dispositivo, licença e checkout. O APK sem configuração não faz essas chamadas. Consulte `ACCOUNT_SETUP.md` para limites e validações pendentes.
