# Sessão física — Matriz WhatsApp (19/09/2026)

Execução do passo 3 do plano (`docs/plano/plano.md`), conforme `docs/PHYSICAL_TEST_PLAN.md`.
Aparelho: Xiaomi 2311DRK48G (Android 15/MIUI, targetSdk 35), WhatsApp `com.whatsapp` (pessoal)
+ `com.whatsapp.w4b` (Business) no mesmo aparelho; dono testa como cliente pelo pessoal.
APK: 0.3.0/código 4 configurado, SHA-256 `B50A46...1FE1C32` + atualização com menus
(`1c02eba`). Testador: dono (Gabriel) + agente via ADB (USB e Wi-Fi `192.168.1.188:5555`).

Regras: nenhuma célula é aprovada sem evidência física datada; condição externa indisponível
= BLOQUEADO com motivo; nada de desinstalar/resetar; sem Accessibility.

## Bloco A — Pré-requisitos (evidência de hoje)

| Célula | Estado | Evidência |
|---|---|---|
| A1 Acesso a notificações pela tela oficial, listener conectado | PASS | 15:18 e 16:24/17:1x — `enabled_notification_listeners` + `ServiceRecord` ativo (dumpsys); religamento ADB documentado |
| A2 Licença válida autorizando automação (trial emitida pelo backend hospedado) | PASS | 16:29 — resposta operacional automática no WhatsApp real |
| A3 Vínculo explícito da conversa com cliente | PASS | respostas operacionais só na conversa vinculada; saudação com nome do cliente |

## Bloco B — Ciclos de mensagem

| Célula | Estado | Evidência |
|---|---|---|
| B1 Resposta operacional com tela ligada | PASS | 16:29 ("opa" → saudação de retomada) e 17:00–17:08 (fluxo com menus) |
| B2 Resposta com tela APAGADA / app em segundo plano | PASS | 17:24 — escrita no banco durante tela apagada; dono confirmou resposta ao desbloquear |
| B3 Mensagens rápidas: intervalo mínimo de 60s por conversa | PASS | 17:2x — dono confirmou funcionamento (sem resposta duplicada/imediata) |
| B4 "menu" reinicia sessão | PASS | 17:00 — "menu" → saudação + menu principal |
| B5 Sessão expira pelo tempo configurado e recomeça | PASS | 16:29 — "Faz um tempinho..." após expiração; 16:58 — sessão viva com 26min responde como ativa |
| B6 Horário fora do expediente é recusado sem reservar | PASS | 16:32 — domingo recusado; dono confirmou regra correta |

## Bloco C — Vínculo, consentimento e pausa

| Célula | Estado | Evidência |
|---|---|---|
| C1 Conversa SEM vínculo não recebe resposta | BLOQUEADO (condição externa) | exige segundo número/amigo não vinculado; indisponível nesta sessão. Nota de produto: o dono questionou o desenho — quer a opção de atender números novos automaticamente (ver Decisão de produto abaixo) |
| C2 Consentimento/automação desligada no app → sem resposta, dados preservados; religada → volta | PASS COM ISSUE-001 | 17:2x — desligada: sem resposta ✓, dados preservados ✓; religada: resposta só retornou após religamento ADB do listener (ver ISSUE-001) |
| C3 Pausa global → mensagem não gera resposta nem executa confirmação antiga ao reativar | PASS | 19/09 22:58–23:06 — fluxo 1→1→1→2→10 parado na revisão ("21/09/2026 às 13:30", aguardando "confirmar"); automação pausada às 22:59 (painel "Automação pausada"); "confirmar" enviado 23:01 sem resposta (66 s observados); automação reativada 23:02:39 e nenhuma execução retroativa (checado 23:04); Agenda às 23:06 sem nova reserva (único registro: 21/09 10:30 cancelado). Prints em .galeria-suporte/c3-*.png |

## Bloco D — Processo e bateria

