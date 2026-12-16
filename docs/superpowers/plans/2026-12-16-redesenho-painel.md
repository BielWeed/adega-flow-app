# Redesenho do painel — plano de implementação

**Meta:** trocar a navegação de 12 destinos por 4 abas (Hoje, Agenda, Clientes, Barbearia) + área
Instalação, com o visual aprovado, sem mudar o banco e sem perder nenhuma função.
**Desenho (lei):** `docs/superpowers/specs/2026-12-16-redesenho-painel-design.md` + PNGs em
`docs/design/2026-12-redesenho/`. **Lista de conferência:** `docs/design/2026-12-redesenho/inventario-funcoes.md`.
**Stack:** Kotlin, Jetpack Compose Material 3 (BOM 2024.12), Room, Robolectric/JUnit4.

## Restrições globais
- Sem migration, sem coluna, sem biblioteca nova. `AppDatabase.kt` não muda.
- Textos em português do Brasil, sem jargão fora da Instalação.
- Verificação (UM Gradle por vez, nunca com emulador ligado; RAM curta):
  ```
  $env:JAVA_HOME='C:/Program Files/Android/Android Studio/jbr'
  $env:ANDROID_HOME='C:/Users/Gabriel/Documents/android_RN14/android'
  .\gradlew.bat --no-daemon --max-workers=1 --init-script C:/bf-tmp/bf-init.gradle :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug
  ```
- Testes de texto existentes (frases de ouro, `ConversationFrozenCopyTest`) não mudam: o redesenho é
  do painel do barbeiro, não do que o robô fala.

## Foco de revisão (o que nenhum teste cobre e mais morde)
1. Restaurar/exportar/apagar dados continuam com as MESMAS confirmações e o mesmo efeito depois de mudar de lugar.
2. O robô não pode aparecer "ligado" na tela se estiver pausado/sem consentimento/sem licença.
3. Horário livre oferecido tem de ser aceito pela reserva (mesma regra de conflito/expediente/folga).
4. Botão voltar do Android: da Instalação volta para a aba; da aba inicial sai do app; folha fecha antes.
5. Onboarding (primeira abertura) continua aparecendo e levando ao lugar certo.

## Emendas do crítico (16/12, conferidas no código — valem POR CIMA das tasks)
- Task 1 congela o contrato das telas: `Destination.NovoAgendamento(date?, time?, professionalId?)`,
  callback `onOpenAppointment(id)`, host coleta e passa services/professionals/clients/appointments/
  workingHours/timeBlocks/messagingBindings/botSettings/zone; sem `verticalScroll` global.
- `messaging/RobotStatus.kt` (Task 1): `isActive = !paused && operationalEnabled && permissão &&
  listenerConnected && licença` — a regra que `WhatsAppNotificationService` obedece; `bot_settings.paused`
  só vale para o simulador. Switch "Robô ligado" só LIGA se consentimento+permissão+licença; desligar sempre.
  Nunca muda `operationalEnabled` fora do consentimento explícito.
- Sem `ui-test-junit4` no build: navegação testada por máquina de estados pura `AppNavigationState`.
- Estado em `rememberSaveable` com Saver (destino, origem, seção, onboarding, restoreUri, formulários).
  Launchers SAF, `scope`, `busy`, restaurar/apagar ficam no host; Voltar bloqueado durante `busy`.
- Hoje ganha aviso "Conversas esperando você" (vínculo pendente/pausadas) que leva a Instalação › Conversas:
  o robô pausa sozinho quando o barbeiro responde à mão, e Conversas não pode ficar escondida.
- Teste de mensagens (desliga o atendimento real) vai numa seção recolhida "Teste técnico".
- FreeSlots: duração em ms, `excludeAppointmentId` (remarcar), profissional/serviço inativo, mesma
  conta de janela de `BookingStore.eligible()`; Agenda só mostra "+ Agendar" com 1 barbeiro (único/filtrado).
