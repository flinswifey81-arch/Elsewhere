package com.example.phone

import android.content.Context
import android.media.session.MediaSession
import android.media.session.PlaybackState
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class PhoneMusicTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun linksRequireHttpsAndRejectUnsafeOrMalformedInputs() {
        assertEquals("https://open.spotify.com/playlist/demo?si=example",
            validatedPlaylistLink("  https://open.spotify.com/playlist/demo?si=example  "))
        assertEquals("https://music.youtube.com/playlist?list=demo",
            validatedPlaylistLink("https://music.youtube.com/playlist?list=demo"))
        listOf("", "javascript:alert(1)", "file:///sdcard/music", "intent://play",
            "http://example.com/list", "https://", "https://trusted.example@other.example/",
            "https://example.com:8080/list", "https://example.com/a b",
            "https://example.com/a\nb", "https://example.com/" + "a".repeat(2050)
        ).forEach { assertNull(it, validatedPlaylistLink(it)) }
        assertNull(newPhonePlaylist(" ", "https://example.com/list"))
        assertNull(newPhonePlaylist("a".repeat(101), "https://example.com/list"))
    }

    @Test fun worldsKeepIndependentPlaylistsAndVisibilityAcrossReopening() {
        val first = "race-world"
        val second = "hero-world"
        val solo = "story-only:sample"
        val race = requireNotNull(newPhonePlaylist("Race Night", "https://example.com/race"))
        val hero = requireNotNull(newPhonePlaylist("Agency playlist", "https://example.com/hero"))
        val store = PhoneMusicStore(context)
        assertEquals(PhoneMusicConfig(), store.read(first))
        store.write(first, PhoneMusicConfig(playlists = listOf(race), visible = false,
            controlsEnabled = true, sourcePackage = "example.player"))
        store.write(second, PhoneMusicConfig(playlists = listOf(hero)))
        val reopened = PhoneMusicStore(context)
        assertEquals(listOf(race), reopened.read(first).playlists)
        assertFalse(reopened.read(first).visible)
        assertEquals("example.player", reopened.read(first).sourcePackage)
        assertEquals(listOf(hero), reopened.read(second).playlists)
        assertEquals(PhoneMusicConfig(), reopened.read(solo))
        reopened.write(first, reopened.read(first).copy(visible = true, controlsEnabled = false))
        assertTrue(reopened.read(first).visible)
        assertNull(reopened.read(first).sourcePackage)
        assertEquals(listOf(race), reopened.read(first).playlists)
    }

    @Test fun inactiveOrUnapprovedBridgeNeverExposesMetadataOrSendsCommands() {
        val bridge = PhoneMediaBridge(context)
        assertEquals(PhoneMediaState(), bridge.snapshot(PhoneMusicConfig()))
        assertEquals(PhoneMediaState(), bridge.snapshot(PhoneMusicConfig(visible = false, controlsEnabled = true)))
        assertEquals(PhoneMediaState(), bridge.snapshot(PhoneMusicConfig(controlsEnabled = true)))
        val session = MediaSession(context, "phone-music-test")
        try {
            val now = PhoneNowPlaying(PhoneMediaSource("example.player", "Example"),
                session.sessionToken, "Sample", "Artist", false,
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_SKIP_TO_NEXT)
            assertTrue(now.supports(PhoneTransport.PLAY))
            assertTrue(now.supports(PhoneTransport.NEXT))
            assertFalse(now.supports(PhoneTransport.PAUSE))
            assertFalse(now.supports(PhoneTransport.PREVIOUS))
            assertFalse(bridge.send(PhoneMusicConfig(), now, PhoneTransport.PLAY))
            assertFalse(bridge.send(PhoneMusicConfig(controlsEnabled = true,
                sourcePackage = "another.player"), now, PhoneTransport.PLAY))
            assertFalse(bridge.send(PhoneMusicConfig(controlsEnabled = true,
                sourcePackage = "example.player"), now, PhoneTransport.PLAY))
        } finally {
            session.release()
        }
    }
}
