# Disciplina de worktrees da galeria

Uma worktree é uma pasta de trabalho separada do MESMO repositório, com branch
própria. Convenção obrigatória:

- Pasta da worktree: `<projeto>/.worktrees/<nome>/`
- Branch da worktree: `wt/<nome>`
- `.worktrees/` fica no `.gitignore` do projeto
- Estado compartilhado: `<projeto>/.worktrees/estado.json`

Regras de convivência:

1. Trabalhe SÓ dentro da SUA worktree. Nenhum arquivo fora dela durante o turno.
2. Commitar pequeno, sempre com mensagem clara: quem vier depois precisa entender.
3. Nunca mexa na worktree de outro agente, nem leia-modifique seus arquivos.
4. Nunca apague, renomeie ou force (`-D`, `--force`) branch `wt/*` de outro.
5. Nunca edite `estado.json` à mão além de travar/liberar a SUA entrada.
6. Antes de encerrar, a worktree precisa estar limpa (tudo commitado).
7. O merge para a branch principal só acontece com confirmação do dono.


# Regra de trava de worktree

Antes de começar a trabalhar em uma worktree, o agente ANUNCIA seu nome no
`estado.json`: muda o campo `agente` da worktree para o seu identificador e o
`status` para `"ocupada"`. Regras:

- Só trave uma worktree com `status: "livre"`.
- Worktree `ocupada` por OUTRO agente é intocável: escolha outro nome ou espere.
- O mesmo agente pode reafirmar a própria trava (é idempotente).
- Ao terminar o turno sem encerrar, LIBERE: `status: "livre"`, `agente: ""`.
- Nome do agente: texto curto, estável e único nesta sessão (padrão:
  `agente-da-sessao`).
- Gravação do `estado.json`: escreva em `estado.json.tmp` e depois renomeie por
  cima do arquivo (substituição atômica) para não corromper o estado.


# Fluxo verificador (um constrói, um confere)

Duas sessões na MESMA worktree, em turnos, antes de qualquer encerramento:

1. O agente construtor trava a worktree, trabalha e commita pequeno.
2. O agente construtor LIBERA a trava quando um lote está pronto para revisão.
3. O agente verificador TRAVA a worktree (mesmo procedimento do estado.json),
   revisa os commits (`git log`, `git diff` contra a branch base), roda os
   testes do projeto DENTRO da pasta da worktree e registra o resultado.
4. Se achou defeito: libera a trava de volta para o construtor com a lista de
   defeitos. O ciclo se repeta.
5. Encerrar a worktree SÓ depois de um lote verificado e com a pasta limpa.
Nenhum dos dois mescla sem a confirmação do dono.


# Fluxo enxame (N agentes na MESMA worktree)

Um único agente detém a TRAVA da worktree no `estado.json` (o representante
escolhido pela central). Os demais agentes NÃO aparecem no `estado.json`;
a divisão de trabalho é registrada pela central (ou pelo dono) como uma lista
de arquivos/pastas SEM sobreposição, por exemplo:

- `agente-a`: `src/entrada*`, `testes/test_entrada*`
- `agente-b`: `src/saida*`, `testes/test_saida*`

Regras extras do enxame:

1. Cada agente edita SOMENTE os arquivos da sua fatia; fatias não se cruzam.
2. Arquivos compartilhados obrigatórios (ex.: um índice que todo mundo altera)
   pertencem a UMA fatia só; os demais pedem a alteração ao dono da fatia.
3. Commits: agente da fatia comita a própria fatia; ou o representante comita
   tudo em lotes, sempre com mensagem dizendo que é trabalho do enxame.
4. Conflito de fatia na hora do merge é falha de divisão: pare e avise o dono,
   não resolva por conta própria sobrescrevendo o colega.
