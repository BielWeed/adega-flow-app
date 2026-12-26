# Adega Flow — desenho (17/12/2026)

> Robô que anota pedido de bebida no WhatsApp Business de uma adega / disque-bebida, construído
> a partir do Barber Flow copiado nesta pasta. Este documento é a base do plano de construção.
> **Aprovado pelo Gabriel em 17/12/2026, 13:08 ("Aprovo o desenho").** Os 3 pontos da §9 continuam
> abertos: a Fase 2 em diante espera a decisão dele sobre mostrar a conversa às adegas antes.

Material de apoio, todos nesta mesma árvore:

| Arquivo | O que tem |
|---|---|
| `docs/adega/pesquisa-mercado-2026-12-17.md` | Concorrentes, preços, dores da adega, cliente final |
| `docs/adega/pesquisa-lei-e-plataforma-2026-12-17.md` | ECA, ECA Digital, regras do WhatsApp, Play, Anvisa, NF-e, LGPD |
| `docs/adega/mapa-reuso-codigo.md` | O que do Barber Flow fica, adapta, troca ou sai (108 arquivos, 142 testes) |
| `docs/adega/decisao-socio-2026-12-17.md` | Decisão do sócio: escopo v1/v2/nunca, preço proposto, nome, riscos |
| `docs/adega/roteiro-conversa.md` | Máquina de estados + textos exatos de cada mensagem + 3 conversas de exemplo |
| `docs/adega/arquitetura-tecnica.md` | Banco Room v1, motor novo, telas, "Avisar cliente", fases, riscos de aparelho |
| `docs/design/2026-12-adega/*.png` + `adega-flow.figcraft` | As 6 telas desenhadas |

---

## 1. Intenção — o que é e por quê

**Pedido do Gabriel (17/12, por voz):** *"fazer um bot para adega, disque de bebida (...) a gente
tem a estrutura do Barber Flow (...) que a gente pode modificar (...) para reaproveitar"*.

**O problema da adega.** A adega pequena vende quase tudo por entrega (cerca de 80%), à noite, das
15h às 3h, e recebe o pedido pelo WhatsApp na mão. Na hora do pico isso dá:

- pedido errado (lata ou fardo? gelada ou natural?);
- endereço sem número;
- troco que não bate;
- item vendido que já acabou;
- trote.

Quem resolve isso hoje cobra **mensalidade**: de R$ 140 a R$ 400 por mês pelo robô que monta pedido.
A Renthus, por exemplo, cobra R$ 197 por mês mais R$ 497 de implantação.

**O que o Adega Flow faz.** O cliente manda mensagem e o robô monta o pedido por menu numerado: produto com embalagem e
temperatura, carrinho, bairro com taxa, endereço, pagamento e troco. Depois mostra o resumo e
confirma. O pedido aparece numa fila no celular da adega com os alertas certos (CONFERIR DOCUMENTO,
TROCAR CASCO, CLIENTE NOVO, PIX — CONFERIR NO BANCO), e o dono move: novo → aceito → saiu →
entregue.

**Por que pode vender.** O Adega Flow é pago uma vez, roda no celular da própria adega e não
depende de servidor. Sexta à noite não tem nuvem para cair. Isso enfrenta as mensalidades com a
mesma estratégia já aprovada no Barber Flow (venda única, licença offline, 15/12).

## 2. Metas, não-metas e anti-metas

**Metas (v1)** — exatamente o escopo do sócio (`decisao-socio-2026-12-17.md` §2):

- Cardápio por categoria, com preço:
  - embalagem com preço próprio (unidade, fardo, caixa);
  - gelado/natural;
  - combos como produto de preço fixo.
- Casco: uma pergunta só, "tem casco para trocar?", com o preço do casco. O pedido sai com "TROCAR
  CASCO".
- Carrinho: adicionar, "mais alguma coisa?", tirar o último item, fechar. Repetir o último pedido
  num toque.
- Entrega:
  - bairro escolhido numa lista, que define a taxa;
  - endereço em texto com referência, ou "mesmo endereço";
  - localização 📍 aceita;
  - pedido mínimo.
- Pagamento:
  - Pix com a chave da loja (sempre "conferir no banco");
  - cartão na maquininha;
  - dinheiro com ou sem troco.
