# Lembretes, auditoria e bootstrap Android

Room8 adiciona lembretes e eventos de auditoria locais. Lembrete exige referência válida a agendamento confirmado futuro e prazo até seu início. Uma chave idempotente retorna o mesmo registro; payload divergente não reutiliza a chave. Encerramento é terminal. Cancelar/reagendar reserva cancela pendências associadas.

BookingStore grava auditoria na transação da reserva/cancelamento/reagendamento; falhas não deixam agenda sem o registro correspondente. Eventos não contêm mensagem, nome ou telefone. Histórico não é retroativo nem representa prova de entrega. Backup exporta os registros, mas restauração não os importa ou reativa. O operador acompanha lembretes na tela; não há promessa de alarme ou envio proativo de WhatsApp.

Hilt foi integrado no bootstrap Android conforme a decisão técnica solicitada. A Activity recebe AppDatabase do módulo singleton; AppDatabase.open mantém a instância compartilhada usada pelo serviço. O motor puro não depende de Hilt ou Android. A versão [Dagger/Hilt2.52](https://github.com/google/dagger/releases/tag/dagger-2.52) é uma release existente, com KSP mínimo1.9.24-1.0.20; o projeto usa2.0.21-1.0.28. O [setup oficial](https://dagger.dev/hilt/gradle-setup.html) orienta plugin, application e KSP. Compatibilidade deste projeto é medida pelo build, não uma alegação de que a versão é a mais recente.

Evidência de testes/migração/build e limites físicos constam de VALIDATION_2026-09-16.md.
