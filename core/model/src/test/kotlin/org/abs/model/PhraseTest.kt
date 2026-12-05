package org.abs.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PhraseTest {
    private val german = Translations(emptyMap(), emptyMap(), mapOf("Save" to "Speichern", "Empty" to "", "Add {0}" to "{0} dazu"))
    @Test fun translatesKnownPhrases() = assertEquals("Speichern", german.phrase("Save"))
    @Test fun keepsUnknownOrBlank() { assertEquals("Dune", german.phrase("Dune")); assertEquals("Empty", german.phrase("Empty")) }
    @Test fun fillsArguments() = assertEquals("2 dazu", german.phrase("Add {0}", 2))
}
