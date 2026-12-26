# Pesquisa de lei e regras de plataforma — Adega Bot (17/12/2026)

Páginas oficiais lidas em 17/12/2026. O item 2 foi conferido pelo Claude, numa segunda leitura direta.

## 1. Venda de álcool a menor
- FATO: ECA art. 243 (Lei 13.106/2015): vender, fornecer, servir, ministrar ou **ENTREGAR** bebida
  alcoólica a menor é crime, com detenção de 2 a 4 anos. Art. 258-C: multa de R$ 3 a 10 mil + interdição.
  STJ Súmula 669 (2024).
- FATO: Lei SP 14.592/2011: o comerciante deve exigir documento de identidade oficial.
- FATO: ECA Digital (Lei 15.211/2025, vigente desde 17/03/2026), art. 9º: quem oferece por meio digital
  produto proibido a menor deve usar verificação de idade confiável, "vedada a autodeclaração". Não está
  decidido se isso alcança um robô de WhatsApp de adega.
- FATO: o iFood confere CPF e data de nascimento. A Uber manda o entregador conferir o documento.
- **O app deve:** perguntar a maioridade antes de mostrar bebida, avisar que o documento será conferido
  na entrega, imprimir "CONFERIR DOCUMENTO" no pedido e registrar que a pergunta foi feita. Nunca
  guardar documento.

## 2. WhatsApp e álcool (RISCO Nº 1)
- FATO, conferido pelo Claude em https://faq.whatsapp.com/933578044281252/?locale=pt_BR:
  "Empresas que têm como principal modelo de negócios a venda de bebidas alcoólicas (...) não podem
  utilizar os Serviços do WhatsApp Business para vender esses produtos." "As bebidas alcoólicas não
  podem ser adicionadas ao catálogo de produtos nem promovidas ou anunciadas nas mensagens enviadas."
  "Caso um cliente inicie uma conversa sobre um produto ou serviço proibido, encaminhe-o para outro canal."
- FATO, conferido em https://whatsappbusiness.com/policy/ (atualizada em 23/09/2026):
  - Vale para "The WhatsApp Business App".
  - Proíbe "buying, selling, promoting, or otherwise facilitating the exchange of" "Alcohol and tobacco".
  - A exceção da Seção 5 (o Brasil está na lista de "Alcohol – Allowed Countries") é **só a Platform
    (API)**, só para *mensagens* que promovem, e "You are prohibited from messaging about any
    Regulated Verticals on the WhatsApp Business App" e "from providing any commerce experiences to
    buy or sell" Regulated Verticals.
- FATO: o catálogo rejeita bebida na revisão automática. A conversa é criptografada, então a Meta só
  vê o conteúdo quando alguém denuncia.
- INFERÊNCIA: a aplicação é rara. Não achamos relato confiável de adega banida só por conversar e
  vender. Concorrentes (Renthus pela API oficial, Anota AI, AdegaApp, Certu) vendem abertamente para
  adega. O risco real é a denúncia, de cliente irritado ou de concorrente.

## 3. Automação no app WhatsApp Business
- FATO: os Termos do App WhatsApp Business (23/09/2026), cláusula (g), proíbem "desenvolver ou usar
  qualquer aplicativo que interaja com nossos Serviços do App WhatsApp Business sem o nosso
  consentimento prévio e por escrito". Os termos gerais proíbem "mensagens automáticas".
- FATO: o AutoResponder for WA está na Play Store, tem mais de 5 milhões de downloads, foi atualizado
  em 09/12/2026 e funciona pelo mesmo mecanismo (notificação).
- INFERÊNCIA: o risco é igual ao do Barber Flow. Ser adega não muda este item.

## 4. Google Play
- FATO: álcool é permitido com barreira de idade ("Provide age-gating safeguards for the sale of
  alcohol"). Tabaco/nicotina é proibido. "Device and Network Abuse" proíbe app que viole os termos de
  outro serviço.
- INFERÊNCIA: o álcool não fecha a Play Store. O que fecha são os termos do WhatsApp, o tabaco e a
  Play Billing.

## 5. Horário de venda (leis municipais)
- FATO: cada cidade tem sua regra. Goiânia: delivery até 4h59. Bauru: só delivery depois das 23h.
  Pindamonhangaba (projeto): obriga registrar os pedidos feitos fora do horário. BH (projeto): só
  delivery depois das 23h.
- **O app deve:** ter horários separados de atendimento e de venda de bebida alcoólica, e guardar data
  e hora de cada pedido.

## 6. Cigarro, vape, narguilé
- FATO: Anvisa RDC 840/2023, art. 6º e 9º: é vedada a oferta e a venda de derivado de tabaco pela
  internet. Vape é proibido de vez.
- **O app deve:** não ter categoria de cigarro, vape ou essência com tabaco.

## 7. Nota fiscal
- INFERÊNCIA (confiança média): app que só anota pedido não emite nota; isso cabe ao caixa do lojista.
- **O app deve:** pôr "PEDIDO — NÃO É DOCUMENTO FISCAL" no comprovante.

## 8. LGPD
- FATO: art. 7º V (execução do contrato), art. 9º (informar), art. 18 VI (eliminação). ANPD Res. 2/2022:
  empresa pequena dispensa encarregado, mas precisa de um canal de contato.
- **O app deve:** avisar numa linha na primeira conversa, aceitar o comando APAGAR e apagar sozinho o
  cliente parado há muito tempo. *(Situação atual: a exclusão automática de inativo
  — campo `inactiveClientRetentionDays = 180` em `Store.kt`, validado entre 30 e 3650 dias —
  **ainda não está implementada**; hoje o valor é apenas gravado e levado no backup, dependendo de
  implementação futura / decisão do dono.)*

## Riscos que podem matar o produto (ordem)
1. Regra do WhatsApp contra adega vender álcool (app e API).
2. Termos do app proíbem app de terceiro (igual Barber Flow).
3. Venda a menor (responsabilidade do lojista e do entregador; ECA Digital).
4. Porta da Play Store quase fechada (o APK continua funcionando).
5. Cigarro no cardápio (evitado pelo desenho).
6. Horário municipal (resolvido com configuração).
7. Nota fiscal e LGPD (baixo).
