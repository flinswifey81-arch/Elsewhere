package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class PhoneAppearanceTest {
    @Test fun appearanceSurvivesReopeningAndBelongsToStablePersonaId() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = "persona-a"
        val second = "persona-b"
        val rose = PhoneLook(PhoneMode.LIGHT, PhoneWallpaper.SUNSET, 0xFF334455)
        PhoneAppearanceStore(context).write(first, rose)
        val reopened = PhoneAppearanceStore(context)
        assertEquals(rose, reopened.read(first))
        assertEquals(PhoneLook(), reopened.read(second))
        reopened.write(second, PhoneLook(PhoneMode.SYSTEM, PhoneWallpaper.GARDEN))
        assertEquals(rose, reopened.read(first))
        reopened.write(first, PhoneLook())
        assertEquals(PhoneWallpaper.GARDEN, reopened.read(second).wallpaper)
    }
}
