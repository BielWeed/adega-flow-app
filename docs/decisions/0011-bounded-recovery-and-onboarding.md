# ADR-0011 — Recuperação sem efeito e orientação inicial

Complementa ADR0010: resultado Unavailable pode ser recuperado com até três claims totais, esperas persistidas de 1 e 5 segundos e prazo de frescor de cinco minutos do snapshot. Essa classificação significa que o adaptador não disparou a ação Android. Failed, exceção, cancelamento ou estado UNCERTAIN nunca são repetidos.

Room v6 adiciona nextAttemptAt à outbox. Recuperar exige o mesmo vínculo/geração, última entrada correspondente à resposta e timestamp igual ao watermark persistido. Não é uma nova execução da máquina de estados. Se o processo morrer, somente uma nova notificação compatível permite recuperação; não há serviço escondido, PendingIntent em disco ou garantia de execução periódica. O consumidor espera no máximo duas pausas curtas, respeitando todos os gates a cada tentativa. Isso pode atrasar outra conversa em até seis segundos; a fila limitada pausa em sobrecarga.

O contrato MessagingAdapter reserva Unavailable para ausência comprovada de efeito. Adaptadores futuros devem usar Failed ou lançar quando o efeito puder ter acontecido. O envio aceito pelo Android continua sem recibo de entrega no WhatsApp.

Onboarding lê estados reais de catálogo, expediente, clientes, conta e notificações; não modifica esses estados. Sair para agenda local não ativa automação, inicia trial ou cria demonstração. A conclusão é persistida apenas por ação explícita e a orientação pode ser reaberta pelo Painel. Conta e licença permanecem opcionais para administração local.

Verificação local inclui limite/backoff, proibição de repetir falha incerta, recuperação após reabrir Room sem repetir transição, migrações legadas até v6 e quatro testes de prontidão do onboarding. Validação de interface e notificações físicas permanece pendente.
