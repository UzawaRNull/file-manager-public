package dev.filemanager.downloadprobe.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun BrowserMenu(ui:UiController,expanded:Boolean,setExpanded:(Boolean)->Unit,showSheet:(String)->Unit) {
    val dir=ui.crumbs.lastOrNull()?.takeIf{ui.screen==Screen.FOLDERS && it.id==ui.parent}
    Box {
        GlyphButton(Glyph.More,"页面菜单"){setExpanded(true)}
        DropdownMenu(expanded,{setExpanded(false)},modifier=Modifier.width(244.dp),
            offset=if(ui.screen==Screen.HOME) DpOffset((-8).dp,(-6).dp) else DpOffset.Zero,
            shape=RoundedCornerShape(16.dp),containerColor=Palette.Canvas){
            @Composable fun item(label:String,enabled:Boolean=true,run:()->Unit){
                DropdownMenuItem(text={Text(label,fontSize=15.sp)},
                    contentPadding=if(ui.screen==Screen.HOME) PaddingValues(horizontal=20.dp) else MenuDefaults.DropdownMenuItemContentPadding,
                    enabled=enabled,onClick={setExpanded(false);run()})
            }
            if(ui.copied.isNotEmpty())item("取消复制"){ui.cancelCopy()}
            if(dir!=null){
                item("新建文件夹",dir.canWrite){showSheet("newFolder")}
                item("新建空文件",dir.canWrite){showSheet("newText")}
                item("多选"){ui.selecting=true}
                if(ui.inWorkspace)item("全部导出"){ui.prepareBackup()}
                item("排序方式"){showSheet("sort")}
                if(ui.app.repo.internal(dir.id))item(if(dir.id in ui.favorites)"取消收藏" else "添加到收藏夹"){ui.pin(dir.id)}
            }
            if(dir!=null || ui.screen==Screen.CATEGORY)item("切换视图"){
                ui.grid=!ui.grid
                ui.prefs.edit().putBoolean(if(ui.screen==Screen.CATEGORY)"grid:${ui.category}" else "grid",ui.grid).apply()
            }
            if(dir!=null)item("粘贴",ui.canPaste){ui.requestImport(paste=true)}
            if(dir!=null)DropdownMenuItem(
                text={Text("显示隐藏文件",fontSize=15.sp)},
                trailingIcon={Switch(ui.hidden,null)},
                onClick={setExpanded(false);ui.changeHidden(!ui.hidden)}
            )
            item("后台任务"){ui.go(Screen.TASKS)}
            if(!ui.inWorkspace){
                item("刷新"){ui.verifyFiles()}
                item("设置"){ui.go(Screen.SETTINGS)}
            }
        }
    }
}
