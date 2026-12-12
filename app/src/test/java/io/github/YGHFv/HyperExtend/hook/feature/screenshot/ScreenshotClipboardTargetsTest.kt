/* Copyright (C) 2026 YGHFv; SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.YGHFv.HyperExtend.hook.feature.screenshot

import org.junit.Assert.*
import org.junit.Test

class ScreenshotClipboardTargetsTest {
    class HostContext
    class OldUtil {
        companion object {
            @JvmStatic fun o(context: HostContext) = true
            @JvmStatic fun p() = true
        }
    }
    class NewUtil {
        companion object {
            @JvmStatic fun o() = true
            @JvmStatic fun p(context: HostContext) = true
        }
    }
    class AmbiguousUtil {
        companion object {
            @JvmStatic fun o(context: HostContext) = true
            @JvmStatic fun p(context: HostContext) = true
        }
    }
    class InstanceUtil { fun p(context: HostContext) = true }
    class WrongReturn { companion object { @JvmStatic fun p(context: HostContext) = 1 } }

    @Test fun oldAndNewGatesExcludeUnrelatedNoArgumentMethods() {
        assertEquals("o", ScreenshotClipboardTargets.resolve(OldUtil::class.java, HostContext::class.java)?.name)
        assertEquals("p", ScreenshotClipboardTargets.resolve(NewUtil::class.java, HostContext::class.java)?.name)
    }

    @Test fun unknownAndAmbiguousSignaturesAreRejected() {
        for (type in listOf(AmbiguousUtil::class.java, InstanceUtil::class.java, WrongReturn::class.java)) {
            assertNull(ScreenshotClipboardTargets.resolve(type, HostContext::class.java))
        }
        assertNull(ScreenshotClipboardTargets.resolve(NewUtil::class.java, Any::class.java))
    }
}