- Maioridade: uma pergunta por cliente, com a data guardada; "CONFERIR DOCUMENTO" em todo pedido com
  álcool.
- "Em falta" num toque.
- Proteção contra trote: CLIENTE NOVO no pedido, bloquear número, e a opção "número novo paga Pix
  antes" vindo desligada.
- Loja aberta/fechada, horário de funcionamento e corte opcional de álcool por horário.
- Fila de pedidos com "Compartilhar com o entregador" e "Avisar cliente".
- O cliente pode mandar STATUS a qualquer momento; a confirmação já diz o prazo.
- Áudio, foto e figurinha recebem resposta curta e geram aviso ao dono.
- LGPD: aviso de uma linha e o comando APAGAR.
- Resumo do dia por forma de pagamento.
- Alarme quando o robô para (já existe).

**Não-metas (ficam para a v2):**

- página de pedido;
- sugerir outra marca;
- pedido de balcão lançado à mão;
- impressora térmica;
- horário de entrega separado do de atendimento;
- estoque de casco.

**Anti-metas (se aparecer, o produto falhou, mesmo funcionando):**

- **Cigarro, vape ou narguilé com tabaco**: a Anvisa (RDC 840/2023) proíbe a venda a distância.
- **Disparo de promoção, ou qualquer mensagem para quem não escreveu primeiro.** É o que derruba
  o número.
- **Usar o catálogo nativo do WhatsApp.**
- **Prometer conferência automática de Pix.** O robô nunca diz "pagamento confirmado".
- **Taxa por quilômetro com mapa**, e **fiado pelo robô**.
- **Prometer conformidade legal.** A proteção real contra menor de idade é conferir o documento
  na entrega. O ECA Digital proíbe que a autodeclaração conte como prova.
- **Misturar com o Barber Flow.** Este é um app 100% separado, com app, chaves, canal, dados e
  sessão de trabalho próprios. Nada de usar o canal de atualização `bgod`, e nada de push nesta
  pasta.
  - **Nada sai daqui para o Barber Flow.** A sessão da barbearia também não repassa nada para cá
    por conta própria.
  - **A única ponte é de mão única e só por decisão desta sessão:** se um defeito corrigido no
    Barber Flow também existir aqui (por exemplo, uma trava anti-banimento), esta sessão pode
    trazer a correção. O pacote interno igual (D9) é o que deixa isso barato.

## 3. Restrições (fatos medidos, não opiniões)

| Restrição | Onde se vê | Consequência no desenho |
|---|---|---|
| **O WhatsApp proíbe vender álcool** pelo app Business e pela API | faq.whatsapp.com/933578044281252 + whatsappbusiness.com/policy (lidos 17/12) | Robô **sempre num chip só dele**; o número antigo da adega fica humano, como reserva. Aviso honesto e por escrito na venda. |
| Os termos do WA Business App (cláusula g) proíbem app de terceiros | `pesquisa-lei-e-plataforma` | Mesmo risco que o Barber Flow já aceita. Chip separado limita o estrago. |
| **Freio:** 300 respostas por hora no total (600 desde 24/12, porque um pedido de 3 itens gasta 20 a 22, não 10), 120 por hora e 20 por minuto em cada conversa (eram 30 e 12 até 17/12 à noite) | `MessagingSettings.kt:403-405` | Pedido em poucas mensagens (≈10 para cliente antigo, ≈13 para cliente novo, 5 em "repetir pedido"). Teto de ~30 pedidos/hora → alvo = adega pequena. |
| O robô **só responde enquanto a notificação existe** (some depois de 5 min) | `OperationalMessageProcessor.kt:59`, `OperationalAndroidAdapter.send` | O robô **não consegue avisar "saiu para entrega" sozinho**. Quem avisa é o dono, pelo botão "Avisar cliente" (abre o WhatsApp com a frase pronta). |
| **Mensagem manual do dono pausa o robô naquela conversa até ele devolver a conversa ao robô** | `OperationalMessageProcessor.kt:138-153` (`bindings.pause` quando `!isRobotEcho`) | O texto do "Avisar cliente" precisa ficar registrado como eco esperado (estado `MANUAL_NOTIFY` na `outbox`, reconhecido por `isRobotEcho`). Sem isso, avisar o cliente desligaria o robô para ele. |
| **O app não guarda o número do cliente**, só um código embaralhado (`wa:<sha256>`); o cliente nasce com `phone = ""` | `OperationalNotificationParser.kt:134-136`, `OperationalMessageProcessor.kt:278` | "Avisar cliente" tenta achar o número na notificação (`@s.whatsapp.net`, `tel:`, ou nome que é só um telefone). Com `@lid` não há número: cai no "compartilhar para o WhatsApp Business" com a frase pronta, e o dono toca na conversa. |
| Áudio, foto, figurinha e 📍 hoje são **ignorados em silêncio** | `OperationalMessageProcessor.kt:167-170`, `OperationalNotificationParser.kt` NON_TEXT_PREFIXES | O parser passa a dizer **qual** mídia chegou, e o motor responde conforme o passo da conversa. |
| `"0"` reinicia a conversa no motor | `PersistentConversationCoordinator.kt:302` | Ver decisão D3. |
| Só aceita **texto livre** onde o passo deixa (hoje só no nome) | `PersistentConversationCoordinator.kt:190-191` (`menusOnly = true`) | O motor novo declara por passo se aceita texto (nome, endereço, quantidade, troco). |
| Placeholders de mensagem só aceitam `[a-z]+` | `MessageTemplates.kt:65` | Ampliar para `[a-z0-9_]+` ao portar os textos do roteiro. |
| Custo zero, sem servidor | regra do dono | Tudo no aparelho: licença offline, atualização assinada, backup local. |
| Identidade herdada do Barber Flow | `ADEGA-LEIA.md` | **Antes de qualquer APK**, trocar applicationId, canal de atualização, chaves de licença, nome do banco e preferências (Fase 0). |

