# Jornada e navegação — plano aprovado

Objetivo: jornada por seleção e datas brasileiras; menu lateral; atalhos diários; login de entrada sem perder acesso offline.

- [x] Jornada: TeamSchedulePanel e ScheduleDraft, dias múltiplos, intervalo, folga por calendário, transação e validação; testes JVM.
- [x] Entrada: AppEntry com carregamento, login existente, opção explícita de acesso local; sessão válida abre área operacional. Sem alteração do protocolo de licença.
- [x] Navegação: menu lateral com todas as opções; Painel/Agenda/Conversas como atalhos; título da seção atual e retorno Android fecha menu.
- [x] Integração, revisão, testes unitários, lint, APK. Não rodar connectedDebugAndroidTest no celular de uso.
- [x] Entrega da versão e roteiro manual; registrar testes físicos como pendentes.

Arquivos: OperationalApp.kt integra jornada/menu; MainActivity.kt usa AppEntry; novos AppEntry.kt, AppNavigation.kt e componentes de jornada. Sem migração de banco. Não trocar IDs persistentes nem apagar registros existentes. AccountPanel reutilizado como login com modo de entrada, após autenticação navega automaticamente. Acesso local permite agenda/exportação quando offline/licença expirada. UI Material 3 existente sem dependência nova.

Validação visual física pendente; entrega somente em branch, sem instalação/merge/deploy por solicitação final do usuário. Consulte PROXIMO-PASSO.md.