| Célula | Estado | Evidência |
|---|---|---|
| D1 Encerrar o processo (Fechar forçado) → sistema religa o listener → mensagem processada | FAIL (reteste 23:12–23:21 confirmou: recuperação automática não acontece na HyperOS; recuperação guiada imediata) | 17:4x — arrastar das recentes na MIUI = força-parada: processo morto (pidof vazio), listener desvinculado (0 ServiceRecord) e permissão ainda concedida; nem reabrir o app religou — só o toggle de acesso a notificações resolveu. Mitigações: cadeado nas recentes + sem restrição de bateria + aviso no app (ISSUE-001). **Reteste 23:12:** `am force-stop` reproduziu o estado (pid vazio, 0 ServiceRecord, permissão mantida); reabrir o app → `requestRebind` ignorado pela HyperOS (0 ServiceRecord por 60 s); toggle de escrita em `enabled_notification_listeners` (via app com WRITE_SECURE_SETTINGS concedida e via ADB manual) também NÃO rebinda após força-parada; a reconcessão oficial (`cmd notification allow_listener` ≙ toggle em Configurações → Acesso a notificações) rebindou em ~6 s e o "menu" foi processado na hora (23:21). Conclusão: na HyperOS a recuperação pós-força-parada exige a reconcessão pelo caminho oficial — o aviso guiado do app é o caminho certo; em Android sem modificações, `requestRebind`/toggle-write seguem como recuperação automática |
| D2 Reinício do aparelho → listener volta a funcionar | FAIL (confirmado; reteste 23:27–23:35 manteve o veredito mesmo com WRITE_SECURE_SETTINGS concedida) | 17:5x/18:0x — após reinício, com **Autostart ativo** (confirmado na tela do dono): processo não iniciado, 0 ServiceRecord, permissão mantida; o bot não respondeu sem intervenção. Recuperação: abrir o app + toggle ADB (feito; 1 ServiceRecord). Limitação de plataforma MIUI confirmada em duas tentativas. **Reteste 23:27:** reboot via ADB; pós-boot o app não rodava, 0 ServiceRecord, permissões persistiram (listener + WRITE_SECURE_SETTINGS granted=true); abrir o app → nem `requestRebind` nem toggle-write (do app nem manual via ADB) rebindaram em 90 s — a HyperOS ignora escritas na configuração mesmo sem force-stop; reconcessão oficial (`allow_listener`) rebindou em ~6 s; "menu" às 23:35 respondido na hora (licença pós-boot ok). Recovery pós-reboot segue sendo: abrir o app → reconcessão pelo caminho oficial |
| D3 Economia de bateria / otimização da MIUI | PASS | 17:4x — economia de energia estava ATIVA durante os testes B2/C2/D1/D3; após religamento do listener, "menu" foi processado e respondido normalmente com economia ligada (falha do D1 foi força-parada, não economia) |
| D4 Atualização do app preserva dados e exige religamento do listener | PASS | 15:18, 16:24 e 17:1x — três `install -r` com `firstInstallTime` intacto; religamento documentado |

## Bloco E — Fluxo de reserva operacional (passo 2 concluído)

| Célula | Estado | Evidência |
|---|---|---|
| E1 Agendar por menus numerados (dias com expediente + horários livres) | PASS | 17:07–17:08 — confirmação persistida (21/09 09:30) |
| E2 Reagendar por menus | PASS | 17:1x — 09:30 → 10:30, confirmado pelo dono |
| E3 Cancelar com confirmação explícita | PASS | 17:14 — cancelado com template do dono |
| E4 Duplicação de pergunta corrigida | PASS | 16:31 — abridores novos, sem repetição (conserto 18/09) |

## Pendências de polimento (não bloqueiam)

Redundância template+corpo na revisão, no cancelamento e (resolvida) na sessão expirada;
especificadas em `docs/plano/passos/02-fluxo-reserva-real.md`.

## ISSUE-001 — Listener de notificações cai silenciosamente na MIUI (crítica de robustez)

Observado em 19/09/2026 ~17:2x: sem atualização de app nem ação do dono, o vínculo do
`WhatsAppNotificationService` com o sistema caiu (processo vivo, pid 22172; zero
`ServiceRecord`). Com o listener desconectado, nenhuma mensagem é processada e **o app não
avisa o dono nem se reconecta sozinho** — a automação fica muda com todas as configurações
aparentemente corretas (`paused=false`, `operational=true`, licença válida). Foi o mesmo
mecanismo que derrubou a primeira resposta às 15:31 após a atualização.

Mitigação imediata usada: toggle ADB `disallow_listener`/`allow_listener` (reconecta).
Mitigação recomendada ao dono na MIUI: nas Configurações → Bateria, marcar o Barber Flow
como "Sem restrições" e fixá-lo nas recentes; isso reduz (mas pode não eliminar) a queda.

Correção de produto a planejar (não executada nesta sessão): detectar
`listenerConnected=false` no Painel/Conversas com aviso visível ao dono e instrução de
religamento (abrir as configurações de acesso a notificações), além de registrar o evento
em diagnóstico datado. Referência: `WhatsAppNotificationService.onListenerDisconnected`.

