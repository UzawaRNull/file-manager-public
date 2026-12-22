package dev.filemanager.downloadprobe.ui

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import dev.filemanager.downloadprobe.*
import java.io.File
import java.security.MessageDigest

internal object Thumbnails {
    val dispatcher=kotlinx.coroutines.Dispatchers.IO.limitedParallelism(2)
    private val lock=Any()
    private var nextTrim=0L
    private fun render(context:Context,repo:FileRepository,file:FileEntry):Bitmap? {
        return when {
            file.mime.startsWith("image/")->{
                val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                repo.openRead(file.id).use{BitmapFactory.decodeStream(it,null,bounds)}
                var factor=1
                while(maxOf(bounds.outWidth,bounds.outHeight)/factor>320)factor*=2
                repo.openRead(file.id).use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=factor})}
            }
            file.mime=="application/pdf"->repo.openDescriptor(file.id).use{descriptor->
                PdfRenderer(descriptor).use{pdf->pdf.openPage(0).use{page->
                    val factor=180f/maxOf(page.width,page.height)
                    Bitmap.createBitmap(maxOf(1,(page.width*factor).toInt()),maxOf(1,(page.height*factor).toInt()),Bitmap.Config.ARGB_8888).apply{
                        eraseColor(Color.WHITE);page.render(this,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }}
            }
            file.mime.startsWith("video/")->repo.openDescriptor(file.id).use{fd->
                val media=MediaMetadataRetriever()
                try{media.setDataSource(fd.fileDescriptor);media.getScaledFrameAtTime(-1,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,240,240)}
                finally{media.release()}
            }
            file.name.endsWith(".apk",true) && file.id.startsWith("file:")->{
                val path=Uri.parse(file.id).path ?: return null
                val pm=context.packageManager
                val info=pm.getPackageArchiveInfo(path,0)?.applicationInfo ?: return null
                info.sourceDir=path;info.publicSourceDir=path
                val icon=info.loadIcon(pm)
                Bitmap.createBitmap(144,144,Bitmap.Config.ARGB_8888).apply{icon.setBounds(0,0,144,144);icon.draw(Canvas(this))}
            }
            else->null
        }
    }

    fun supports(file:FileEntry) = !file.isDirectory && (
        file.mime.startsWith("image/") || file.mime.startsWith("video/") ||
        file.mime=="application/pdf" || file.name.endsWith(".apk",true))

    fun load(context:Context,repo:FileRepository,file:FileEntry):Bitmap? {
        if(!supports(file))return null
        val dir=File(context.cacheDir,"缩略图").apply{mkdirs()}
        val key="${file.id}:${file.size}:${file.modified}"
        val digest=MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString(""){"%02x".format(it)}
        val target=File(dir,digest)
        synchronized(lock){
            if(target.isFile)BitmapFactory.decodeFile(target.path)?.let{target.setLastModified(System.currentTimeMillis());return it}
        }
        val bitmap=render(context,repo,file) ?: return null
        synchronized(lock){
            runCatching {
                target.outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
                val now=android.os.SystemClock.elapsedRealtime()
                if(now>=nextTrim){
                    val all=dir.listFiles().orEmpty().filter{it.isFile}.sortedBy{it.lastModified()}
                    var excess=all.sumOf{it.length()}-cacheLimit(dir.usableSpace)
                    for(old in all){
                        if(excess<=0)break
                        val size=old.length()
                        if(old.delete())excess-=size
                    }
                    nextTrim=now+30000
                }
            }
        }
        return bitmap
    }
}
