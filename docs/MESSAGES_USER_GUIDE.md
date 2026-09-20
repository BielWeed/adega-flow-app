# Menus e mensagens do atendimento

Este guia descreve o incremento em validação. Consulte o relatório da entrega para saber quais testes já foram executados.

## Conversa pelo WhatsApp

Envie `menu` para começar. O menu oferece 1 para agendar, 2 para consultar/alterar e 3 para falar com atendente. Serviços, profissionais e reservas são apresentados por números; não é necessário copiar identificadores internos. Datas usam DD/MM ou DD/MM/AAAA e horários usam HH:mm.

Para alterar uma reserva: consulte agendamentos, escolha seu número e siga a opção Reagendar ou Cancelar. A mudança só é realizada após a confirmação solicitada. `voltar` retorna uma etapa; `menu` abandona a seleção atual. O atendimento humano continua exigindo retomada explícita pelo operador.

Os números pertencem à lista apresentada. Se um item mudar, o bot pode solicitar uma nova escolha. Sempre responda ao menu mais recente: um número isolado não identifica de qual mensagem antiga você está falando.

## Personalizar o texto no aplicativo

Na aba **Configurações**, abra **Mensagens do atendimento** e escolha a mensagem que deseja editar. Toque no texto para posicionar o cursor. Para incluir uma informação automática, toque em uma etiqueta, como **Nome do cliente**, ou segure e arraste a etiqueta até a posição desejada no campo.

Cada etiqueta é uma unidade. Apagá-la remove o campo inteiro; não é preciso escrever comandos entre chaves. As etiquetas disponíveis variam conforme a etapa, para não oferecer informações que ainda não foram escolhidas.

Confira a prévia com dados fictícios e toque em **Salvar mensagem**. As próximas respostas passam a usar o texto salvo neste aparelho. Respostas já preparadas na outbox preservam seu conteúdo original; a edição não envia mensagens sozinha e não ativa o bot.

As listas numeradas de opções e os dados da reserva são acrescentados pelo sistema. As perguntas dos menus, as instruções de resposta, os resumos de resultado, as opções de confirmação e os avisos de horário também podem ser personalizados no mesmo painel. A prévia mostra o trecho personalizado, não uma simulação completa da agenda.

**Restaurar esta mensagem** pede confirmação e altera somente o modelo escolhido. Ao trocar de mensagem com alterações não salvas, o editor também pede confirmação. Textos personalizados anteriormente são preservados; padrões antigos intactos podem receber a redação nova.

## Dados e restauração

Os modelos ficam no banco local e entram na exportação explícita de dados. Como na política anterior, restaurar catálogo e agenda limpa conversas, escolhas, modelos e consentimentos de automação, retomando os padrões. O diálogo de restauração informa esse comportamento. A atualização normal do APK preserva os dados existentes.

## Roteiro de conferência no aparelho

1. Personalize as boas-vindas inserindo Nome do cliente por toque; salve e envie `menu` da conversa de teste.
2. Edite a confirmação inserindo Data/Horário por arraste; confirme a posição na prévia. Apague uma etiqueta e verifique remoção integral.
3. Percorra uma reserva somente com números nas listas; confirme data/horário e confira a Agenda.
4. Consulte a reserva, reagende e cancele pelo fluxo numerado, conferindo cada resultado na Agenda.
5. Teste `voltar`, entrada inválida e transferência humana. Confirme que a pausa continua impedindo respostas.
6. Restaure um único texto ao padrão e verifique que os outros textos continuam personalizados.

Não use reservas reais para esse roteiro. O teste físico deste incremento precisa de registro próprio; os testes anteriores não o substituem.
