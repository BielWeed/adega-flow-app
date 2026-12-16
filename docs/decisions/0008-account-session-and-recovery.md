# 0008 — Conta protegida e recuperação da identidade

Status: substituído em 15/12/2026 pela venda única sem servidor (docs/superpowers/specs/2026-12-15-ativacao-offline-design.md).

Usamos um cliente REST pequeno com transporte substituível para Supabase Auth e funções privilegiadas. Configuração pública é explícita no build. O Gradle rejeita chaves Supabase que não sejam publishable e incorpora somente SPKI público EC P-256 canonicalizado para licença.

Sessão, identidade e cache são um registro cifrado AES-GCM, com chave do Android Keystore e arquivo fora de backup. A publicação é confirmada depois de `AtomicFile.finishWrite`, pois essa API pode apenas registrar erros. Falha impede autorização. Senha não é persistida e logs não recebem payload de conta.

O controlador serializa mutações e persiste antes de publicar estado em memória. Pedidos de cadastro e checkout mantêm chave após resultado incerto. Recuperação por conta + hash da instalação retorna a identidade anterior; não inicia trial e não reativa aparelho revogado. Cadastro ambíguo exige correção no servidor.

Cache finito usa relógio monotônico no mesmo boot e exige consulta após reinício. Vitalícia válida funciona offline após reinício, sujeita a consulta online de revogação. Resposta definitiva de ausência de licença remove cache; indisponibilidade temporária preserva autorização ainda válida. Esse desenho não oferece resistência absoluta em aparelho comprometido.

O diagnóstico técnico de notificações continua independente. A autorização do controlador será obrigatória quando o motor operacional for conectado ao adaptador real. Nenhuma alegação de automação comercial completa decorre deste incremento.
