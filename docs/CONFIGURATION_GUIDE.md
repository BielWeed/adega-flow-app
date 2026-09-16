# Tutorial de configuração da barbearia

**Versão atual de desenvolvimento:** a aba Conta implementa autenticação, cache de licença e abertura de checkout, testados por contratos locais. Precisa de build configurado e validação externa conforme `ACCOUNT_SETUP.md`. Reconciliação de pagamento e licença no motor de mensagens reais continuam pendentes; o roteiro comercial abaixo descreve o produto-alvo.

## Testar agora, sem fornecedor externo

1. Instale o APK debug. Em Painel, adicione os dados de demonstração (nomes identificados como DEMONSTRAÇÃO), ou cadastre serviços, profissionais, expediente e clientes.
2. Em Agenda, crie uma reserva manual usando cliente, profissional, serviço e data/horário dentro do expediente. Confira as visões diária, semanal e completa, cancelamento e reagendamento.
3. Em Simulador, selecione Cliente DEMONSTRAÇÃO e ative o simulador local. Envie `oi`, `demo-service`, `demo-professional`, uma data futura em `DD/MM/AAAA`, horário disponível em `HH:mm` e `confirmar`. Essa confirmação grava na agenda local; não envia nada ao WhatsApp.
4. Digite `agendamentos` para listar as reservas futuras do cliente selecionado. Use `cancelar ID` e depois `confirmar`, ou `reagendar ID`, nova data, novo horário e `confirmar`. Copie o identificador da lista. Um conflito mantém o agendamento original. `menu` abandona a ação; `voltar` permite rever a etapa antes de confirmar.
5. Digite `atendente` para suspender a conversa; use o controle explícito de retomada na tela. Pausa do simulador e consentimento do teste de WhatsApp são controles separados e identificados.
6. Exportação JSON, restauração e exclusão confirmada ficam no Painel. O arquivo inclui dados pessoais e respostas; guarde-o em local privado. Restaurar substitui catálogo e agenda, limpa sessões/respostas e mantém automação pausada. Formatos 2–4, até 5 MiB e 10 mil registros são aceitos; a exportação permanece completa acima desses limites e avisa que o arquivo não poderá ser restaurado nesta versão. Exporte os dados atuais antes de substituir.
7. Somente para teste físico autorizado, siga `PHYSICAL_TEST_PLAN.md`. O adaptador real responde exclusivamente `teste barber flow`; ainda não usa o motor de agendamento.

## Roteiro comercial planejado — ainda incompleto

1. **Conta e licença:** entre/cadastre-se, ative o estabelecimento e confira os sete dias sem inserir credenciais diretamente no app.
2. **Negócio:** informe nome, fuso (`America/Sao_Paulo` por padrão) e dados públicos usados nas respostas.
3. **Profissionais:** crie cada barbeiro, jornada, intervalos, folgas e bloqueios.
4. **Serviços:** informe nome, duração inteira e preço em reais; revise combinações com profissionais.
5. **Mensagens:** revise os textos determinísticos e o tempo de expiração. Não prometa horários antes da confirmação.
6. **WhatsApp Business:** instale/configure-o normalmente. No Barber Flow, leia o consentimento e abra a tela oficial de acesso às notificações. Autorize explicitamente e confirme o pacote no diagnóstico.
7. **Teste:** mantenha o bot pausado, use conversa fictícia e execute `PHYSICAL_TEST_PLAN.md`. Teste também transferência humana e retorno à automação.
8. **Operação:** faça backup/exportação inicial, ative o bot em horário acompanhado e saiba onde fica o botão de pausa.

## Checklist no estabelecimento

- [ ] Aparelho protegido, carregador/rede disponíveis e relógio/fuso corretos.
- [ ] Serviços, preços, durações, jornadas, intervalos e folgas revisados.
- [ ] Permissão e diagnóstico saudáveis; otimização de bateria avaliada conscientemente.
- [ ] Operadores treinados em pausa, atendimento humano e conflito manual.
- [ ] Testes de criação, consulta, cancelamento e reagendamento aprovados.
- [ ] Backup/exportação e contato de suporte conhecidos.
