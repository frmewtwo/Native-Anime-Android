package dev.nativeanime.alpha

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EpisodeCatalogCacheTest {
    @Test
    fun rejectsLegacyRowsWithoutAnExtensionEpisodeIdentity() {
        val providers = listOf("fixture" to "Fixture")
        val payload = """{"provider":"fixture","single":false,"episodes":[
            {"key":"al-37-ep-1","number":1,"title":"Pilot","series":19,"legacyEpisode":45}
        ]}"""
        assertNull(ProviderCatalog.decodeEpisodeCatalog(payload, providers))
    }

    @Test
    fun sqliteRestoresEpisodeListAndRejectsDisabledProviderAndExpiredEntry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = StillDatabase.get(context)
        val providers = listOf("fixture" to "Fixture")
        val original = ProviderAnimeAvailability(
            PlaybackAvailabilityStatus.Available, "1 episode(s) ready via Fixture",
            episodes = listOf(ProviderEpisodeItem(
                key = "al-37-ep-1", number = 1, title = "Pilot", hasSub = true,
                extensionProviderId = "fixture", extensionProviderName = "Fixture",
                extensionEpisodeId = "pilot", isPlayableNatively = true,
            )),
            activeProviderId = "fixture", activeProviderName = "Fixture", hasEnabledExtensions = true,
            availableProviders = listOf("Fixture"),
        )
        val key = "test-${System.nanoTime()}"
        val savedAt = System.currentTimeMillis()
        database.writeEpisodeCatalog(key, savedAt, ProviderCatalog.encodeEpisodeCatalog(original))
        val payload = checkNotNull(database.readEpisodeCatalog(key, savedAt))
        assertEquals(original, ProviderCatalog.decodeEpisodeCatalog(payload, providers))
        assertNull(ProviderCatalog.decodeEpisodeCatalog(payload, emptyList()))
        assertNull(database.readEpisodeCatalog(key, savedAt + 1))
    }
}
