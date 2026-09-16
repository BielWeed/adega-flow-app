# ADR 0005 — restauração local sem reativar mensagens antigas

O backup JSON contém catálogo, clientes, expediente, bloqueios, agenda e configuração de fuso. A exportação também inclui sessões e respostas para consulta, mas a restauração ignora seu conteúdo operacional. Importar uma outbox antiga poderia reenviar mensagens ou confirmar intenções que já não representam a agenda atual.

A restauração substitui integralmente os dados comerciais após confirmação explícita. Antes de escrever, valida identidade do aplicativo, formato de banco 2–4, tamanho de até 5 MiB, até 10 mil registros, tipos, IDs únicos, referências, fuso, intervalos e ausência de reservas confirmadas sobrepostas por profissional. Nomes de tabelas usados em SQL são constantes do aplicativo.

Exclusões e inserções fazem parte de uma única transação. Falha na validação não altera o banco; falha de inserção reverte toda a substituição. Agendamentos históricos mantêm seus intervalos mesmo se o serviço tiver mudado de duração ou o profissional estiver inativo. Não se reaplicam regras atuais de disponibilidade ao histórico.

Após sucesso, o simulador fica pausado e sessões, respostas pendentes, deduplicação e operações de reagendamento anteriores são eliminadas. A interface pausa o teste de notificações antes da leitura e remove seu consentimento após sucesso. Uma falha de importação pode deixar esse teste pausado, preservando os dados anteriores. Um envio externo já entregue ao Android não pode ser desfeito pela restauração.

O arquivo não é criptografado pelo aplicativo. O usuário escolhe o destino pelo seletor do Android e recebe aviso de que ele contém dados pessoais. Não é um backup de conta, licença ou credenciais. Backup em nuvem permanece fora deste incremento.
