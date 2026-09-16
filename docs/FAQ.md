# FAQ e solução de problemas

**Estado atual:** versão de desenvolvimento. Agenda, simulador, restauração, configuração e métricas são locais. Integração operacional de WhatsApp, conta, licença, checkout e troca de aparelho têm implementação e testes locais; ainda faltam validações físicas e dos serviços externos. O teste técnico de resposta permanece separado.

## O app lê todas as notificações?

O Android concede acesso amplo ao serviço, mas o Barber Flow deve filtrar somente pacotes configurados do WhatsApp Business e processar o mínimo necessário. A permissão pode ser revogada a qualquer momento.

## Ele inicia mensagens ou campanhas?

Não. O MVP responde a conversas recebidas e não oferece disparo em massa.

## Funciona sem internet?

Agenda e motor são locais. Envio pelo WhatsApp e validações comerciais periódicas dependem dos respectivos serviços. A tolerância offline da licença deve estar claramente configurada.

## Por que não respondeu?

Confira pausa, atendimento humano, acesso às notificações, bateria, licença e tela de diagnóstico. Algumas notificações não oferecem ação de resposta; siga o runbook e não habilite permissões alternativas sem documentação.

## O que acontece ao vencer a licença?

O controlador Android bloqueia a autorização operacional vencida, preservando agenda e exportação. O processador verifica a autorização antes de alterar o estado e novamente antes do envio. O teste técnico é separado e não representa operação comercial.

## Posso trocar de aparelho?

A aba Conta lista estabelecimentos do proprietário autenticado e permite confirmar a transferência. Ela preserva o período da licença, sem reiniciar trial. O aparelho antigo pode conservar autorização offline até expirar seu cache ou consultar o servidor. Backup transfere catálogo/agenda separadamente e não transfere conta/licença; conversas antigas não são reativadas. Limites de restauração: 5 MiB e 10 mil registros. O fluxo tem testes locais; aparelhos e backend reais ainda precisam de validação.

## Onde ficam meus dados?

Agenda, catálogo e conversas ficam no aparelho. Em um build configurado, a aba Conta usa o backend para autenticação, estabelecimento, dispositivo, licença e checkout. O APK sem configuração não faz essas chamadas. Consulte `ACCOUNT_SETUP.md` para limites e validações pendentes.