Ampliação (D1, 17:4x): após arrastar das recentes (força-parada da MIUI), o processo morre,
o listener desvincula e **nem reabrir o aplicativo religa o serviço** — o relançamento não
dispara `onListenerConnected`; somente o toggle de acesso a notificações (Configurações ou
ADB) reconecta. Estado observado: permissão concedida + 0 ServiceRecord + processo ausente.
Consequência operacional: o dono deve manter o app fixado (cadeado) nas recentes e sem
restrição de bateria; ao reabrir o app após um fechamento, deve conferir/religar o acesso.

Ampliação (D2, 17:5x–18:1x): o silêncio pós-reinício tem **duas causas independentes**,
ambas exigindo ação manual na MIUI/UX atual:
(a) listener não vinculado de volta (permissão mantida, 0 ServiceRecord; abrir o app +
toggle de acesso resolve);
(b) **licença trial finita exige verificação online após troca de boot** — política de
segurança do `AccountController` (âncora monotônica com BOOT_COUNT): a automação fica
`automationAllowed=false` até o dono abrir **Conta → "Atualizar licença"** (único chamador
de `refreshLicense()`, `AccountPanel.kt:111`; não há auto-refresh na abertura do app).
Evidência do banco puxado via ADB Wi-Fi: última resposta SENT às 17:44 (pré-reboot);
pós-reboot, mensagens observadas (binding lastSeenAt 18:11) sem nenhuma entrada nova no
outbox — processamento bloqueado pela licença, sem erro visível ao dono.
Correção de produto a somar à ISSUE-001: na abertura do app/Painel, detectar âncora de
boot defasada e (1) executar/offercer `refreshLicense()` automaticamente com sessão válida
e (2) avisar sobre listener desconectado — ambos com diagnóstico datado.

## Decisão B (auto-religamento via WRITE_SECURE_SETTINGS) — 19/09 ~19:45–20:00

O dono aprovou a opção B (auto-religamento estilo Tasker) com o aviso explícito de que o
produto futuro não pode depender de ADB. Implementado e commitado: declaração no manifest
com `tools:ignore="ProtectedPermissions"`, toggle seguro da lista
`enabled_notification_listeners` (função pura `listenerToggleValues` testada: preserva
outros componentes, deduplica, força duas escritas distintas) e guarda
`checkSelfPermission` (sem a permissão, o código é inerte e só `requestRebind` roda).

**Resultado no aparelho do dono: BLOQUEADO pela HyperOS.** `pm grant` recusado pelo
sistema (`SecurityException: Neither user 2000 nor current process has
GRANT_RUNTIME_PERMISSIONS` — a Xiaomi removeu do shell o poder de conceder essa permissão
no Android 15/HyperOS) e `appops set` também ("Unknown operation"). O código permanece
enviado e inerte neste aparelho; em fabricantes que honram o grant (padrão Tasker), o
auto-religamento se ativa sozinho.

Adicionalmente, `requestRebind` mostrou-se **instável nesta MIUI até pós-instalação**:
18:19 → vinculou em 6s; 19:51 (mesma sequência install→am start) → não vinculou. O toggle
de acesso (Configurações ou ADB) é o único caminho confiável neste aparelho.

Estado final do "manual" no aparelho do dono (Xiaomi/HyperOS): após reinício **ou** quando
o aviso vermelho aparecer em Conversas → religar o acesso a notificações (toggle). Tudo o
mais é automático: licença pós-boot (confirmado fisicamente), aviso visível, requestRebind
como primeira tentativa. Alavanca experimental não executada, a critério do dono:
"Opções do desenvolvedor → Ativar otimização MIUI → DESLIGADO" (correção conhecida da
comunidade para listeners de notificação em Xiaomi; tem efeitos colaterais no MIUI e é
reversível).

## Decisão de produto levantada — atendimento a números novos (C1)

O desenho atual é conservador de propósito: automação só atua em conversa **explicitamente
vinculada** a um cliente cadastrado, com consentimento e licença válidos (`docs/README.md`,
`OPERATIONAL_MESSAGING_PLAN.md`). Motivos: controle determinístico do dono sobre quem é
atendido, proteção contra desconhecidos/grupos/spam, e histórico de reservas amarrado a um
cliente real. **O dono questionou esse desenho em 19/09**: para o negócio, número novo que
escrito pra barbearia deveria receber o menu na hora, sem precisar de vínculo manual.
Proposta registrada como feature para próxima cycles: interruptor "Atender números novos
automaticamente" (desligado por padrão), que criaria/vincularia o cliente automaticamente
com guardas já existentes (rate limit 60s, blocos de horário, pausa e licença continuam
valendo) e visibilidade no Painel de Conversas para renomear/desvincular/bloquear.
Enquanto não implementado, a matriz C1 valida o comportamento atual (número desconhecido
sem resposta automática), que exige segundo número para execução física.

