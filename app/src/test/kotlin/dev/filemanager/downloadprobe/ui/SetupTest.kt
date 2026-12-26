package dev.filemanager.downloadprobe.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SetupTest {
    @Test fun onlyNoAccessNeedsTheLongLabel() {
        for (mask in 0..7) {
            assertEquals(if(mask==0) "暂不授权，开始使用" else "开始使用",
                setupAction(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0))
        }
    }
}
