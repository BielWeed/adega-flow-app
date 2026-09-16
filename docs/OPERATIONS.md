# Operação, backup e atualização

## Continuidade

Estado de conversa, deduplicação e outbox do simulador são persistidos em Room. O teste real de notificações guarda pausa, consentimento e deduplicação separadamente; três falhas pausam esse teste. Após reinício, notificações dependem da permissão e das regras do Android, ainda sem validação física. Não existe retry automático implementado: envio com resultado incerto permanece sem repetição para evitar duplicação. Recuperação operacional integrada e backoff para falhas comprovadamente anteriores ao envio continuam pendentes.

## Backup e restauração

O backup local é versionado. Exporte para destino escolhido conscientemente pelo operador e proteja o arquivo, que contém dados pessoais. A restauração aceita formatos 2–4 com até 5 MiB e 10 mil registros, valida antes de gravar e substitui catálogo/agenda em uma transação. Sessões e respostas não são reativadas. Preserve uma exportação atual antes de substituir e confira a agenda antes de ativar novamente. Arquivos exportados acima dos limites continuam completos, mas a interface informa que esta versão não os restaura. Nunca edite o banco à mão.

## Atualização segura

Planejado, ainda não implementado: consultar metadados assinados via HTTPS e avisar sobre versão, notas, hash e URL permitida. Não há instalador automático. Atualmente a instalação é manual por APK/ADB, conforme `INSTALLATION.md`. Migrações Room são aplicadas ao abrir o banco; upgrades até versão 4 têm testes locais.

## Exportação diagnóstica

O painel apresenta diagnóstico redigido do teste de notificações. Um arquivo dedicado de diagnóstico sem dados pessoais ainda está pendente. A exportação JSON do Painel contém dados comerciais e respostas: **não deve ser tratada como diagnóstico anonimizado** nem enviada integralmente ao suporte.

## Limpeza

Use apenas scripts documentados que removam artefatos gerados. Backup, keystore, configuração do operador e bancos nunca devem ser alvos de limpeza automática.
