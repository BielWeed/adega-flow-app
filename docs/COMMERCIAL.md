# Oferta comercial inicial

> Valores e textos são configuráveis e exigem aprovação comercial/jurídica antes da venda.

**Documento do produto-alvo.** A aba Conta implementa autenticação, cache de licença e abertura de checkout, com testes contratuais locais. Ainda não está pronta para cobrança: faltam reconciliação comercial, licença no motor real e validação sandbox/física.

## Plano fundador

Preço inicial sugerido de **R$ 19,90/mês**, após teste grátis de sete dias iniciado na ativação real. A tela e o checkout devem mostrar preço, periodicidade, renovação, cancelamento e eventuais impostos sem ambiguidade. Uma licença cobre um estabelecimento em um dispositivo ativo; troca segue fluxo explícito.

Uma licença vitalícia pode ser oferecida separadamente, com preço a definir. “Vitalícia” refere-se ao direito de uso da versão/condições descritas na oferta, cuja redação e suporte precisam de revisão jurídica. Expiração ou inadimplência pausa automação, mas não apaga dados nem bloqueia exportação.

## Checkout

A aba Conta abre checkout externo em domínio HTTPS permitido do Mercado Pago. Nenhum dado de cartão ou segredo do provedor entra no APK; a licença vem de cache assinado, nunca de parâmetro de deep link. A configuração e validação real do fluxo, incluindo concessão de licença após pagamento, permanecem pendentes.

## Limites da preparação

Fixtures e ambiente local demonstram o contrato, não uma validação financeira real. Antes de cobrar, configurar credenciais sandbox, validar todos os estados e webhooks, obter credenciais de produção, concluir revisão jurídica e receber autorização explícita de publicação/cobrança.
