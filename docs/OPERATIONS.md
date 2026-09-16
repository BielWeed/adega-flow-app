# Operação, backup e atualização

## Continuidade

Estado de conversa, deduplicação, vínculo operacional e outbox são persistidos em Room. Simulador e mensageria operacional têm controles separados; o modo real requer consentimento, cliente conferido e licença válida. Três falhas consecutivas pausam o modo e há limite persistente de 12 tentativas por conversa/minuto. Ausência comprovada de efeito admite até três tentativas com esperas de 1 e 5 segundos; resultado incerto nunca é repetido. Após reinício, recuperação exige nova notificação compatível e depende das regras do Android, ainda sem validação física. ADR0010/0011 descrevem snapshots, intervenção humana e limites de recuperação.

## Backup e restauração

O backup local é versionado. Exporte para destino escolhido conscientemente pelo operador e proteja o arquivo, que contém dados pessoais. A restauração aceita formatos 2–6 com até 5 MiB e 10 mil registros, valida antes de gravar e substitui catálogo/agenda em uma transação. Vínculos, sessões e respostas não são reativados. Preserve uma exportação atual antes de substituir e confira a agenda antes de ativar novamente. Arquivos exportados acima dos limites continuam completos, mas a interface informa que esta versão não os restaura. Nunca edite o banco à mão.

## Atualização segura

Planejado, ainda não implementado: consultar metadados assinados via HTTPS e avisar sobre versão, notas, hash e URL permitida. Não há instalador automático. Atualmente a instalação é manual por APK/ADB, conforme `INSTALLATION.md`. Migrações Room são aplicadas ao abrir o banco; upgrades até versão 6 têm testes locais.

## Exportação diagnóstica

A aba Saúde apresenta permissões, licença local, estado da automação e contagens da outbox, incluindo o simulador. “Salvar diagnóstico sem dados pessoais” grava somente versões, estados booleanos e contagens, sem conteúdo, nomes, telefones, identificadores ou tokens. O destino é escolhido pelo operador; nenhum upload é feito. A exportação JSON do Painel contém dados comerciais e respostas: **não deve ser tratada como diagnóstico anonimizado** nem enviada integralmente ao suporte.

## Limpeza

Use apenas scripts documentados que removam artefatos gerados. Backup, keystore, configuração do operador e bancos nunca devem ser alvos de limpeza automática.