- "Tudo certo" só sem alerta real (uncertain/unknown no outbox, listener morto, bateria restrita com
  robô ativo); falhas do simulador não contam. "N vinculadas" distingue ativas e pausadas.
- Hoje: relógio que atualiza (ticker), horário no fuso da agenda, nomes vazios viram "Cliente"/"Profissional".

---

### Task 1 — Base: tema, casca de navegação e conteúdo atual no lugar novo (Claude, denso)
**Arquivos:** novo `ui/theme/BarberTheme.kt`; novo `ui/shell/AppShell.kt` (+ `Destination`);
novos `screens/HojeScreen.kt`, `screens/AgendaScreen.kt`, `screens/ClientesScreen.kt`,
`screens/BarbeariaScreen.kt`, `screens/InstalacaoScreen.kt`; modifica `OperationalApp.kt`,
`AppNavigation.kt` (removido ou reduzido), `MainActivity.kt`/`AppEntry` (aplicar tema), `OnboardingPanel.kt`
(navegar por destino nomeado).
- Tema com os tokens do desenho mapeados num `lightColorScheme` + tipografia.
- `sealed interface Destination`: `Tab(MainTab)` com `enum MainTab { HOJE, AGENDA, CLIENTES, BARBEARIA }`,
  `Instalacao`, `InstalacaoItem(item: InstallItem)`; `enum InstallItem { ATIVACAO, CONVERSAS,
  MENSAGENS, SIMULADOR, FUNCIONAMENTO, ATUALIZACOES, COPIA, HISTORICO, AJUDA }`.
- Casca: NavigationBar com as 4 abas, pílula "Instalação" no topo direito, BackHandler pela regra do Foco 4.
- MOVER (sem redesenhar ainda) o conteúdo atual de cada destino para o arquivo da tela nova conforme o
  mapa do desenho; a Instalação lista os itens e abre os painéis existentes. O app tem de fazer TUDO o
  que fazia antes. Nenhum `tab = <número>` sobra.
- Teste Robolectric: cada aba e cada item da Instalação abre sem erro; voltar da Instalação volta à aba.

### Task 2 — Horários livres (função pura) (Gemini → Claude aplica e testa) — pode rodar junto da Task 1
`agenda/FreeSlots.kt` + `FreeSlotsTest.kt`: dados profissional, serviço (duração), dia, expediente,
folgas e agendamentos confirmados → lista de horários de início livres, usando a MESMA regra da reserva.

### Task 3 — Hoje (depois da 1)
`screens/HojeScreen.kt` no desenho `01-hoje.png`/`01b`: saudação por hora, aviso do robô (fonte única),
cartão escuro (atendimentos + previsto via `TodaySummary`), "Próximos" com destaque do próximo e
"em N min", botão Novo agendamento.

### Task 4 — Agenda, Novo agendamento, Remarcar/cancelar (depois da 1 e da 2)
`screens/AgendaScreen.kt`, `agenda/NovoAgendamentoScreen.kt`, `agenda/RemarcarSheet.kt` conforme
`02`, `03`, `04`. Usa as MESMAS funções de reserva/remarcação/cancelamento que existem hoje.

### Task 5 — Clientes e Barbearia (depois da 1)
`screens/ClientesScreen.kt` (`05`), `screens/BarbeariaScreen.kt` (`06`): busca, lista, cadastro;
serviços e equipe (abre o TeamSchedulePanel existente).

### Task 6 — Instalação (depois da 1)
`screens/InstalacaoScreen.kt` no desenho `07`: "Para o robô funcionar" com checagens reais,
seções Robô do WhatsApp / Este aparelho; "Tudo certo" resumindo o diagnóstico existente.

### Task 7 — Integração e prova
Suíte inteira + lint + build; emulador: captura de cada tela comparada com o PNG; conferir cada item
do inventário. Revisão Opus do SHA final (move fluxos de dados do cliente).

### Task 8 — Diretor
Conjunto contra as palavras do dono e o desenho aprovado.
