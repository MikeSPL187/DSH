package com.dsh.runtime.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StaleProotProcessFilterTest {

    @Test
    fun matchesRealProotBinaryAndNodeHostEntrypointOnly() {
        assertTrue(isStaleHostProcessCmdline("/data/app/~~abc/app.dsh.mobile/lib/arm64/libproot.so -r /data/rootfs"))
        assertTrue(isStaleHostProcessCmdline("/usr/bin/node /usr/local/lib/node_modules/@deepseek-ai/dsh/lib/bin.js"))
        assertFalse(isStaleHostProcessCmdline("/data/app/lib/arm64/libproot-userland.so -r /tmp"))
        assertFalse(isStaleHostProcessCmdline("/system/bin/sh -c echo hello"))
    }
}
