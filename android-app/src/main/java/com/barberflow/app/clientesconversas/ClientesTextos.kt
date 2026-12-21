package com.barberflow.app.clientesconversas

/**
 * Os textos fixos que o código PURO da tela Clientes com conversas usa (estado da conversa e modelo da lista), nas palavras da
 * Adega: a pessoa é cliente de PEDIDOS, e o "atendente" é a loja. A F2 do porte acrescenta aqui os textos de tela (folhas,
 * telas vazias, faixa de desfazer) e revisa estes; o que muda com o dado (nome, hora, contagem) é função, o resto é constante.
 * Hora é sempre "HH:mm", já formatada por quem chama.
 *
 * "Pediu atendimento" NÃO volta sozinho (D1 da Adega, conferido no código): o texto só promete hora quando a dona já respondeu.
 */
internal object ClientesTextos {
    // ---- Topo: contagem de cadastrados
    fun cadastrados(total: Int): String = when (total) {
        0 -> "NENHUM CADASTRADO"
        1 -> "1 CADASTRADO"
        else -> "$total CADASTRADOS"
    }

    // ---- Filtros e busca
    const val FILTRO_TODOS = "Todos"
    const val FILTRO_COM_VOCE = "Com você"
    const val FILTRO_BLOQUEADOS = "Bloqueados"
    fun resultadosEm(quantos: Int, filtro: String): String =
        if (quantos == 1) "1 resultado em $filtro" else "$quantos resultados em $filtro"

    // ---- Quem escreveu e não é cliente
    fun verTodosQueEscreveram(quantos: Int): String = "Ver todos que escreveram ($quantos)"

    /** [quando]: "há 5 min", "ontem", "em 28 nov". */
    fun escreveuNaoECliente(quando: String): String = "Escreveu $quando · não é cliente"

    // ---- Origem e data da linha do cliente
    const val ORIGEM_MANUAL = "Cadastrado por você"
    const val ORIGEM_ROBO = "Cadastrado pelo robô"
    const val ORIGEM_CONTATOS = "Trazido dos contatos"

    /** A data do último pedido, à direita do nome: "Pedido 28 nov". */
    fun pedido(data: String): String = "Pedido $data"

    // ---- Selos e linhas de estado
    const val COM_VOCE = "Com você"
    const val PEDIU_ATENDIMENTO = "Pediu atendimento"
    const val DUAS_CONVERSAS = "2 conversas neste cliente"
    const val VOCE_CORRIGIU = "Você corrigiu a conversa"
    const val VOCE_RESPONDEU = "Você respondeu"
    const val ROBO_NAO_ENTENDEU = "O robô não entendeu"
    const val BLOQUEADO = "Bloqueado"
    const val ROBO_DESLIGADO = "Robô desligado para todos"
    fun comVoceVolta(hora: String): String = "Com você · volta $hora"
    fun voltaSozinho(hora: String): String = "Volta sozinho às $hora"
    const val SO_VOLTA_QUANDO_DEVOLVER = "Só volta quando você devolver"
    const val RESOLVA_EM_CORRIGIR = "Resolva em Corrigir"

    /** Segunda linha com o robô desligado para todos. [nome] é o primeiro nome. */
    fun quandoLigarContinuaAte(nome: String, hora: String): String = "Quando ligar, $nome continua com você até $hora"
    fun quandoLigarContinuaAteDevolver(nome: String): String = "Quando ligar, $nome continua com você até você devolver"
    fun quandoLigarJaVolta(nome: String): String = "Quando ligar, $nome já volta ao robô"
}
