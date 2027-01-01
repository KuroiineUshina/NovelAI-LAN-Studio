package studio.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

private val receiveLock=Any()
private const val INPUT_DAYS=7L*86400
fun Library.noteInput(id:String,w:Int,h:Int,remote:String?=null,now:Instant=Instant.now()){
    store("input/"+UUID.fromString(id),JSONObject().put("id",id).put("width",w).put("height",h)
        .put("pc",remote).put("created",now.toString()).toString())
}

fun Library.recentInputs():List<JSONObject> = readableDatabase.rawQuery(
    "SELECT v FROM checkpoints WHERE k LIKE 'input/%' ORDER BY rowid DESC",null
).use{cursor->
    buildList{
        while(cursor.moveToNext()){
            val row=JSONObject(cursor.getString(0))
            if(asset(row.getString("id")).isFile)add(row)
        }
    }
}

fun Library.expireInputs(now:Instant=Instant.now()){
    if(root !in volumes())return
    transaction{
        val editor=prefs.getString("editor",null).orEmpty()
        val queue=jobs().filter{it.active}.map{it.request.toString()}
        for(row in recentInputs()){
            val id=row.getString("id")
            if(Instant.parse(row.getString("created")).plusSeconds(INPUT_DAYS)>now)continue
            if(id in editor || queue.any{id in it})continue
            synchronized(transferLock){
                val file=File(root,scope+"assets/"+UUID.fromString(id)+".png")
                if(!file.exists() || (file.isFile && file.delete())){
                    writableDatabase.delete("checkpoints","k=?",arrayOf("input/"+id))
                }
            }
        }
    }
}

/** Only a tapped source is downloaded. Clipboard or EXIF reads never call this path. */
fun Library.receiveInput(peer:Peer,remote:String):String{
    val id=UUID.fromString(remote).toString()
    recentInputs().find{it.text("pc")==id}?.let{return it.getString("id")}
    val raw=File(ctx.cacheDir,scope+"pc-input-"+id)
    synchronized(receiveLock){
        try{
            peer.downloadInput(id,raw)
            return importAsset(raw.inputStream().limited(20*1024*1024),id)
        }finally{raw.delete()}
    }
}

@Composable private fun PcThumbnail(peer:Peer,id:String){
    val content by produceState<ByteArray?>(null,peer,id){
        try{value=withContext(Dispatchers.IO){peer.inputThumbnail(id)}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){value=null}
    }
    if(content!=null)AsyncImage(content,"PC 편집 원본",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    else StudioIcon(2)
}

@Composable fun RecentDialog(s:Studio,choose:(String)->Unit,close:()->Unit){
    var pc by remember{mutableStateOf(false)}
    var link by remember{mutableStateOf<Peer?>(null)}
    val db=s.db
    val linked=s.link.linked
    var rows by remember{mutableStateOf<List<JSONObject>?>(null)}
    var error by remember{mutableStateOf("")}
    var reload by remember{mutableIntStateOf(0)}
    LaunchedEffect(pc,reload){
        rows=null
        error=""
        try{
            if(pc){
                val peer=withContext(Dispatchers.IO){db.currentPeer()}
                link=peer
                rows=withContext(Dispatchers.IO){peer.json("/api/uploads").array("items").objects()}
            }else rows=withContext(Dispatchers.IO){db.recentInputs()}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error="PC 연결과 기기 승인을 확인해 주세요"}
    }
    Dialog(onDismissRequest=close){
        Surface(shape=RoundedCornerShape(22.dp)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Title("최근 편집 원본")
                if(linked)Strip(listOf("이 기기","PC"),if(pc)"PC" else "이 기기"){pc=it=="PC"}
                Note(if(pc)"고른 원본만 이 기기로 복사해요." else "가져온 원본은 7일간 보관해요. 편집과 대기열에서 사용 중인 파일은 유지해요.")
                if(error.isNotEmpty()){
                    Note(error)
                    TextButton({reload++}){Text("다시 확인")}
                }else if(rows==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                else if(rows!!.isEmpty())Note("최근에 가져온 편집 원본이 없어요.")
                val saved=rows.orEmpty()
                LazyVerticalGrid(GridCells.Adaptive(112.dp),Modifier.weight(1f,fill=false),
                    horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    items(saved,key={it.getString("id")}){r->
                        val id=r.getString("id")
                        val peer=link
                        Surface(onClick={
                            val remote=pc
                            close()
                            s.task{
                                val asset=if(remote)db.receiveInput(checkNotNull(peer),id) else id
                                choose(asset)
                                "편집 원본을 선택했어요"
                            }
                        },enabled=!s.busy,shape=RoundedCornerShape(15.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh){
                            Column{
                                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center){
                                    if(pc&&peer!=null)PcThumbnail(peer,id)
                                    else if(!pc)AsyncImage(db.asset(id),"기기 편집 원본",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                                }
                                Box(Modifier.padding(9.dp)){Note(r.text("width")+" × "+r.text("height"))}
                            }
                        }
                    }
                }
                TextButton(close){Text("닫기")}
            }
        }
    }
}