## Reteste pós-correção AppStartup (19/09 ~18:19–19:45, commit aa22f25, 295 testes)

Correção enviada: `AppStartup` (novo) pede `requestRebind` do listener e executa
`refreshLicense()` automático na abertura do app quando a licença exige verificação online
(boot novo); aba Conversas passa a mostrar "serviço de notificações conectado/desconectado"
com aviso vermelho e instrução quando desconectado.

| Cenário | Resultado com a correção |
|---|---|
| Após `install -r` (atualização do app) | **PASS** — abrir o app religa o listener sozinho (18:19: am start → ServiceRecord em 6s, sem toggle) |
| Após reinício do aparelho — licença | **PASS** — 19:3x/19:4x: reboot → dono abriu o app uma vez → com o listener restaurado via toggle, "menu" foi respondido SEM tocar em Conta/"Atualizar licença": refresh automático confirmado fisicamente |
| Após reinício do aparelho — listener | **PARCIAL/FAIL** — `requestRebind` ignorado pela MIUI pós-boot para app de terceiros (processo vivo, efeito executado, sem ServiceRecord; listeners de sistema como o do Google vinculam normalmente). Único passo manual remanescente: religar o acesso a notificações (toggle nas configurações, ou ADB). O aviso vermelho no painel Conversas orienta o dono |

Redução do "manual pós-reinício": de **dois passos técnicos** (toggle de acesso + botão
Atualizar licença) para **um passo guiado** (toggle de acesso, com aviso visível no app).
O `requestRebind` permanece no código: cobre pós-instalação e casos onde a MIUI honra o
pedido. D1 (fechar das recentes) com a correção: reabrir o app deve religar (mesmo
mecanismo do pós-instalação) — reteste opcional pendente.

## Resultado da sessão (fechamento 19/09/2026 ~18:15)

**16 células PASS, 2 FAIL (D1, D2 — limitações de plataforma MIUI, documentadas com causa e
mitigação), 1 BLOQUEADA (C1 — exige segundo número), 1 PENDENTE (C3 — confirmação armada
através de pausa/reativação).** A automação operacional funciona no WhatsApp real em todos
os cenários cotidianos testados (tela ligada/apagada, segundo plano, economia de bateria,
expiração de sessão, atualização do app); falha apenas após força-parada e reinício do
aparelho, onde a MIUI exige intervenção manual (abrir o app + religar o acesso a
notificações).

Ações resultantes desta sessão:
1. **ISSUE-001 (crítica de robustez)**: aviso visível de listener desconectado no
   Painel/Conversas + religamento guiado pelo dono; retestar D1/D2 após a correção.
2. **Decisão de produto (dono)**: feature "Atender números novos automaticamente" proposta;
   ao implementar, executar C1 com o novo comportamento + cenário de número desconhecido.
3. Mitigações imediatas do dono na MIUI: Autostart ativo ✓, cadeado nas recentes ✓, sem
   restrição de bateria ✓; após reinício do aparelho: abrir o Barber Flow e religar o
   acesso a notificações (Configurações → Notificações → Acesso a notificações).

Estado do passo 3: matriz executada; passo permanece **em andamento** até (a) correção da
ISSUE-001 com reteste de D1/D2, (b) execução de C1 (ou incorporação pela feature de
números novos) e (c) execução de C3. O `PENDING_PHYSICAL_VALIDATION` da fase 1 fica
tecnicamente superado para o fluxo operacional cotidiano, com ressalvas MIUI documentadas.

## Adendo 19/09/2026 ~23:10 — C3 executado (item c concluído)

Sessão noturna conduzida integralmente pelo agente via ADB (USB) com o consentimento do
dono, que habilitou "Depuração USB (Config. de segurança)" na HyperOS — isso destravou a
injeção de entrada (`input tap/text`) que antes era bloqueada com `SecurityException`.

Mapa de canais confirmado nesta execução: o bot roda no WhatsApp Business do aparelho
(`com.whatsapp.w4b`); do lado Business a conversa vinculada aparece como "Meu Amor 💘"
(cliente Gabriel); do lado do cliente (número pessoal do dono, contato "Ikcous" no
WhatsApp pessoal/Windows) é onde as mensagens de cliente são enviadas.

