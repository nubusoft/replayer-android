// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.TitleCard
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HomePageTest {
    @Test fun `Home keeps a page only while its catalog is current`() {
        val repo = CatalogRepository(null, null, null)
        val replacement = CatalogRepository(null, null, null)
        val page = emptyList<TitleCard>()
        assertNull(homePage(repo, replacement, page))
        assertSame(page, homePage(repo, repo, page))
    }
}
