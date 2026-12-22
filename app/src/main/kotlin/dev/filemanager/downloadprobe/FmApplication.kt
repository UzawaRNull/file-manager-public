package dev.filemanager.downloadprobe

import android.app.Application

class FmApplication : Application() {
    @Volatile var visible=false
        set(value) {
            field = value
            if (!value && discovery.isInitialized()) index.background()
        }
    internal val watches = IndexWatchRegistry()
    private val discovery = lazy { FileIndex(this) }
    internal val index by discovery
    internal val stageAlerts by lazy { StageAlerts(this) }
    val repo: FileRepository by lazy { FileRepository(this) }
    val catalog: DeliveryCatalog by lazy { DeliveryCatalog(this, repo) }
    val operations: OperationEngine by lazy { OperationEngine(this, repo, catalog) }
    override fun onCreate() { super.onCreate(); instance = this }
    companion object { lateinit var instance: FmApplication; private set }
}
