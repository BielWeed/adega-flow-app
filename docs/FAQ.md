# FAQ e solução de problemas

**Estado atual:** versão de desenvolvimento. Agenda, simulador, restauração, configuração, métricas e ativação são locais: o produto é de venda única, sem servidor e sem conta. A integração operacional de WhatsApp exige a ativação do aparelho por código e tem implementação e testes locais; ainda faltam validações físicas. O teste técnico de resposta permanece separado.

## O app lê todas as notificações?

O Android concede acesso amplo ao serviço, mas o Barber Flow deve filtrar somente pacotes configurados do WhatsApp Business e processar o mínimo necessário. A permissão pode ser revogada a qualquer momento.

## Ele inicia mensagens ou campanhas?

Não. O MVP responde a conversas recebidas e não oferece disparo em massa.

## Funciona sem internet?

Agenda, motor e ativação são locais. A ativação é um código vitalício conferido no próprio aparelho, sem internet, sem conta e sem verificação periódica. Só o envio pelo WhatsApp e a consulta manual de atualização usam a rede.

## Por que não respondeu?

Confira pausa, atendimento humano, acesso às notificações, bateria, ativação (Instalação › Ativação) e a tela de diagnóstico (Instalação › Funcionamento). Algumas notificações não oferecem ação de resposta; siga o runbook e não habilite permissões alternativas sem documentação.

## O código de ativação vence?

Não. O código é vitalício e vale só no aparelho para o qual foi gerado. Sem ativação válida (código ausente, ilegível, de outro aparelho ou assinatura inválida), o robô do WhatsApp fica desligado e a agenda e a exportação continuam funcionando. O processador verifica a ativação antes de alterar o estado e novamente antes do envio. O teste técnico é separado e não representa operação comercial.

## Posso trocar de aparelho?

O código de ativação não passa de um aparelho para outro. No aparelho novo, abra Instalação › Ativação, copie o código do aparelho e mande para quem vendeu o Barber Flow, que gera um código novo. O backup transfere catálogo e agenda separadamente e não transfere a ativação; conversas antigas não são reativadas. Limites de restauração: 5 MiB e 10 mil registros.

O código do aparelho muda depois de restaurar o celular de fábrica e também quando o app é instalado com outra assinatura (por exemplo, trocar a versão de teste pela versão de venda). Reinstalar o mesmo app no mesmo celular mantém o código, e o código de ativação guardado volta a valer. Instale no perfil principal do celular, fora de Apps Duplos ou Segundo Espaço.

## Onde ficam meus dados?

Agenda, catálogo e conversas ficam no aparelho. Não existe servidor, conta nem login: a tela Instalação › Ativação só guarda o código de ativação no armazenamento privado do app. O app acessa a rede apenas na consulta manual de atualização, que não envia dados de clientes. Veja `docs/superpowers/specs/2026-12-15-ativacao-offline-design.md` para o desenho da ativação.
