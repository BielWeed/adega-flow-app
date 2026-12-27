# Adega Bot — ponto de partida

Cópia do Barber Flow feita em 17/12/2026 a partir do commit 570562f (branch `codex/jornada-navegacao`
de `Documents\barber-flow`). Aqui o Barber Flow vai ser transformado no bot de adega / disque bebida.

O histórico do git veio junto de propósito. A ponte é de **mão única e só por decisão da sessão do
Adega Flow**: um defeito corrigido no Barber Flow que também exista aqui pode ser trazido com
`git cherry-pick`. Nada sai daqui para o Barber Flow, e a sessão do Barber Flow não repassa nada
para cá (o dono quer os projetos "100% separados").

## Antes de gerar qualquer APK para instalar, trocar OBRIGATORIAMENTE

Enquanto estes itens forem os do Barber Flow, um APK daqui substitui o Barber Flow no celular e o
canal de atualização dele:

1. **[FEITO — Fase 0, 17/12/2026]** `android-app/build.gradle.kts`: `applicationId` trocado para
   `com.adegaflow.app` (versão vigente em `versionName`/`versionCode` no `build.gradle.kts`; `0.4.45`/`67` no ar em 27/12/2026; `0.4.46`/`68` em preparo; `0.2.0`/`2` foi a primeira publicada no canal, em 18/12/2026; era `0.1.0`/`1` na Fase 0), nome visível `Adega Flow`, cor `#8E2A3B` e
   cópia de segurança marcada `"application": "Adega Flow"` (recusa cópia do Barber Flow); o
   `namespace` e o pacote Kotlin continuam `com.barberflow.app` de propósito.
2. **[FEITO — Fase 0, 17/12/2026]** Canal de atualização: `bgod` removido do código; agora aponta
   para `https://raw.githubusercontent.com/BielWeed/adega-flow/canal-atualizacao/manifest.json` com
   variáveis `ADEGA_FLOW_UPDATE_MANIFEST_URL` e `ADEGA_FLOW_UPDATE_PUBLIC_KEY` (o repositório
   `BielWeed/adega-flow` **ainda não existe** — criar ou publicar é decisão do dono).
3. **[FEITO — Fase 0, 17/12/2026]** Chaves: pasta própria `Documents\AdegaFlow-Licencas`, variável
   `ADEGA_FLOW_RELEASE_DIR` (build de venda recusa pasta do Barber Flow), gerador
   `Gerar-Codigo-Adega-Flow.bat` e chave de venda `af-venda-2026-12` em
   `android-app/licensing-keys.json`.
4. Sem repositório remoto: `git remote -v` está vazio de propósito. Nunca enviar esta pasta para
   o `bgod`.
