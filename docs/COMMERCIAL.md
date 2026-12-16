# Oferta comercial inicial

> Valores e textos exigem aprovação comercial/jurídica antes da venda.

**Modelo: venda única, sem servidor** (decisão de 15/12/2026; desenho em
`docs/superpowers/specs/2026-12-15-ativacao-offline-design.md`). O modelo anterior, de assinatura
mensal com conta e checkout, foi arquivado em `docs/arquivo/`.

## Licença

Uma compra libera o Barber Flow em **um aparelho**, sem prazo de validade ("vitalícia" refere-se ao
direito de uso da versão e das condições descritas na oferta; a redação e o suporte precisam de revisão
jurídica). O preço é definido pelo vendedor. Sem ativação, a agenda funciona normalmente; só o robô do
WhatsApp fica desligado. Nada da ativação apaga dados nem bloqueia exportação.

## Como a venda acontece

1. O comprador instala o APK de venda e abre a aba **Ativação**, que mostra o código do aparelho
   (7 grupos de 4 caracteres), com botões para copiar e enviar pelo WhatsApp.
2. O pagamento é combinado fora do aplicativo. O aplicativo não recebe nem guarda dados de cartão.
3. O vendedor gera o código de ativação com `Gerar-Codigo-de-Ativacao.bat`, que também anota a venda em
   `registro.csv`, e manda o código ao comprador.
4. O comprador cola o código (pode colar a mensagem inteira) e toca **Ativar**. Funciona sem internet.

Reinstalar o app no mesmo aparelho, com o mesmo APK de venda, mantém o código do aparelho: o mesmo
código de ativação vale de novo. Aparelho novo ou restauração de fábrica pede código novo.

## Limites

Código de aparelho de APK de teste (debug) é diferente do de APK de venda: só gere códigos para o APK de
venda. Perder a pasta `BarberFlow-Licencas` (chave de venda e selo do app) impede emitir novos códigos e
atualizar o app dos clientes; mantenha cópia em pen drive (receita em `PROXIMO-PASSO.md`).