## 4. Abordagens consideradas

### 4.1 Como transformar o motor de agenda em motor de pedido

| | (A) Transformar no lugar | **(B) Motor novo ao lado, agenda sai no fim** |
|---|---|---|
| Como | Extrair uma interface `ConversationFlow` de dentro do `PersistentConversationCoordinator` (1.510 linhas, ~80% agenda) | Uma porta fina (`InboundConversationCoordinator`) no `OperationalMessageProcessor`; o `OrderConversationCoordinator` nasce novo; a agenda é apagada só na última fase |
| Travas anti-ban | Ficam sem cobertura de teste durante o corte (1.996 linhas de `OperationalMessageProcessorTest`) | Continuam verdes o tempo todo |
| Suíte verde a cada fase | Não | Sim |
| Custo | Um corte grande que quebra ~100 testes de uma vez | 6 fases, cada uma revisável |

**Escolhida: (B).** O bem maior é o que já funciona e foi provado no aparelho: as travas
anti-banimento (eco, pausa manual, rajada, outbox incerta, freios). (A) as deixa descobertas no
meio do caminho. (B) só encosta nelas por uma porta de uma linha. Fonte: `arquitetura-tecnica.md` §1.

### 4.2 Como a conversa anda

| | Linear clássico | **Carrinho fundido com as categorias** |
|---|---|---|
| Fluxo | produto → embalagem → temperatura → quantidade → "mais alguma coisa? 1 sim / 2 não" | escolher o item já põe 1 unidade; o carrinho mostra "Fechar / Mudar quantidade / Tirar último" **e** as categorias na mesma mensagem |
| Envios num pedido de 2 itens | ~17 | ~10 (cliente antigo), 13 (cliente novo, com cadastro), 5 ("repetir") |

**Escolhido: carrinho fundido.** O freio de respostas por hora em cada conversa (120 desde 23/12; era 90 desde 17/12 à noite e 30 antes) faz o número de
mensagens ser o recurso escasso. Fonte: `roteiro-conversa.md` §6.

### 4.3 "Saiu para entrega"

| | Robô manda sozinho | **Dono toca "Avisar cliente"** |
|---|---|---|
| Possível? | **Não**: sem notificação ativa não há como responder (restrição de 5 min) | Sim: abre o WhatsApp Business com a frase pronta |
| Risco | — | Pausar o robô (resolvido pelo eco `MANUAL_NOTIFY`) |

## 5. Decisões

**D1 — Produto e negócio (do sócio; o Gabriel aprova):**