Roteiro C3 executado (mensagens do cliente enviadas do WhatsApp pessoal do aparelho):
"1" (agendar) → "1" (corte do jaca) → "1" (vileela maconhista) → "2" (dia 21/09) →
"10" (13:30) → bot parou na revisão às 22:58 pedindo "confirmar". Observação de
comportamento: o primeiro "1" após sessão expirada recebeu "Faz um tempinho..." e o menu
de novo (correto); escolher "Hoje" em horário já encerrado devolve "Sem horários livres
nesse dia" (correto — todos os slots do dia já passavam).

Resultado: **C3 = PASS** (detalhes na linha do Bloco C). Com isso, restam no passo 3:
(a) reteste de D1 com a correção (e D2 mitigado por intervenção manual), (b) C1 via
feature "Atender números novos automaticamente" ainda a implementar, e o polimento de
textos observado na revisão ("Confira os detalhes antes de confirmar: Confira seu
agendamento..." — redundância template+corpo, mesma família já registrada).

## Adendo 2 — 19/09/2026 ~23:25 — reteste de D1 e WRITE_SECURE_SETTINGS

Com a "Depuração USB (Config. de segurança)" habilitada, o `pm grant` de
WRITE_SECURE_SETTINGS que a HyperOS bloqueava agora funciona: concedido e confirmado
(`granted=true`) — o reforço de auto-religamento do app (`d4385aa`) está armado neste
aparelho.

Reteste completo de D1 (23:12–23:21), ciclo força-parada → reabrir → mensagem:
1. `am force-stop` reproduziu o estado do D1 original (pid vazio, 0 ServiceRecord,
   permissão de listener mantida).
2. Reabrir o app: `requestRebind` ignorado — 0 ServiceRecord por 60 s (igual ao D1
   original; a HyperOS não honra o pedido após força-parada).
3. Novidade desta rodada: mesmo o toggle por escrita em `enabled_notification_listeners`
   (remover→readicionar; testado pelo ADB e disponível ao app com a permissão nova) NÃO
   provoca rebind pós-força-parada nesta HyperOS. Ou seja: nenhuma via silenciosa religa.
4. A reconcessão pelo caminho oficial (`cmd notification allow_listener`, mesmo efeito do
   toggle em Configurações → Notificações → Acesso a notificações) rebindou em ~6 s.
5. Mensagem processada: "menu" enviado 23:21 foi respondido na hora pelo bot, que voltou
   ao menu principal (e mais uma evidência do C3: o "confirmar" de 23:01 jamais executou).

D1 permanece **FAIL** quanto à recuperação automática na HyperOS — e a recuperação guiada
está validada como caminho necessário e suficiente (aviso no app → reconcessão oficial →
automação integral em segundos). Em Android sem modificação de fabricante, espera-se que
`requestRebind`/toggle-write funcionem (é o que o código mantém). A questão aberta do D2:
após REINÍCIO do aparelho o app não está force-stopped, então o toggle-write pode
funcionar — requer teste com reboot (não executado; depende de autorização do dono).

## Adendo 3 — 19/09/2026 ~23:40 — reteste de D2 com reboot (dono autorizou)

Ciclo: reboot via ADB (23:27) → boot completo em ~30 s → pós-boot: app não rodava,
0 ServiceRecord, e as permissões persistiram (listener na lista + WRITE_SECURE_SETTINGS
granted=true). Abrir o Barber Flow: nem `requestRebind` nem o toggle-write do auto-
religamento (nem manual via ADB) rebindaram em 90 s — **a HyperOS ignora escritas em
`enabled_notification_listeners` até sem force-stop**; a hipótese de que o pós-boot
permitiria a recuperação silenciosa foi descartada neste aparelho. dumpsys notification
mostrou o app entre os listeners "allowed/enabled" mas ausente dos "live".

Recuperação oficial: `cmd notification allow_listener` rebindou em ~6 s; "menu" enviado
às 23:35 foi respondido na hora — automação integral restaurada pós-reboot (e o refresh
de licença pós-boot, âncora nova, confirmado de novo na prática).

**Veredito D2: FAIL (mantido)** quanto à volta automática; o caminho de recuperação do
usuário permanece abrir o app + religar o acesso a notificações na tela oficial. Implicação
de produto: no onboarding guiado (requisito sem ADB) e no aviso de serviço desconectado, o
passo "religue o acesso" é OBRIGATÓRIO neste Xiaomi; em aparelhos sem modificação
fabricante, o app tenta sozinho primeiro e o passo guiado vira fallback.
