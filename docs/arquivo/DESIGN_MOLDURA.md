> Arquivado em 15/12/2026: o dono removeu a moldura das mensagens.

# DESIGN — Interface visual das mensagens do bot (moldura 24 col)

Pesquisa consolidada de 4 agentes (20/09/2026): renderização mono do WhatsApp (A1),
craft de TUI/cupom térmico (A2), UX de bots BR (A3) e mockups Barber Flow (A4).

## Regras técnicas validadas (A1/A2)

1. Toda a resposta dentro de ``` ``` (mono). Sem negrito/itálico/links dentro do bloco.
2. **Zero emojis dentro da moldura** (largura imprevisível — quebra o trilho direito).
   Emoji no máximo 1, fora do box ou aceitando desalinho.
3. Moldura fecha nos 4 lados: `┌─┐│└┘` + separadores `├─┤`. Só caixa de linha simples
   (linha dupla ╔═║ tem cobertura de fonte instável no Android).
4. Largura fixa 24 colunas. Todas as linhas idênticas em largura lógica; quebra
   manual por palavra (nunca depender do wrap do cliente).
5. Padding com espaços (nunca tabs). Terminar linhas com caractere visível (o `│`).
6. Mensagem total < ~700 caracteres (acima disso o WhatsApp colapsa com "...").

## Craft visual (padrões aprovados)

- **Título embutido na régua**: `┌─ Barber Flow ──────┐`.
- **Hierarquia em faixas**: marca na régua → pergunta → régua `├─┤` → opções → régua → instrução.
- **Colunas nome-valor**: rótulo fixo + valor alinhado; preços com dot leader
  (`1. Corte ...... R$ 35`) terminando na mesma coluna.
- **Anatomia constante**: o rodapé "Responda com o número" idêntico em todas as telas
  decisórias — o cliente aprende o protocolo uma vez.
- **Maiúsculas** só em 1-2 linhas por tela (RESERVADO!, TOTAL). Linha em branco = respiro.

## Telas (mockup A4 — 24 col exatas, 97/97 linhas verificadas)

TELA 1 — Menu principal
```
┌─ Barber Flow ────────┐
│ Oi! Bem-vindo à sua  │
│ barbearia. Escolha:  │
│                      │
│ 1. Agendar horário   │
│ 2. Consultar         │
│ 3. Falar c/ atendente│
├──────────────────────┤
│ Responda com o número│
└──────────────────────┘
```
TELA 2 — Serviços (preços com leader à direita), TELA 3 — Profissional,
TELA 4 — Data, TELA 5 — Horários em grade 2 colunas, TELA 6 — Confirmação
com grade rótulo-valor, TELA 7 — RESERVADO! (resumo), TELA 8 — Consulta,
TELA 9 — Sessão expirada: mockups completos no relatório do agente A4
(pesquisa 20/09) e a implementar em MessageTemplates.

## UX conversacional (A3)

- Máx. 2-4 opções por menu; uma pergunta por bolha; 2-3 frases por mensagem.
- Sempre rotas de fuga: "0 — Menu", voltar, "Falar com atendente".
- Aceitar dígito OU palavra ("1", "agendar", "voltar").
- Fallback variado e empático; após 2 erros, oferecer menu ou humano.
- Confirmação sempre em ficha-resumo com dígito.
- Tom informal-profissional BR; bot se apresenta como assistente.

## Pipeline de implementação

1. **FEITO (20/09, `e196816`)** — MessageFrame: caixa fechada 24 col dentro de ``` (mono),
   título embutido na régua, linhas só de traços viram separadores `├─┤`, emoji removido,
   quebra manual por palavra. Prévia do painel em mono.
2. **FEITO (20/09, `cccbdae`)** — Anatomia A4 nas telas: `joinBands` separa
   pergunta/opções/instrução com `───` (vira `├─┤`) quando há moldura ativa; sem moldura,
   byte a byte igual ao texto validado (ouro verde). Aplicado em menu principal, serviços,
   profissionais, dias, horários, revisão (menus), consulta e cancelar. Prévia espelha.
   Desvios do mockup A4: numeração mantém "1 —" (protocolo validado), sem linha em branco
   entre prosa e opções, grades 2 colunas de horários e dot leaders de preço ficam para
   depois (exigem mudança de dados/labels).
3. **EM ANDAMENTO** — Simulador do app agora renderiza respostas molduradas em mono
   (antes distorcia na fonte proporcional). Falta: validação visual completa pelo dono →
   `install -r` no celular físico + R7 (rebind foreground), com aviso/painel antes.
