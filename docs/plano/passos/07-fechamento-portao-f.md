---
passo: 7
titulo: Fechamento do portão F — release candidato
arquitetura: bmad-method
estado: pendente
pedido: |
  Fechar o portão F do roadmap com as personas bmad-architect e bmad-dev: conferir que os
  passos 1-6 têm evidência registrada e estado honesto (CONCLUÍDO, CONCLUÍDO COM VALIDAÇÕES
  EXTERNAS PENDENTES ou BLOQUEADO), rodar a verificação completa (testes JVM, lint, build
  debug e assinado, testes de banco quando o stack estiver disponível), revisar o diff de
  segredos, e preparar o release candidato conforme `docs/DEFINITION_OF_DONE.md`. A integração
  da branch de trabalho à main depende de revisão dos históricos e autorização explícita do
  dono — perguntar antes de qualquer merge; sem autorização, o RC permanece na branch de
  trabalho com os bloqueios listados. Encerrar com documento de release candidato declarando o
  estado de cada frente (física, sandbox, assinatura, jurídico, piloto) sem inflar resultados.
  Concluído somente com todas as verificações verdes e o estado do RC declarado com evidência.
