package app.talktype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTextTest {
    @Test
    fun shortTextIsOneBlock() {
        assertEquals(listOf("Olá. Tudo bem?"), FileText.blocks("Olá. Tudo bem?", 1800))
    }

    @Test
    fun paragraphsAreGroupedUpToTheLimit() {
        val p = "a".repeat(700)
        val blocks = FileText.blocks("$p\n\n$p\n\n$p", 1800)
        assertEquals(2, blocks.size)
        assertEquals("$p\n\n$p", blocks[0])
        assertEquals(p, blocks[1])
    }

    @Test
    fun hugeParagraphIsSplitAtSentences() {
        val sentence = "Esta é uma frase de tamanho razoável para o teste. "
        val text = sentence.repeat(200).trim()
        val blocks = FileText.blocks(text, 1800)
        assertTrue(blocks.size > 1)
        assertTrue(blocks.all { it.length <= 1800 + sentence.length })
        // Nada se perde nem se duplica.
        assertEquals(text, blocks.joinToString(" ").replace("\n\n", " "))
    }
}
