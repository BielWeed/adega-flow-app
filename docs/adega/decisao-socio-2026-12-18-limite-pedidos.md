# Decisão do sócio — limite de pedidos em andamento (18/12/2026)

**Aprovado pelo dono em 18/12/2026, por voz, ao ouvir a proposta: "Aprovo".**

Troca a regra "no máximo 2 pedidos abertos por cliente" (valor 2 fixo, mesma regra para todo mundo) por uma
regra que protege a adega de trote sem travar quem já é cliente.

## A regra

1. **Cliente conhecido** = já teve pelo menos 1 pedido **ENTREGUE**. **Número novo** = nenhum entregue. É o mesmo
   critério que já marca "CLIENTE NOVO" no cartão da dona: o robô e o banco concordam.
2. **Pedido em andamento** (para o limite) = aberto (novo, aceito ou saiu para entrega) **e** criado há **menos de
   12 horas**. Aberto há 12 h exatas ou mais **não conta**: foi esquecido de marcar "Entregue".
3. **Número novo: no máximo 1 pedido em andamento.** **Cliente conhecido: sem limite.**
4. **O aviso vem NO COMEÇO**, no menu principal. Número novo que já tem 1 em andamento e escolhe "1 Fazer pedido" ou
   "2 Repetir último pedido" NÃO recebe o cardápio; recebe:

   ```text
   Seu pedido *#12* ainda está em andamento.
   Como é seu primeiro pedido com a gente, o próximo fica liberado assim que este for entregue. Para acrescentar algo, fale com a loja:

   3️⃣ Ver meu pedido
   4️⃣ Falar com a loja
   0️⃣ Menu principal
   ```

   A conversa fica no menu principal, onde `3`, `4` e `0` valem. Igual com e sem emojis decorativos.
5. **Cliente conhecido com pedido em andamento** segue normal. A PRIMEIRA mensagem do fluxo (lista de categorias, ou o
   resumo do "repetir") ganha uma linha no topo, na MESMA mensagem (nenhum envio a mais):

   ```text
   Você já tem o pedido *#12* em andamento. Este será um *pedido separado*, com entrega própria.
   ```

   Com mais de um em andamento, cita **o mais recente**.
6. **Para a dona**, o cartão do pedido novo ganha a etiqueta **"OUTRO PEDIDO ABERTO: #12"** (ao lado de "CLIENTE
   NOVO", "TROCAR CASCO"...) quando, no momento em que ele chegou, o mesmo cliente já tinha outro em andamento (pela
   definição do item 2).
7. **Rede de segurança na confirmação:** a checagem na hora de gravar continua, com a MESMA regra (número novo: 1;
   conhecido: sem limite; aberto há 12 h ou mais não conta), para o caso de corrida. Se disparar, volta ao menu
   principal com o mesmo texto do item 4.

## Como foi feito (sem mexer no banco)

- **Nenhuma coluna nova, nenhuma migração, versão do banco igual.** Backup antigo continua restaurando.
- O campo antigo `maxOpenOrdersPerClient` (valor 2 nas lojas existentes e nos backups) **continua gravado e validado**,
  mas **não manda mais nada**: o limite do número novo é a constante `NEW_CUSTOMER_OPEN_ORDER_LIMIT = 1`. Escolhido por
  ser a opção que não exige migração nem quebra backup; não há tela de ajuste.
- A etiqueta da dona é **calculada na hora de exibir**, a partir das datas já gravadas (criação, entrega, cancelamento)
  dos pedidos do mesmo cliente; o pedido que estava aberto "no momento da criação" é o que ainda não tinha sido
  entregue nem cancelado naquele instante e tinha menos de 12 h.
- A regra mora num lugar só (`OpenOrderPolicy`); o relógio entra por parâmetro, o que permite testar a fronteira de
  12 horas.

## O que isto sacrifica

- **O número novo não pode juntar dois pedidos de uma vez.** Quem quer acrescentar algo ao primeiro pedido tem de falar
  com a loja (opção 4). É o preço do freio contra trote/abuso em número que a adega ainda não conhece.
- **Pedido esquecido aberto por 12 h ou mais libera o número novo** (e some da conta do limite). Se a dona nunca
  marcar "Entregue", o número continua "novo" e o limite volta a valer para os pedidos seguintes: o remédio é marcar a
  entrega.
- **O valor "máximo de pedidos abertos" gravado nas lojas deixa de ter efeito.** Como não há tela para ele, ninguém
  perde um ajuste visível.
- **Quem apagou os dados (LGPD)** deixa de ter pedido ligado a ele: o pedido fechado fica sem cliente, então não gera
  a etiqueta "OUTRO PEDIDO ABERTO" nele.
- **A etiqueta só aparece no cartão do pedido novo**, não na folha de detalhes.

## Menor de idade

O menor (responde "não tenho 18") nunca passa pelo menu principal e nunca grava a confirmação de idade, então volta pela
pergunta de idade a cada sessão. O aviso do começo sai dali também: número novo menor com pedido em andamento recebe o
mesmo texto do item 4 (menu principal, sem cardápio; 3, 4 e 0 valem e a restrição de menor continua); menor conhecido com
pedido em andamento recebe a linha do "pedido separado" no topo da lista de itens sem álcool. A loja fechada continua sendo
respondida antes.

## STATUS com muitos pedidos

Como o cliente conhecido não tem limite, a resposta ao STATUS lista no máximo os **5 pedidos mais recentes** e termina com
"e mais N em andamento — para ver os outros, fale com a loja", mantendo a dica final (cabe em uma mensagem, 4096).

## Brecha conhecida (já existia antes, não é consequência desta regra)

**Pedir para APAGAR os dados (LGPD) religa o telefone a um cliente novo e zera o limite**: o histórico de entregas some,
então o mesmo número volta a ser "número novo" sem pedido em andamento. Nada foi feito para isso neste lote (só anotado).

## Fica sem cobertura

- A etiqueta "OUTRO PEDIDO ABERTO" só foi testada no modelo e na regra (Room), não renderizada na tela.
