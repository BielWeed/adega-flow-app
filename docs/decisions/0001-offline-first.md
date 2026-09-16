# ADR 0001 — Operação offline-first

**Status:** aceito

## Decisão

Agenda, clientes, disponibilidade, conversas e motor vivem no aparelho, em Room/SQLite. O servidor não participa da transição de cada mensagem.

## Consequências

Baixa latência e continuidade sem rede, com exigência de migrations, backup, concorrência local e recuperação robusta. Sincronização operacional multiaparelho fica fora do MVP.
