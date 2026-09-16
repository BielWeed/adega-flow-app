# Configuração, contagens consentidas e atualização manual

Room7 adiciona preferências e contagens separadas por fonte operacional/simulador. O coordenador carrega preferências dentro da transação e cria motor imutável por entrada; não há configuração mutável compartilhada. O mesmo commit grava evento, estado, reserva, métrica e outbox. Uma falha posterior reverte as contagens; deduplicação e pausas saem antes de contar.

O usuário pode editar saudação e prefixo de entrada inválida, sem remover instruções do fluxo determinístico. Timeout permitido de1a120minutos. Coleta desligada por padrão; revogação limpa métricas na mesma transação. Backup exporta registros, mas restauração não importa consentimento ou contagens e retorna preferências aos padrões.

Atualização usa manifesto assinado EC P-256/SHA256, chave pública separada e endereço HTTPS configurados no build. Sem canal real fornecido, a tela informa indisponibilidade. Chave/endereço inválidos impedem build; verificador exige pacote, versão, validade curta e link no mesmo host. Consulta explícita tem resposta limitada, sem redirects nem credenciais. Somente abre navegador após clique; o app não baixa/compara bytes APK. O Android verifica a assinatura da instalação. Publicação e chaves reais continuam sob controle do proprietário.

Limite de validade usa relógio local, sem alegação de relógio confiável online. Confirmação de assinatura/versão continua obrigatória. Resultados automatizados e limitações de ambiente constam de VALIDATION_2026-09-16.md.
