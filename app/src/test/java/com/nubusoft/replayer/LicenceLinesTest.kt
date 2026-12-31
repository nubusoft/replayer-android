// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every source file says its licence and whose it is; `tools/spdx.py` adds the lines. */
class LicenceLinesTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }

    @Test fun `every source file says its licence`() {
        val files = root.walkTopDown().onEnter { it == root || !it.name.startsWith(".") && it.name !in NOT_OURS }
            .filter { it.isFile && (it.extension in KINDS || it.name == "Dockerfile") }.toList()
        assertTrue("the sources are there: ${files.size}", files.size > 250)
        val without = files.filterNot { file ->
            val top = file.useLines { it.take(4).toList() }.map { it.removePrefix("// ").removePrefix("# ") }
            val inside = file.name == "config.h"
            "SPDX-License-Identifier: GPL-3.0-or-later" + (if (inside) " OR LGPL-2.1-or-later" else "") in top && "Copyright the Replayer authors" in top
        }
        assertEquals(emptyList<String>(), without.map { it.relativeTo(root).path })
    }

    private companion object {
        val KINDS = setOf("kt", "kts", "rs", "c", "h", "sh", "py", "mk", "pro")
        /** What a build leaves. */
        val NOT_OURS = setOf("build", "target", "out")
    }
}
