package dev.filemanager.downloadprobe

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.BeforeClass

/** Also fail closed when a developer starts a test directly from Android Studio. */
abstract class IsolatedDeviceTest {
    companion object {
        @BeforeClass @JvmStatic
        fun requireTestEnvironment() {
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            check(target.packageName == "dev.filemanager.downloadprobe.qa" &&
                Build.HARDWARE in setOf("ranchu", "goldfish")) {
                "Use -PisolatedQa and the dedicated Android emulator"
            }
        }
    }
}