- nome **Adega Flow**, subtítulo "seus pedidos de bebida anotados sozinhos";
- álcool no WhatsApp com chip separado e as travas de §2;
- escopo de §2;
- alvo: adega pequena;
- preço proposto: R$ 597 à vista, ou 12x com os juros pagos pelo cliente, e R$ 397 para as 3 adegas
  piloto.

**D2 — Ordem da conversa** (detalhe completo em `roteiro-conversa.md`):

1. **Primeiro contato.** O robô dá as boas-vindas com o aviso LGPD de uma linha e pede o nome. Em
   seguida pergunta a maioridade 18+ (só uma vez por cliente, com a data guardada) e vai direto
   para as categorias.
2. **Produto.** Cada linha do cardápio já traz embalagem e temperatura, por exemplo
   `Heineken 350 ml (fardo c/ 12) · gelada — R$ 69,90`. Escolher a linha coloca 1 unidade no
   carrinho.
3. **Carrinho.** Mostra `1 Fechar pedido · 2 Mudar quantidade · 3 Tirar último item`, e as
   categorias a partir do 4.
4. **Fechamento.** Se houver garrafa retornável, pergunta do casco. Depois: bairro, endereço
   (ou "usar o endereço salvo"), pagamento, troco, revisão com o total e a confirmação com o
   número do pedido e o prazo.
5. **Cliente antigo.** O menu principal tem `Fazer pedido · Repetir último pedido · Meu pedido
   (status) · Falar com a loja`.
6. **Quem responde "não tenho 18".** Vê só os itens sem álcool.

**D3 — A tecla `0` (minha decisão; difere da letra do sócio, preserva a intenção dele).**

- O sócio escreveu "0 = falar com a loja sempre". O motor usa `0` para voltar ao menu
  (`PersistentConversationCoordinator.kt:302`), e o roteiro mostra que o cliente usa o 0 para
  recomeçar.
- Se o 0 chamasse a loja, cada "voltar" pausaria o robô e cairia no colo do dono.
- **Decisão:** `0 = Menu principal`. A saída para uma pessoa continua existindo em toda tela:
  - a palavra **loja** (ou "atendente") funciona em qualquer passo;
  - o menu principal tem `4 Falar com a loja`;
  - as telas onde o cliente pode travar (bairro fora da lista, quantidade grande) dizem
    "responda *loja*".
- Ao passar para atendimento humano, o robô manda **uma** frase curta antes de silenciar. Hoje ele
  silencia direto, e em entrega o silêncio súbito faz o cliente achar que travou.

**D4 — Gelada/natural (minha decisão, junta as duas propostas).**

- **Como fica guardado.** No banco, temperatura é atributo da **variação de embalagem**, e não um
  produto à parte. Assim, o dono cadastra a Heineken uma vez só. Mas gelada costuma custar mais e
  pode acabar antes. Por isso cada variação tem **preço e "em falta" próprios por temperatura**:
  `naturalPriceCents: Long?`, `coldPriceCents: Long?` (nulo = não vende assim), `naturalInStock`,
  `coldInStock`. Isso substitui `priceCents`/`coldAvailable`/`naturalAvailable`/`inStock` de
  `arquitetura-tecnica.md` §2. Item sem temperatura (gelo, carvão) usa só o preço "natural".
- **Como o cliente vê.** Na conversa, cada combinação embalagem × temperatura disponível vira
  **uma linha** do cardápio, como no roteiro. Isso não gasta mensagem extra.
- **"Em falta".** Vale por produto e por embalagem.

**D5 — Dinheiro:** tudo em **centavos (`Long`)**, somado com `Math.addExact` (padrão já usado em
`TodaySummary.kt`). Preço, taxa e casco ficam **congelados** no pedido quando ele é confirmado. O
pedido é gravado de uma vez só (transação atômica), revalidando loja aberta, horário do álcool,
item em falta, preço e pedido mínimo. Uma chave de idempotência (`orderKey`) garante que **nunca
haja pedido duplicado**.

**D6 — Banco:** `adega-flow.db` nasce limpo na **versão 1**, sem as 13 migrações da barbearia.

- Ficam 10 tabelas de infraestrutura, algumas generalizadas. `conversation_sessions` passa a guardar
  o carrinho num campo `stateJson`.
