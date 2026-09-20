# Evidência física: prova do modo menus (presets) no WhatsApp real — 20/09/2026

Registrado em 20/09/2026 entre 02:05 e 02:55 (horário local), sessão conduzida pelo agente
via ADB (USB) com consentimento do dono, no mesmo método do C3 (19/09). Objetivo do dono:
**provar no WhatsApp real a feature de presets enviada em `4d68925` (modo "somente menus
numerados" + estilos + moldura) antes de qualquer feature nova**. Fora de escopo nesta
sessão, por decisão do dono: promover mensagens congeladas a templates editáveis e
onboarding de primeira execução (ambos para depois do piloto).

Estado do git conferido antes de começar: HEAD = `4d68925` (Encerramento 2026-09-20 01:22),
idêntico a `origin/codex/jornada-navegacao` após fetch; árvore limpa; branch
`codex/jornada-navegacao`. A feature de presets e os registros C3/D1/D2 estão nesse commit.

## Ambiente reconstruído nesta execução (cópia nova do repositório)

1. `.env` recriado a partir de `.env.example` com as três variáveis públicas documentadas em
   `PROXIMO-PASSO.md` (`BARBER_FLOW_SUPABASE_URL`, `BARBER_FLOW_PUBLIC_SUPABASE_KEY`,
   `BARBER_FLOW_LICENSE_KEYS_JSON` do `kid bf-teste-2026-09-a`). `git check-ignore .env` OK.
2. Init script de testes recriado (`C:/bf-tmp/bf-init.gradle`, `java.io.tmpdir=C:/bf-tmp`).
3. **Armadilha de assinatura descoberta e corrigida**: o JDK resolve `user.home` para
   `C:\Users\Gabriel` (lê do registro, ignora o HOME isolado) e o AGP foi buscar o keystore
   debug em `perfil/verificador/home/config/.android/debug.keystore` — um keystore
   **auto-gerado** na build de 19/09 (certificado `49446d3c...`), que produziria
   `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Correção: esse arquivo foi substituído por uma cópia
   do keystore debug original do dono (`C:/Users/Gabriel/.android/debug.keystore`,
   certificado `0FC815BE...`, o mesmo já instalado no aparelho) e o storeFile passou a ser
   fixado por init script (`C:/bf-tmp/bf-sign.gradle`, `plugins.withId` antes do
   `afterEvaluate`; a forma antiga com `afterEvaluate` direto falhou com "It is too late to
   set storeFilePath" no AGP 8.11). O APK final confere com o certificado do aparelho.
4. ADB Wi-Fi (`192.168.1.100:5555`) desconectado; restou exatamente um transporte
   (USB, serial `JFI7EMC6JJHULFXW`).

## APK novo

- Build de 20/09 ~02:20 a partir de `4d68925` com as três variáveis públicas:
  `:android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug` →
  **BUILD SUCCESSFUL**; **326 testes, zero falhas/erros/ignorados** (eram 297 antes dos
  presets; os 29 novos cobrem modo menus, estilos, moldura e migração para o schema 10).
- `aapt dump badging`: `com.barberflow.app`, versionCode 4, versionName 0.3.0, minSdk 26,
  targetSdk 35.
- Certificado: `0fc815be45f03b7a258a8a905cc5b140eef03b75cbc859f095ca5ce31bb8fb39` (original).
- SHA-256: `DB5F4A10F42A7E4F8CEBA995BA29E29E8903FF3ACC4D731DF8BD5ADE027487B4`.

## Instalação por atualização (02:24)

- Antes: versionName 0.3.0, `lastUpdateTime` 19/09 19:50:48,
  **`firstInstallTime` 16/09 21:10:49**.
- `adb install -r` → `Success` (Streamed Install) às **02:24:51**; `firstInstallTime`
  **intacto** — preservação de conta/licença/registros confirmada de novo; nenhuma
  desinstalação, `pm clear` ou reset (regras do projeto respeitadas).
- Listener pós-instalação: `requestRebind` da abertura **não vinculou** na HyperOS
  (comportamento esperado, já documentado); reconcessão oficial
  (`cmd notification disallow_listener` + `allow_listener`) rebindou em ~6 s e o
  `ServiceRecord`/`ConnectionRecord` seguiram ativos durante toda a prova.

## Ligando o modo menus (dirigido pelo ADB no app)

Configurações → cartão **"Preset de atendimento"** (feature `4d68925`): marcado
"Somente menus numerados", estilo **Padrão**, moldura **Nenhuma** → **"Aplicar preset"** →
feedback **"Preset salvo neste aparelho. Vale para as próximas mensagens."**
Print: `.galeria-suporte/menus-01-preset-salvo.png`. Estado da conta conferido antes:
Conectado (gabrielhgfwq1@gmail.com), **licença trial verificada até 23/09/2026**.

## Prova no WhatsApp real (conversa "Ikcous", lado cliente; bot no `com.whatsapp.w4b`)

Sequência enviada pelo agente (o ENTER do teclado **não envia** neste WhatsApp; envio pelo
botão de enviar; o teclado expandido da MIUI em paisagem engoliu um toque — método final:
tocar campo → digitar → fechar teclado → tocar enviar, verificando por screenshot):

| # | Envio (hora) | Resposta do bot | Veredito |
|---|---|---|---|
| 1 | "menu" (02:36 rascunho; enviado 02:39) | Sessão expirada reconhecida: "Faz um tempinho... Vamos começar novamente?" + menu numerado "1 — Agendar / 2 — Consultar / 3 — Atendente / Responda com o número" (02:39) | PASS |
| 2 | "1" (02:41) | "Perfeito! Vamos agendar um horário. Qual serviço você deseja? **1 — corte do jaca**; 0 — Menu principal" | PASS |
| 3 | "1" (02:41) | "Boa escolha! Agora o profissional. **1 — vileela maconhista / 2 — Qualquer disponível**; 0 — Menu principal" | PASS |
| 4 | "1" (02:42) | Datas numeradas "1 — Amanhã 21/09 ... 6 — sáb. 26/09; Responda com o número do dia; 0". Hoje (domingo 20/09) corretamente ausente | PASS |
| 5 | "1" (02:43) | Horários livres numerados "1 — 09:00 ... 10 — 13:30; Responda com o número do horário; 0" | PASS |
| 6 | "10" (02:44) | Revisão numerada: "Confira os detalhes... corte do jaca, vileela maconhista, 21/09/2026 às 13:30. **1 — Confirmar / 2 — Corrigir** / 0" | PASS |
| 7 | "2" (02:44) | Menu de horários reaberto (correção por número funciona) | PASS |
| 8 | "9" (02:45) | Revisão atualizada: "21/09/2026 às **13:00**" (troca de slot comprovada) | PASS |
| 9 | "1" (02:46) | **"Tudo certo! Seu horário está reservado. Até lá! ✂️ Agendamento confirmado! corte do jaca com vileela maconhista, 21/09/2026 às 13:00."** | PASS |
| 10 | — (app) | Aba Agenda: **"21/09/2026 13:00 — Gabriel • vileela maconhista — Confirmado"** (persistência); registro antigo 10:30 — Cancelado intacto | PASS |
| 11 | "menu" + "2" (02:48–02:49) | Lista numerada: "1 — corte do jaca com vileela maconhista, 21/09/2026 às 13:00; Responda com o número para reagendar ou cancelar; 0" | PASS |
| 12 | "1" (02:50) | Ações numeradas: "**1 — Reagendar / 2 — Cancelar**; 0 — Menu principal" | PASS |
| 13 | "2" (02:50) | Revisão do cancelamento: "Cancelar corte do jaca... 13:00? **1 — Confirmar cancelamento / 2 — Voltar ao menu**" | PASS |
| 14 | "1" (02:51) | **"Seu agendamento foi cancelado. Quando quiser, podemos marcar outro horário..."** | PASS |
| 15 | — (app) | Agenda: **"21/09/2026 13:00 — Cancelado"**; listener `ServiceRecord` ainda ativo (1) | PASS |

Prints: `.galeria-suporte/menus-02` a `menus-20` (capturas datadas de cada etapa),
`wa-atual.png`, `tela-painel-posinstall.png`.

## Resultado

**Modo menus aprovado no WhatsApp real, ponta a ponta**: agendamento completo por números
(inclusive correção de horário na revisão), consulta, cancelamento com confirmação, sessão
expirada, rodapé "0 — Menu principal" em todas as telas e persistência na agenda local.
**Nenhuma falha funcional, nenhum travamento, nenhum código novo aberto durante a prova.**

Ajustes necessários (cosméticos, família de redundância template+corpo já registrada como
polimento do passo 2; confirmados ao vivo no modo menus):

1. Revisão: "Confira os detalhes antes de confirmar: **Confira seu agendamento:** ..."
2. Lista de agendamentos: "Vamos conferir seus próximos horários: **Seus próximos
   agendamentos:** ..."
3. Cancelamento: "Seu agendamento foi cancelado. Quando quiser... **Agendamento cancelado.
   Para marcar outro horário, digite menu.** ..."

Estado deixado no aparelho: preset "Somente menus numerados" **ligado** (estilo Padrão,
moldura Nenhuma); para desligar: Configurações → Preset de atendimento → desmarcar
"Somente menus numerados" → Aplicar preset. Nenhum agendamento ativo remanescente (só
registros cancelados). Nenhuma integração à `main`, nenhum deploy, nenhum custo.
