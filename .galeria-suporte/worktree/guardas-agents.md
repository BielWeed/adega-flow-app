# Guardas de worktree (cole no AGENTS.md do projeto)

- Existe `<projeto>/.worktrees/estado.json`: antes de tocar em qualquer pasta
  `".worktrees/<algo>"`, leia o estado e a REGRA DE TRAVA em
  `.galeria-suporte/worktree/disciplina.md`.
- Só trabalhe dentro da worktree em que seu nome está travado como `agente`.
- Nunca edite, apague ou renomeie a pasta `.worktrees/<nome>` de outro agente.
- Nunca force push, `git branch -D`, `git worktree remove --force` ou
  `git reset --hard` em branch `wt/*` sem ordem expressa do dono.
- O merge de `wt/<nome>` para a branch principal exige: worktree limpa E
  confirmação do dono (ou ordem da central). Em dúvida, NÃO mescle.
- Atualize `<projeto>/PAINEL-Worktrees.md` ao criar, travar, liberar ou
  encerrar uma worktree (o comando `/worktrees` faz isso por você).