- Entram 9 tabelas novas: `categories`, `products`, `product_variants`, `neighborhoods`,
  `store_settings`, `store_hours` (aceita turno que vira a meia-noite, 15h–3h), `orders`,
  `order_items`, `local_audit_events`.
- Esquema completo em `arquitetura-tecnica.md` §2.

**D7 — Telas:** a mesma casca aprovada no redesenho do Barber Flow (16/12), com a cor de vinho
`#8E2A3B` no lugar do cobre. São quatro abas (**Pedidos · Cardápio · Clientes · Adega**), mais a
pílula Instalação e a folha do pedido. As telas estão desenhadas em `docs/design/2026-12-adega/`:

1. `01-pedidos.png`: robô e loja ligados, resumo do dia por pagamento, fila de pedidos com os
   alertas.
2. `02-cardapio.png`: categorias, preços por embalagem e o "em falta" num toque.
3. `03-adega.png`: entrega, pagamento, horário e a proteção contra trote.
4. `04/05-conversa-*.png`: a conversa completa de um cliente novo.
5. `06-pedido-aberto.png`: as etapas, o "Saiu para entrega", "Mandar ao entregador" e "Avisar
   cliente".

**D8 — "Avisar cliente" e "Compartilhar com o entregador":** conforme `arquitetura-tecnica.md`
§4.2–4.3 e os textos de `roteiro-conversa.md` §4–5.

- **Avisar cliente.** Com o número em mãos, abre o link `wa.me` direto no `com.whatsapp.w4b`. Sem
  o número, usa o compartilhamento (`ACTION_SEND`) com o pacote fixo. Nos dois casos o texto fica
  registrado como eco `MANUAL_NOTIFY`.
- **Mandar ao entregador.** Usa o seletor livre do Android, porque o entregador pode estar no
  WhatsApp pessoal. O texto vai sem preço por item e traz o valor a cobrar e o troco a levar.

**D9 — Identidade:** segue o caminho que já funcionou no Salão em Dia (commits `b64d8e3` e
`451de89` de `Documents\salao-app`).

**O que muda:**

- `applicationId = "com.adegaflow.app"`;
- nome "Adega Flow" e ícone próprio;
- cor de destaque `#8E2A3B`;
- canal de atualização próprio, fora do `bgod`;
- variáveis `ADEGA_FLOW_*`;
- pasta de chaves `Documents\AdegaFlow-Licencas`, com **chave de venda nova**;
- trava no build que **recusa assinar com pasta de chaves do Barber Flow**.

**O que fica igual, de propósito:**

- o `namespace`/pacote Kotlin continua `com.barberflow.app`. Isso deixa trazer correções do Barber
  Flow por `cherry-pick` sem conflito em cada arquivo.
- O prefixo do código do aparelho não muda: o código já mistura o `packageName` instalado
  (`DeviceCode.kt:53`), então trocar o `applicationId` basta para separar as licenças.
- O nome do banco não muda na Fase 0: outro `applicationId` já tem pasta de dados própria no
  celular. O `adega-flow.db` v1 nasce na Fase 5.

Com isso, o Adega Flow instala ao lado do Barber Flow sem sobrescrever nada.

*(A proposta do Gemini de renomear o pacote para `com.adegaflow.*` foi descartada: mudaria
centenas de arquivos sem ganho para quem usa, e quebraria os cherry-picks.)*

## 6. Ordem de construção

As fases vêm de `arquitetura-tecnica.md` §5. Cada fase termina com a suíte verde.

*(A linha da Fase 0 em `arquitetura-tecnica.md` §5 foi substituída pela D9: o pacote interno, o
prefixo do código do aparelho e o nome do banco não mudam na Fase 0.)*

| Fase | O que entrega |
|---|---|
| 0 — Identidade | APK "Adega Flow" que instala ao lado do Barber Flow; licença e atualização isoladas |
| 1 — Porta fina + leitor de mídia/telefone | Infraestrutura pronta: tipo de mídia, número oportunista, eco `MANUAL_NOTIFY`. Nenhuma regra de negócio mexida |
| 2 — Banco e domínio de pedido | Catálogo, pedido, loja, horário e resumo do dia, testados |
| 3 — Motor de conversa da adega | Conversa completa funcionando no simulador do app (**é o primeiro ponto em que dá para demonstrar a conversa de verdade a uma adega**) |
| 4 — Telas | As 4 abas e a folha do pedido, como desenhadas |
| 5 — Tirar a agenda | Código e tabelas da barbearia saem; banco v1 selado; backup v1 |
| 6 — Prova no aparelho real | Matriz física com WhatsApp Business num chip separado (riscos de §7) antes das licenças piloto |

