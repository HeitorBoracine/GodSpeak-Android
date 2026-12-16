package app.talktype

import org.junit.Assert.assertEquals
import org.junit.Test

class TextFixesTest {
    private val fillers = Fillers.parse(DEFAULT_FILLERS)
    private fun clean(s: String) = Fillers.remove(s, fillers)
    private fun fix(s: String, terms: String, level: Int = 1) = Vocab.apply(s, Vocab.parse(terms), level)

    @Test fun fillersInTheMiddle() {
        assertEquals("Então, eu acho que sim", clean("Então, hum, eu acho que sim"))
        assertEquals("eu acho que não", clean("eu acho que hum, não"))
        assertEquals("Eu acho que não", clean("Eu acho hum que não"))
    }

    @Test fun fillersAtTheEdges() {
        assertEquals("Eu acho.", clean("Eu acho hum."))
        assertEquals("Eu acho.", clean("Eu acho, hum."))
        assertEquals("Eu acho", clean("Eu acho ahn"))
        assertEquals("Eu acho que sim", clean("Hum, eu acho que sim"))
    }

    @Test fun fillerAfterSentenceKeepsCapitalization() {
        assertEquals("Ok. Então vamos.", clean("Ok. Hum, então vamos."))
        assertEquals("Ok. Vamos.", clean("Ok. Hum. Vamos."))
    }

    @Test fun realWordsAreUntouched() {
        assertEquals("Esse tipo de coisa, né?", clean("Esse tipo de coisa, né?"))
        assertEquals("Um humano alto", clean("Um humano alto"))
        assertEquals("Ele disse uhm que sim".replace("uhm ", ""), clean("Ele disse uhm que sim"))
    }

    @Test fun onlyFillerGivesEmpty() {
        assertEquals("", clean("Hum..."))
    }

    @Test fun vocabularyFixesSpellingAndCase() {
        assertEquals("Use o Claude Code agora", fix("Use o claude code agora", "Claude Code"))
        assertEquals("Fale com o Heitor", fix("Fale com o heitor", "Heitor"))
    }

    @Test fun vocabularyFixesSimilarWords() {
        assertEquals("Abra o Claude Code", fix("Abra o cloud code", "Claude Code", level = 1))
        assertEquals("Abra o Claude Code", fix("Abra o cloud code", "Claude Code", level = 2))
    }

    @Test fun conservativeDoesNotGuess() {
        assertEquals("Abra o cloud code", fix("Abra o cloud code", "Claude Code", level = 0))
    }

    @Test fun vocabularyDoesNotTouchUnrelatedWords() {
        assertEquals("Outra coisa qualquer", fix("Outra coisa qualquer", "Ultra"))
        assertEquals("Eu como pão", fix("Eu como pão", "Claude Code", level = 2))
    }

    @Test fun phraseNeedsAdjacentWords() {
        assertEquals("cloud, code", fix("cloud, code", "Claude Code", level = 2))
    }

    @Test fun contextAdjustEmptyAndSentenceEnd() {
        assertEquals("Olá mundo", ContextAdjust.prepare("olá mundo", "", "").full)
        assertEquals(" Olá mundo", ContextAdjust.prepare("Olá mundo", "Tudo bem.", "").full)
        assertEquals("Olá mundo", ContextAdjust.prepare("olá mundo", "Tudo bem. ", "").full)
        assertEquals("Item novo", ContextAdjust.prepare("item novo", "Linha um\n", "").full)
        assertEquals("Item novo", ContextAdjust.prepare("item novo", "- ", "").full)
        assertEquals("https://site.com", ContextAdjust.prepare("https://site.com", "", "").full)
    }

    @Test fun contextAdjustAfterCommaAndMidSentence() {
        assertEquals(" porém não deu", ContextAdjust.prepare("Porém não deu", "Eu tentei,", "").full)
        assertEquals("porém não deu", ContextAdjust.prepare("Porém não deu", "Eu tentei, ", "").full)
        assertEquals(" com leite", ContextAdjust.prepare("Com leite", "Café", "").full)
        assertEquals(" no sábado ", ContextAdjust.prepare("No sábado.", "Eu fui", "ao mercado").full)
        assertEquals("no sábado ", ContextAdjust.prepare("No sábado.", "Eu fui ", "ao mercado").full)
        assertEquals(" com leite", ContextAdjust.prepare("Com leite.", "Eu gosto de café", ".").full)
    }

    @Test fun contextAdjustPreservesAcronymsProperNounsAndAiChoice() {
        val terms = ContextAdjust.protectedTerms("Heitor, Hikvision", "god speak -> GodSpeak")
        assertEquals("API caiu", ContextAdjust.prepare("API caiu", "Acho que a ", "", protectedTerms = terms).full)
        assertEquals("GodSpeak funcionou", ContextAdjust.prepare("GodSpeak funcionou", "Aqui o ", "", protectedTerms = terms).full)
        assertEquals("Heitor chegou", ContextAdjust.prepare("Heitor chegou", "Acho que ", "", protectedTerms = terms).full)
        assertEquals("I think so", ContextAdjust.prepare("I think so", "Yes, ", "").full)
        // Quando a IA já recebeu o contexto, respeita a maiúscula escolhida por ela (ex.: nome próprio).
        assertEquals(" João veio", ContextAdjust.prepare("João veio", "Falei com ele,", "", aiUsedContext = true).full)
    }

    @Test fun contextAdjustDelimitersAndPunctuation() {
        assertEquals("entre parênteses", ContextAdjust.prepare("Entre parênteses", "Texto (", ")").full)
        assertEquals(", tudo bem?", ContextAdjust.prepare(", tudo bem?", "Olá", "").full)
        assertEquals("hoje", ContextAdjust.prepare("Hoje", "guarda-", "").full)
    }

    @Test fun newLineStartsWithCapitalEvenWhenAiChoseLowercase() {
        assertEquals("Olá, tudo bem?", ContextAdjust.prepare("olá, tudo bem?", "Boa tarde,\n\n", "", true).full)
        assertEquals(" olá, tudo bem?", ContextAdjust.prepare("olá, tudo bem?", "Boa tarde,", "", true).full)
    }
}
