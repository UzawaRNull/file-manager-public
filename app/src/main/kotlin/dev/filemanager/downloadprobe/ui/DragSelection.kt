package dev.filemanager.downloadprobe.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class DragRows(rows: List<List<String>>) {
    val cells = rows.associateBy { it.first() }
    val ids = rows.flatten()
    val index = ids.withIndex().associate { it.value to it.index }
    companion object { val Empty = DragRows(emptyList()) }
}

// Let each row handle the initial long press. Take over subsequent movement before
// lazy scrolling, rebuilding from the original set so reversing a drag is lossless.
internal fun Modifier.dragSelect(ui:UiController,state:LazyListState,rows:DragRows):Modifier=
    pointerInput(state,rows,ui.target){
        if(ui.target!=null)return@pointerInput
        val cells=rows.cells
        val ids=rows.ids
        val index=rows.index
        val edge=42.dp.toPx()
        fun hit(point:Offset):Int?{
            val visible=state.layoutInfo.visibleItemsInfo
            val row=visible.firstOrNull{point.y>=it.offset && point.y<it.offset+it.size} ?: return null
            val items=cells[row.key as? String] ?: return null
            val column=if(ui.grid)(point.x*3/size.width).toInt().coerceIn(0,items.lastIndex) else 0
            return index[items[column]]
        }
        coroutineScope {
            awaitEachGesture {
                val down=awaitFirstDown(false,PointerEventPass.Initial)
                val start=hit(down.position) ?: return@awaitEachGesture
                val previous=ui.selected
                var last=down.position
                var moving=false
                fun extend(){
                    val end=hit(last) ?: return
                    val range=ids.subList(minOf(start,end),maxOf(start,end)+1).toSet()
                    ui.selected=if(ids[start] in previous)previous-range else previous+range
                }
                val scroll=launch {
                    while(true){
                        delay(32)
                        if(!moving)continue
                        val speed=when{
                            last.y<edge -> -edge/4
                            last.y>size.height-edge -> edge/4
                            else -> continue
                        }
                        state.scrollBy(speed);extend()
                    }
                }
                try{
                    while(true){
                        val pointer=awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull{it.id==down.id} ?: break
                        if(!pointer.pressed)break
                        val delta=(pointer.position-down.position).getDistance()
                        if(!moving && delta>viewConfiguration.touchSlop){
                            if(pointer.uptimeMillis-down.uptimeMillis<viewConfiguration.longPressTimeoutMillis || !ui.selecting)break
                            moving=true
                        }
                        if(moving){
                            pointer.consume()
                            last=Offset(pointer.position.x,pointer.position.y.coerceIn(0f,(size.height-1).coerceAtLeast(0).toFloat()))
                            extend()
                        }
                    }
                }finally{scroll.cancel()}
            }
        }
    }
