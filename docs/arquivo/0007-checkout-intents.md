> Arquivado em 15/12/2026: o produto passou a venda única sem servidor (ver docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

# ADR 0007 — intenção de checkout antes do efeito externo

O backend grava uma intenção exclusiva por estabelecimento antes de pedir checkout ao Mercado Pago. Preço, moeda, email autenticado e retorno são controlados pelo servidor; o aplicativo envia somente plano e IDs. Repetir a chave devolve o estado persistido. Trocar chave, dispositivo ou plano não contorna uma intenção aberta.

Um POST com resultado incerto não é repetido: a documentação consultada não fundamenta idempotência automática para todas as rotas utilizadas. A intenção permanece creating/uncertain até conciliação privilegiada. Isso prefere interromper a tentativa a criar duas assinaturas. Recuperação automatizada continua pendente.

Trial vigente e checkout aberto são mutuamente exclusivos. Ambas as operações serializam no estabelecimento, com lock do perfil adquirido antes dele, incluindo o lock exigido pela chave estrangeira da intenção. Testes verificam ordem inversa, preservação de elegibilidade e concorrência real sem deadlock.

Ready significa link de checkout disponível, não pagamento confirmado. A autorização de uma assinatura não é prova de período pago. Nenhuma licença ou vinculação de webhook é criada por este endpoint; essa reconciliação é uma próxima implementação. Contrato, variáveis e limites estão em `contracts/CHECKOUT.md`.
