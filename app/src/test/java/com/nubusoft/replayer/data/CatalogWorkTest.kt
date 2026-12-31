// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import com.nubusoft.replayer.work.CatalogWork
import com.nubusoft.replayer.work.WorkAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogWorkTest {
    @Test fun switchOnEnqueues() = assertEquals(WorkAction.ENQUEUE, CatalogWork.action(true))
    @Test fun switchOffCancels() = assertEquals(WorkAction.CANCEL, CatalogWork.action(false))

    /** B443 */
    @Test fun openingUpdatesOnceADayHasPassed() {
        val now = 1_798_200_000_000
        val day = 24 * 60 * 60 * 1000L
        assertTrue("never updated", CatalogWork.due(0, now))
        assertTrue(CatalogWork.due(now - day, now))
        assertFalse(CatalogWork.due(now - day + 1, now))
        assertFalse(CatalogWork.due(now, now))
        assertTrue("the clock was set back", CatalogWork.due(now + 1, now))
    }
}
