package com.barberflow.app.adega.conversation

private const val PICTURE = "[\\x{1F000}-\\x{1FAFF}\\x{2300}-\\x{23FF}\\x{25A0}-\\x{27BF}\\x{2B00}-\\x{2BFF}]\\x{FE0F}?"
private val BULLETS = listOf(Regex("(?m)^$PICTURE (?=\\d+x )"), Regex("(?m)^➖ "))
private val LEADING = Regex("(?m)^(\\d️⃣ |🔟 |\\*\\d+\\.\\* )?(?!🔟)$PICTURE ")
private val TRAILING = Regex("(?m) $PICTURE$")

/**
 * A mensagem com emojis, comparada sem eles: para testar a frase. Os emojis em si são conferidos no roteiro (texto inteiro),
 * em ProductEmojiTest e na regra de um por linha (RobotTextNeverLooksLikeMediaTest).
 */
internal fun withoutPictures(text: String): String =
    TRAILING.replace(LEADING.replace(BULLETS.fold(text) { t, bullet -> bullet.replace(t, "• ") }) { it.groupValues[1] }, "")
