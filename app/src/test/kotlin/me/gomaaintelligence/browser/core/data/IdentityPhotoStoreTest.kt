package me.gomaaintelligence.browser.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class IdentityPhotoStoreTest {

    @Test
    fun scaledDimensionsCapsLongestSide() {
        assertEquals(512 to 256, IdentityPhotoStore.scaledDimensions(2048, 1024))
        assertEquals(256 to 512, IdentityPhotoStore.scaledDimensions(1024, 2048))
        assertEquals(300 to 200, IdentityPhotoStore.scaledDimensions(300, 200))
        assertEquals(512 to 512, IdentityPhotoStore.scaledDimensions(512, 512))
    }

    @Test
    fun photoFileNameSanitisesSessionId() {
        assertEquals(
            "abc-123_def.jpg",
            IdentityPhotoStore.photoFileName("abc-123_def")
        )
        assertEquals(
            "etcpasswd.jpg",
            IdentityPhotoStore.photoFileName("../../etc/passwd")
        )
    }
}
