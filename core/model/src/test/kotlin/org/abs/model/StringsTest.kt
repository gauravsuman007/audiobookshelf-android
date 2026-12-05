package org.abs.model

import org.junit.Assert.assertEquals
import org.junit.Test

class StringsTest {
    private val t = Translations(mapOf("A" to "Hallo {0}", "B" to ""), mapOf("A" to "Hello {0}", "B" to "Bee"))
    @Test fun fallsBackAndSubstitutes() {
        assertEquals("Hallo x", t.get("A", "d", "x")); assertEquals("Bee", t.get("B", "d")); assertEquals("d", t.get("C", "d"))
    }
    @Test fun localeSelection() {
        val files = listOf("de", "en-us", "pt-br", "vi-vn", "zh-cn", "zh_Hant")
        assertEquals("pt-br", Translations.fileFor("pt-BR", files)); assertEquals("de", Translations.fileFor("de-AT", files))
        assertEquals("vi-vn", Translations.fileFor("vi", files)); assertEquals("zh_Hant", Translations.fileFor("zh-Hant", files))
        assertEquals("en-us", Translations.fileFor("xx", files))
    }
}
