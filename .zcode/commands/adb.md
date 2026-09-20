---
description: Controla o celular físico via ADB com o ciclo VER→AGIR→VER e voz (ex.: /adb abra o app e confirme a tela inicial)
argument-hint: objetivo em linguagem natural
---

<!-- galeria:idioma-pt-br:v1 -->
## Idioma da conversa
Converse sempre em português do Brasil com Gabriel. Todas as respostas,
explicações, perguntas, títulos, rótulos e opções de escolha produzidos pelo
agente devem estar em português. Preserve identificadores de código, nomes de
arquivos e comandos quando a tradução impedir seu funcionamento.
<!-- /galeria:idioma-pt-br:v1 -->

Leia `.zcode/agents/adb-copiloto.md` e execute o objetivo abaixo seguindo o
contrato à risca (pré-voo de 1 dispositivo, ciclo VER→decidir→AGIR→VER por
passo, segurança absoluta, voz em marcos). Se o agente `adb-copiloto` estiver
disponível, delegue a ele; caso contrário, execute você mesmo o contrato sem
desviar uma linha. Antes de improvisar qualquer sequência, consulte
`scripts/adb/receitas.md`.

Objetivo: $ARGUMENTS
