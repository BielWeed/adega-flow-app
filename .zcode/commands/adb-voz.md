---
description: Fala um texto em pt-BR (voz Maria) em background, sem bloquear (ex.: /adb-voz build concluído com sucesso)
argument-hint: texto para a voz falar
---

Converse exclusivamente em português do Brasil. Execute em UM bloco (o `&`
é obrigatório; nunca aguarde o áudio):

    source scripts/adb/_env.sh && dizer "$ARGUMENTS"

Confirme em uma linha o que foi falado. Não execute mais nada.
