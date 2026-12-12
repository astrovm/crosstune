package com.astrovm.crosstune

import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LicenseCacheOwnerTest {
    @Test
    fun twoOpenPagesShareTheirTextsUntilBothLeave() {
        val first = LicenseCacheOwner()
        val second = LicenseCacheOwner()
        try {
            first.enter()
            val shared = checkNotNull(first.cache)
            second.enter()
            assertSame(shared, second.cache)
            first.leave()
            assertNull(first.cache)
            assertSame(shared, second.cache)
            second.leave()
            first.enter()
            assertNotSame(shared, checkNotNull(first.cache))
        } finally {
            first.leave()
            second.leave()
        }
    }
}