**Rumo do sócio (é do Gabriel decidir):** antes da parte cara (fases 2 a 5), mostrar a conversa
desenhada a 3–5 adegas e tentar fechar as 3 licenças de piloto. As imagens `04` e `05` servem
para isso já, sem código. A Fase 0 é barata e não atrapalha esse caminho.

### 6.1 Quanto tempo, e o que isso pede do Gabriel

As estimativas são minhas, calibradas pelo ritmo do Barber Flow (do redesenho até a 0.5.7). São
dias de trabalho meu, não prazo prometido.

| Fase | Estimativa | O que pede do Gabriel |
|---|---|---|
| 0 — Identidade | ~1 dia | Nada. Depois, guardar a pasta `AdegaFlow-Licencas` num pen drive. |
| 1 — Porta fina | 1–2 dias | Nada |
| 2 — Banco e pedido | 2–3 dias | Nada |
| 3 — Motor de conversa + "Testar o robô" | 3–5 dias | Nada. Ao fim desta fase dá para **demonstrar o robô ao vivo** a uma adega. |
| 4 — Telas | 3–4 dias | Olhar as telas no celular e dizer o que estranhou |
| 5 — Tirar a agenda | 1–2 dias | Nada |
| 6 — Prova no aparelho real | 2–3 dias, com ele | **Um celular Android de teste e um chip separado com WhatsApp Business**, mais um segundo número para fazer o papel de cliente |

**Total: cerca de 2 a 3 semanas de trabalho.** A conversa com as adegas (vender o piloto) é
dele, presencial, e pode correr em paralelo às fases 0 a 3.

**Custo:** o código e as ferramentas custam zero. O único gasto possível é o chip da Fase 6, uns
R$ 15, e quem decide é o Gabriel. Ele pode usar um chip que já tenha, ou fazer a Fase 6 já no
celular da primeira adega piloto, com o chip dela. Na venda, o chip do robô é custo da adega,
conforme a decisão do sócio §1.

## 7. Riscos e o que precisa ser medido no aparelho

1. **Perder o número.** É o risco do álcool somado ao da automação. O chip separado limita o
   estrago.
2. **O freio de ~30 pedidos por hora.** Alvo: adega pequena. Na Fase 6, cronometrar um pedido de 1
   item, um de 3 itens com casco e troco, e um "repetir pedido".
3. **"Avisar cliente".**
   - Medir com número novo, contato salvo e conta `@lid` quanto do número aparece na notificação.
   - Medir se o texto enviado volta como eco e **não** pausa o robô.
4. **Como chegam 📍, áudio, foto com legenda (comprovante de Pix) e figurinha** na notificação real.
5. **Endereço mandado em 2 ou 3 balões seguidos.**
6. **Android desligando o leitor de notificações de madrugada (HyperOS).** O alarme já existe.
   Testar 12 horas seguidas.
7. **Menor de idade.** O app não promete conformidade. A trava real é "CONFERIR DOCUMENTO".
8. **Falta provar a demanda:** a adega compra app por arquivo com pagamento único? O cliente fecha
   pedido por menu numerado? É para isso que serve o piloto.

## 7-bis. Perguntas do construtor e as respostas (minhas decisões, 17/12)

Um construtor de fora (Gemini 4 Neon) leu este documento sem poder me perguntar nada. Ele
levantou 6 pontos. Nenhum depende do Gabriel: são detalhes dentro do escopo que já está decidido.

1. **Gelada × natural com preço diferente.** Resolvido em D4: preço e "em falta" próprios por
   temperatura.
2. **"Simulador" da Fase 3.** Entra uma tela simples **"Testar o robô"**: um chat dentro do app,
   ligado ao motor novo, com o cardápio de exemplo e botões para simular 📍, áudio e foto. Serve
   para testar sem celular de cliente e para **demonstrar a uma adega ao vivo**. A tela de exemplo
   de hoje (`ExemploConversa`) só toca balões fixos, por isso não basta.
