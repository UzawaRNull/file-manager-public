package dev.filemanager.downloadprobe

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.filemanager.downloadprobe.ui.FileManagerApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var locateId by mutableStateOf<String?>(null)
    private var navigationJob: Job? = null
    // Retain consumption only across configuration changes; a fresh process must handle incoming locations.
    class NavigationState : ViewModel() { var consumed = false }
    private val navigationState by lazy { ViewModelProvider(this)[NavigationState::class.java] }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!navigationState.consumed) handleNavigation(intent)
        setContent { FileManagerApp(application as FmApplication, locateId) { locateId = null; navigationState.consumed = true } }
    }
    override fun onStart(){super.onStart();(application as FmApplication).visible=true}
    override fun onStop(){(application as FmApplication).visible=false;super.onStop()}
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        navigationState.consumed = false
        handleNavigation(intent)
    }
    private fun handleNavigation(incoming: Intent) {
        navigationJob?.cancel()
        // The launcher is exported. Only this installation's immutable notifications may mutate references.
        val trusted = incoming.getStringExtra("key")==actionKey()
        val originalId = incoming.getStringExtra("locate_id")?.takeIf { trusted || BuildConfig.DEBUG }
        val link = incoming.data?.takeIf { it.scheme == "fm-locate" && (trusted || it.authority=="monitor") }
        val token = link?.lastPathSegment
        navigationJob = lifecycleScope.launch {
            locateId = when {
                incoming.getBooleanExtra("open_tasks", false) -> "__tasks__"
                link?.authority in listOf("staging","stagedshare","stagedlocate","remove","clear") -> "__queue__:${link?.authority}:$token"
                link?.authority == "monitor" -> "__monitor__"
                link?.authority == "downloads" -> "__downloads__"
                link?.authority in listOf("stage","share") && token != null -> "__${link?.authority}__:$token"
                link?.authority == "file" && token != null -> withContext(Dispatchers.IO) {
                    // Notifications bind a versioned identity: an old path must never open a replacement file.
                    runCatching { (application as FmApplication).catalog.resolve(token) }.also { DownloadAlerts(this@MainActivity).dismiss(listOf(token)) }
                        .getOrElse { "__missing__:${originalId.orEmpty()}" }
                }
                else -> originalId
            }
        }
    }
}
