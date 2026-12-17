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

1. `android-app/build.gradle.kts`: `namespace` e `applicationId` ainda são `com.barberflow.app`.
2. Canal de atualização: o manifesto ainda aponta para `raw.githubusercontent.com/BielWeed/bgod`
   (procurar `bgod` no código).
3. Chaves: licença e atualização ainda usam as do Barber Flow (`Documents\BarberFlow-Licencas`,
   `android-app/licensing-keys.json`). O adega precisa de chaves próprias, igual ao salão
   (`Documents\SalaoEmDia-Licencas`).
4. Sem repositório remoto: `git remote -v` está vazio de propósito. Nunca enviar esta pasta para
   o `bgod`.
