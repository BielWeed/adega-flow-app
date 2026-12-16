# Redesenho do painel do barbeiro — desenho aprovado

Status: **aprovado pelo dono em 16/12/2026** ("Aprovo o desenho").
Telas aprovadas: `docs/design/2026-12-redesenho/*.png` (FigCraft). Inventário de tudo que o app faz
hoje (lista de conferência): `docs/design/2026-12-redesenho/inventario-funcoes.md`.

## Por quê (palavras do dono, 16/12/2026)
"informação demais, tudo espalhado, não dá para entender nada... um barbeiro vai ficar perdido.
Tem que ser simples, simples e compreensível... uma coisa simples e que funciona." "Bota só o botão
de instalação, que aí aparece esses dados mais técnicos." "Design moderno, premium, clean,
minimalista." Um app só (não separar agenda e robô).

## Metas
- Dia a dia do barbeiro em 4 abas: **Hoje · Agenda · Clientes · Barbearia** (barra inferior).
- Tudo técnico num lugar só: botão-pílula **Instalação** (engrenagem) no canto superior direito
  das 4 abas. Fora da Instalação, nenhuma palavra técnica.
- "Novo agendamento" a um toque (botão grande em Hoje e Agenda; "+ Agendar" nos horários livres).
- Escolhas por toque (chips, horários livres), sem digitar data/hora.

## Não-metas e anti-metas
- **Nenhuma mudança no banco** (sem migration, sem coluna). Nenhuma biblioteca nova.
- **Nenhuma função some**: cada item do inventário ganha lugar (mapa abaixo). Sumir função que o
  barbeiro usa é falha mesmo que a tela fique bonita.
- Sem status "faltou"/"atendido" (o banco só tem CONFIRMED/CANCELLED): "já passou"/"veio" é deduzido
  pelo horário. Registrar falta é pedido futuro separado.
- Sem nome da barbearia (o banco não tem): saudação "Bom dia/Boa tarde/Boa noite".

## Visual (tokens)
Fundo #F7F5F1 · cartão #FFFFFF borda 1dp #E9E4DC sem sombra · texto #16181B · secundário #6B6760 ·
destaque (cobre) #B4532A com texto branco · destaque suave #F7E7DE/#7A3416 · cartão escuro do
resumo #1B1D20 (rótulos #B9B4AC, barra #D2703F) · chip selecionado #16181B/branco · divisória
#EFEAE2 · ok #2E8B57/#1E6B47 · cancelar #B3261E. Roboto (padrão). Título 28 bold, seção 18 bold,
número do resumo 56 bold (R$ 32 bold), nome 16 medium, secundário 13, rótulo 11–12 medium caixa alta
com espaçamento. Grade 8dp, margem 24. Cantos 16 (cartão/botão), pílula total, horário 12. Toque
≥48dp, botão principal 56 de altura. Ícones `Icons.Outlined/Rounded` (material-icons-extended já no
build). Material 3: NavigationBar, ExtendedFloatingActionButton, SegmentedButton, FilterChip,
ModalBottomSheet, Switch, Card.

## Mapa: destino antigo → lugar novo
| Antigo | Novo |
|---|---|
| Painel | Resumo, robô e próximos → **Hoje**. Teste de mensagens e fuso → **Instalação › Funcionamento**. Demonstração, exportar, restaurar, excluir → **Instalação › Cópia de segurança**. "Rever orientação inicial" → **Instalação › Ajuda** |
| Agenda | **Agenda** (dia/semana) + tela **Novo agendamento** + folha **Remarcar ou cancelar** |
| Serviços | **Barbearia › Serviços** |
| Equipe | **Barbearia › Equipe** (tocar no barbeiro abre dias/horários/folgas = TeamSchedulePanel) |
| Clientes | **Clientes** |
| Simulador | **Instalação › Testar o robô (sem WhatsApp)** |
| Ativação | **Instalação › Aparelho ativado** |
| Conversas | **Instalação › Conversas**; liga/desliga em **Instalação › Robô ligado**; aviso em **Hoje** |
| Saúde | **Instalação › Funcionamento** (resumo "Tudo certo" + lista atual) |
| Atualizações | **Instalação › Atualizações** |
| Configurações | **Instalação › Mensagens do robô** |
| Acompanhamento | **Instalação › Histórico e lembretes** |

## Decisões técnicas (minhas)
- **Robô ligado = uma fonte só**: a mesma que a tela de Conversas usa hoje (preferências do
  aparelho) + consentimento + licença válida; Hoje e Instalação leem a mesma função.
- "Previsto no dia" = soma do preço **atual** dos serviços dos agendamentos confirmados de hoje
  (`today/TodaySummary.kt`, já testado).
- Horários livres = função pura nova a partir de expediente, folgas e conflitos, usando a MESMA
  regra que a reserva já aplica (nunca oferecer horário que a reserva recusaria).
- Navegação por destino nomeado (não mais por índice numérico): todo `tab = N` e atalho por número
  do código atual é trocado.

## Abordagens consideradas
1. **Reescrever as telas sobre a mesma base de dados, em etapas** (escolhida): primeiro a casca
   (tema + navegação nova) hospedando o conteúdo atual já no lugar novo; depois cada tela redesenhada
   em arquivo próprio, em paralelo. O app funciona a cada etapa.
2. Reescrever tudo de uma vez: diff gigante, impossível de revisar, e o app fica quebrado no meio.
3. Só trocar cores e menu: não resolve "informação demais"; o dono pediu redesenho completo.
