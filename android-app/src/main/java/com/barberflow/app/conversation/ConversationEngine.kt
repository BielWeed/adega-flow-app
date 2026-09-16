package com.barberflow.app.conversation

enum class Step { START, SERVICE, PROFESSIONAL, DATE, TIME, REVIEW, CONFIRMING, COMPLETE, HUMAN }
data class Session(val step: Step = Step.START, val service: String? = null, val professional: String? = null, val date: String? = null, val time: String? = null, val paused: Boolean = false)
data class Transition(val session: Session, val reply: String, val command: Command? = null)
sealed interface Command { data class ConfirmBooking(val service: String, val professional: String, val date: String, val time: String): Command }

/** Pure, persistent-state-friendly state machine: no Android or messaging dependency. */
class ConversationEngine {
    fun handle(current: Session, raw: String): Transition {
        val input = raw.trim().lowercase().replace(Regex("\\s+"), " ")
        if (current.paused || current.step == Step.HUMAN) return Transition(current, "")
        if (input in setOf("atendente", "falar com atendente")) return Transition(current.copy(step=Step.HUMAN), "Certo. Um atendente continuará por aqui.")
        if (input in setOf("reiniciar", "menu")) return menu(Session())
        if (input == "voltar") return back(current)
        if (input.isBlank()) return invalid(current)
        return when (current.step) {
            Step.START -> menu(current.copy(step=Step.SERVICE))
            Step.SERVICE -> selected(current.copy(step=Step.PROFESSIONAL, service=raw.trim()), "Escolha o profissional (ou digite qualquer):")
            Step.PROFESSIONAL -> selected(current.copy(step=Step.DATE, professional=raw.trim()), "Informe a data (DD/MM):")
            Step.DATE -> if (validDate(input)) selected(current.copy(step=Step.TIME, date=input), "Informe o horário (HH:mm):") else invalid(current)
            Step.TIME -> if (Regex("([01]\\d|2[0-3]):[0-5]\\d").matches(input)) selected(current.copy(step=Step.REVIEW, time=input), "Revise os dados e digite confirmar.") else invalid(current)
            Step.REVIEW -> if (input == "confirmar") {
                if (current.service.isNullOrBlank() || current.professional.isNullOrBlank() || current.date.isNullOrBlank() || current.time.isNullOrBlank()) return invalid(current)
                val command = Command.ConfirmBooking(current.service!!, current.professional!!, current.date!!, current.time!!)
                Transition(current.copy(step=Step.CONFIRMING), "", command)
            } else invalid(current)
            Step.CONFIRMING -> Transition(current, "")
            Step.COMPLETE -> Transition(current, "Este agendamento já foi confirmado. Digite menu para começar novamente.")
            Step.HUMAN -> Transition(current, "Atendimento humano ativo.")
        }
    }
    private fun validDate(input: String): Boolean {
        if (!Regex("\\d{2}/\\d{2}").matches(input)) return false
        return try {
            java.time.MonthDay.of(input.substring(3).toInt(), input.substring(0, 2).toInt())
            true
        } catch (_: java.time.DateTimeException) { false }
    }
    private fun menu(session: Session) = Transition(session.copy(step=Step.SERVICE), "Olá! Qual serviço você deseja?")
    private fun selected(session: Session, reply: String) = Transition(session, reply)
    private fun invalid(session: Session) = Transition(session, "Não entendi. Tente novamente, digite voltar ou atendente.")
    private fun back(session: Session): Transition {
        val step = when(session.step) { Step.SERVICE -> Step.START; Step.PROFESSIONAL -> Step.SERVICE; Step.DATE -> Step.PROFESSIONAL; Step.TIME -> Step.DATE; Step.REVIEW -> Step.TIME; else -> session.step }
        return Transition(session.copy(step=step), "Voltamos uma etapa. Continue por favor.")
    }
}