3. **Resumo do dia numa adega que fecha às 3h.** O caixa vira às **06:00**, não à meia-noite: um
   pedido da 1h de sábado conta na sexta.
   - O total soma só os pedidos **aceitos, saídos e entregues**. "Novo" (pode ser trote ou Pix não
     conferido) e "cancelado" ficam fora.
   - O STATUS do cliente procura os pedidos **em aberto** dele, sem janela de dia.
4. **Chave e canal na Fase 0.**
   - A chave de venda nova (`af-venda-2026-12`) é criada pela ferramenta de licença na própria
     Fase 0. É coisa local, de graça.
   - A URL do canal (`raw.githubusercontent.com/BielWeed/adega-flow/...`) é só um endereço bem
     formado. O build não precisa que o repositório exista. **Criar o repositório e publicar
     nele fica para depois, com o Gabriel**, porque é mandar coisa para fora.
5. **Estilos de mensagem.** A v1 tem só **"com emojis" e "sem emojis"**, que são as duas versões
   que o roteiro escreveu. Os 4 estilos da barbearia exigiriam redigir e testar mais de 100
   textos novos sem que a adega ganhe nada visível.
6. **Quem responde "não tenho 18".** A restrição vale **só naquela conversa**, sem marca no
   cadastro.
   - Toque errado e celular emprestado não travam o cliente para sempre.
   - Guardar "menor" não protegeria nada: a pessoa pode responder de novo noutra conversa.
   - A proteção real continua sendo o **CONFERIR DOCUMENTO** na entrega, e a pergunta é um filtro
     de cortesia, não prova (§2, anti-metas).

## 8. O que fica com quem constrói (decida sem perguntar)

- Os nomes de classes e arquivos, e como dividir os DAOs.
- Quais testes portar do `OperationalMessageProcessorTest` para o motor novo. O piso: eco, pausa
  manual, rajada, outbox incerta e freios.
- Os testes do motor novo são **JUnit puro**. O Robolectric já está no limite de memória (`forkEvery = 25`,
  heap 2 GB).
- Limites anti-abuso: 2 pedidos em andamento por cliente e 50 unidades por item, como valores
  iniciais configuráveis.
- "Cliente novo" = quem não tem nenhum pedido ENTREGUE.
- Casco parcial (pediu 3 e só tem 2 cascos): a v1 é binária, e o caso vai para "loja".
- Retirada no balcão: o dono cadastra o bairro "Retirar na loja — R$ 0,00".
- APAGAR com pedido em andamento: a entrega atual segue e o cadastro é apagado.
- O som de pedido novo fica fora da v1 (evita pedir permissão de notificação).
- O texto do aviso honesto na venda (regra do WhatsApp) é escrito na fase de venda, junto com o
  contrato.

## 9. Pontos que só o Gabriel decide

1. **Pôr o nome dele num produto que fere uma regra escrita do WhatsApp** (venda de álcool), com
   chip separado e aviso honesto ao comprador. O sócio recomenda seguir.
2. **O preço final.** O sócio propõe R$ 597, ou 12x com os juros pagos pelo cliente, e R$ 397 para
   as 3 primeiras adegas.
3. **Mostrar a conversa a 3–5 adegas antes de construir o motor**, ou construir direto. O sócio
   recomenda mostrar antes. **DECIDIDO pelo Gabriel em 17/12: "Sim, mostro antes".** Fases 0 e 1
   seguem; as fases 2 a 5 esperam o retorno das adegas.
   **REVISTO pelo Gabriel em 17/12, por voz: "Com certeza, faz tudo em paralelo aí. Se puder fazer
   mais ainda em paralelo, seria melhor ainda."**
   - As fases 1 e 2 começam já, em paralelo, enquanto ele visita as adegas.
   - As fases 3 e 4 entram assim que a Fase 2 publicar o modelo de domínio.
   - O que as adegas disserem ajusta os detalhes da conversa e das telas.
   - **Dono único do esquema do banco nesta janela: a Fase 2.** A Fase 1 não muda o esquema, o que
     evita duas frentes pegando o mesmo número de migração.
