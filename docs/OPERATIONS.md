# Operação, backup e atualização

## Continuidade

Após reinício, o serviço só opera se a permissão continuar válida e as regras do Android permitirem. Estado de conversa, deduplicação e outbox devem sobreviver ao encerramento. Retry usa backoff limitado; erros repetidos abrem circuit breaker e pausam com diagnóstico.

## Backup e restauração

O backup local deve ser versionado e conter somente os dados declarados. Exporte para destino escolhido conscientemente pelo operador, proteja o arquivo e evite nuvem compartilhada. Para restaurar: pause o bot, preserve exportação atual, valide versão/integridade, restaure transacionalmente, reabra e confira contagens e agenda antes de ativar. Nunca edite o banco à mão.

## Atualização segura

O app pode consultar metadados assinados via HTTPS e avisar sobre versão, notas, hash e URL permitida; nunca baixa de origem arbitrária nem instala silenciosamente. O operador baixa, confere assinatura/hash e confirma a instalação pelo Android. Migrações são aplicadas antes da operação e devem ter teste de upgrade/rollback de aplicação (não downgrade destrutivo do banco).

## Exportação diagnóstica

Inclui versão, plataforma, estados, contadores e códigos de erro; exclui tokens, conteúdo integral e telefone completo. O usuário visualiza/consente antes de compartilhar.

## Limpeza

Use apenas scripts documentados que removam artefatos gerados. Backup, keystore, configuração do operador e bancos nunca devem ser alvos de limpeza automática.
