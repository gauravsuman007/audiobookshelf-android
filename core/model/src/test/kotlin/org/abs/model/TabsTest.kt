package org.abs.model

import org.junit.Test
import org.junit.Assert.assertEquals

class TabsTest {
    private val all = listOf("home", "library", "playlists")

    @Test fun everythingShowsByDefault() = assertEquals(all, visibleTabs(all, Settings().hiddenTabs))
    @Test fun hiddenTabsAreLeftOut() = assertEquals(listOf("home", "library"), visibleTabs(all, setOf("playlists", "add")))
    @Test fun hidingEveryTabShowsAll() = assertEquals(all, visibleTabs(all, all.toSet()))
}
