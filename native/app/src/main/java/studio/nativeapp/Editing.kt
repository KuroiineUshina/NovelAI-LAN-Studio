package studio.nativeapp

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

@Composable fun AssetPicker(s:Studio, title:String="파일", select:(String)->Unit) {
    var gallery by remember{mutableStateOf(false)}
    var recents by remember{mutableStateOf(false)}
    val onSelect by rememberUpdatedState(select)
    fun add(uri:Uri){
        s.task{
            val id=s.db.importAsset(s.db.ctx.readImage(uri))
            onSelect(id)
            "이미지를 가져왔어요"
        }
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->if(uri!=null)add(uri)}
    Column{
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton({pick.launch("image/*")},Modifier.weight(1f),enabled=!s.busy,
                contentPadding=PaddingValues(8.dp)){Text(title)}
            OutlinedButton({gallery=true},Modifier.weight(1f),enabled=!s.busy,contentPadding=PaddingValues(8.dp)){Text("갤러리")}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton({recents=true},Modifier.weight(1f),enabled=!s.busy,contentPadding=PaddingValues(8.dp)){Text("최근 원본")}
            OutlinedButton({
                val uri=s.db.ctx.getSystemService(ClipboardManager::class.java).primaryClip?.let{
                    if(it.itemCount>0)it.getItemAt(0).uri else null
                }
                if(uri!=null)add(uri) else s.message="클립보드에 이미지가 없어요"
            },Modifier.weight(1f),enabled=!s.busy,contentPadding=PaddingValues(8.dp)){Text("붙여넣기")}
        }
    }
    if(recents)RecentDialog(s,onSelect){recents=false}
    if(gallery)Dialog(onDismissRequest={gallery=false}){
        Surface(shape=RoundedCornerShape(20.dp)){
            Column(Modifier.padding(14.dp)){
                Title("기기의 원본 선택")
                val images=s.entries.filter{it.kind=="image"&&s.db.file(it.id).exists()}.sortedByDescending{it.data.text("created")}
                if(images.isEmpty())Text("기기에 저장된 이미지가 없어요")
                LazyVerticalGrid(GridCells.Adaptive(112.dp),Modifier.weight(1f,fill=false),horizontalArrangement=Arrangement.spacedBy(6.dp),
                    verticalArrangement=Arrangement.spacedBy(6.dp)){
                    items(images,key={it.key}){e->
                        AsyncImage(s.db.file(e.id),e.name,Modifier.aspectRatio(.8f).clip(RoundedCornerShape(10.dp))
                            .clickable{gallery=false;s.task{onSelect(e.id);"이미지를 선택했어요"}},contentScale=ContentScale.Crop)
                    }
                }
                TextButton({gallery=false}){Text("닫기")}
            }
        }
    }
}

fun Studio.setSource(id:String,mode:String){
    val size=imageSize(db.asset(id).readBytes())
    chooseSource(id,size,mode)
}
@Composable fun SourcePanel(s:Studio){
    val editor=s.editor
    val id=editor.text("source")
    val mode=editor.text("mode")
    val session=s.brushSession
    var shareInput by remember{mutableStateOf(false)}
    CardSection("원본 이미지",if(id.isBlank())"파일, 갤러리 또는 클립보드" else editor.text("sourceW")+" × "+editor.text("sourceH")){
        AssetPicker(s){s.setSource(it,mode)}
        if(id.isNotEmpty()){
            val aspect=editor.optInt("sourceW",1).coerceAtLeast(1).toFloat()/editor.optInt("sourceH",1).coerceAtLeast(1)
            var state by remember(id){mutableStateOf("원본 읽는 중")}
            Box(Modifier.fillMaxWidth().height(198.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh,RoundedCornerShape(13.dp)),
                contentAlignment=Alignment.Center){
                Box(Modifier.aspectRatio(aspect).clip(RoundedCornerShape(10.dp))){
                    AsyncImage(s.db.asset(id),state,Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds,
                        onSuccess={state="편집 원본"},onError={state="원본을 다시 선택해요"})
                    if(mode=="inpaint" && editor.text("mask").isNotEmpty())
                        AsyncImage(s.db.asset(editor.text("mask")),"인페인트 영역",Modifier.fillMaxSize(),
                            contentScale=ContentScale.FillBounds,alpha=.55f)
                }
                if(state!="편집 원본")Note(state)
            }
            Row{
                if(mode=="inpaint")Button({
                    val params=s.draft.obj("parameters")
                    s.brushSession=BrushSession(id,params.optInt("width"),params.optInt("height"))
                },enabled=!s.busy){
                    Text(if(editor.text("mask").isEmpty())"마스크 그리기" else "마스크 수정")
                }
                TextButton({s.edit{d->for(k in listOf("source","sourceW","sourceH","mask","maskSource"))d.remove(k)}}){Text("원본 해제")}
            }
            if(s.link.linked && s.entries.none{it.kind=="image"&&it.id==id&&it.rev.isNotBlank()})
                OutlinedButton({shareInput=true},enabled=!s.busy){Text("PC에 편집 원본 복사")}
            if(shareInput)AlertDialog(onDismissRequest={shareInput=false},title={Text("PC에 원본을 복사할까요?")},
                text={Text("PC 편집 원본 목록에서 7일 동안 사용할 수 있어요. 이미지 생성을 요청하지 않아요.")},
                confirmButton={TextButton({
                    shareInput=false
                    s.task{
                        val peer=s.db.currentPeer()
                        synchronized(transferLock){peer.uploadAsset(s.db.asset(id))}
                        "PC에 편집 원본을 복사했어요"
                    }
                }){Text("복사")}},dismissButton={TextButton({shareInput=false}){Text("취소")}})
            if(mode=="inpaint")Note("칠한 영역만 다시 그려요.\n출력 경계는 8픽셀 단위로 맞춰요.")
        }
    }
    if(session!=null && session.source==id && id.isNotEmpty())MaskDialog(s,session){s.brushSession=null}
}

data class BrushPath(val erase:Boolean,val radius:Float,val points:List<Offset>)

fun drawStroke(canvas:android.graphics.Canvas,path:BrushPath){
    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        color=android.graphics.Color.WHITE
        strokeCap=Paint.Cap.ROUND
        strokeJoin=Paint.Join.ROUND
        strokeWidth=path.radius*2
        if(path.erase)xfermode=PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    val first=path.points.firstOrNull()?:return
    if(path.points.size==1)canvas.drawCircle(first.x,first.y,path.radius,paint)
    for(i in 1 until path.points.size){
        val a=path.points[i-1]
        val b=path.points[i]
        canvas.drawLine(a.x,a.y,b.x,b.y,paint)
    }
}

/** Keep vectors, not the full bitmap, across phone rotation and fold transitions. */
class BrushSession(val source:String,val width:Int,val height:Int){
    val clear=mutableStateOf(false)
    val erasing=mutableStateOf(false)
    val radius=mutableDoubleStateOf(32.0)
    val strokes=mutableStateListOf<BrushPath>()
    val redo=mutableStateListOf<BrushPath>()
}

@Composable fun MaskDialog(s:Studio,session:BrushSession,close:()->Unit){
    val id=session.source
    val maskId=s.editor.text("mask")
    val outputW=session.width
    val outputH=session.height
    val originalW=s.editor.optInt("sourceW",outputW).coerceIn(1,8192)
    val originalH=s.editor.optInt("sourceH",outputH).coerceIn(1,8192)
    val ratio=min(1.0,kotlin.math.sqrt(3145728.0/(originalW.toLong()*originalH)))
    val w=(originalW*ratio).roundToInt().coerceAtLeast(1)
    val h=(originalH*ratio).roundToInt().coerceAtLeast(1)
    if(!validSize(outputW,outputH)){
        AlertDialog(onDismissRequest=close,confirmButton={TextButton(close){Text("확인")}},title={Text("출력 크기를 먼저 조정하세요")})
        return
    }
    var clear by session.clear
    var erasing by session.erasing
    var radius by session.radius
    val strokes=session.strokes
    val redo=session.redo
    var version by remember{mutableIntStateOf(0)}
    val mask=remember(w,h){Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)}
    var sourceReady by remember(id){mutableStateOf(false)}
    var sourceError by remember(id){mutableStateOf(false)}
    var missing by remember(maskId){mutableStateOf(false)}
    val base by produceState<Bitmap?>(null,maskId){
        if(maskId.isNotBlank()){
            val previous=withContext(Dispatchers.IO){runCatching{decoded(s.db.asset(maskId).readBytes())}.getOrNull()}
            value=previous
            missing=previous==null
        }
    }
    fun repaint(){
        mask.eraseColor(0)
        val canvas=android.graphics.Canvas(mask)
        if(!clear)base?.let{canvas.drawBitmap(it,null,android.graphics.Rect(0,0,w,h),null)}
        for(stroke in strokes)drawStroke(canvas,stroke)
        version++
    }
    LaunchedEffect(base){repaint()}
    var exit by remember{mutableStateOf(false)}
    fun leave(){if(strokes.isNotEmpty()||clear)exit=true else close()}
    Dialog(onDismissRequest={leave()},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.safeDrawingPadding().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton({leave()}){Text("닫기")}
                    Text("마스크  "+outputW+" × "+outputH,Modifier.weight(1f))
                    Button({
                        val copy=mask.copy(Bitmap.Config.ARGB_8888,false)
                        close()
                        s.task{
                            val bytes=try{snapMask(copy.png(),outputW,outputH)}finally{copy.recycle()}
                            val asset=s.db.newAsset(bytes)
                            check(s.editor.text("source")==id){"원본이 변경되었어요"}
                            s.edit{it.put("mask",asset).put("maskSource",id)}
                            "마스크를 저장했어요"
                        }
                    },enabled=sourceReady && !s.busy && (strokes.isNotEmpty() || (!clear && base!=null))){Text("저장")}
                }
                if(missing)Note("저장한 마스크를 읽지 못했어요. 다시 그릴 수 있어요.")
                val drawArea:@Composable (Modifier)->Unit={box->
                    BoxWithConstraints(box.background(Color.Black),contentAlignment=Alignment.Center){
                        val width=min(maxWidth.value,maxHeight.value*w/h)
                        Box(Modifier.size(width.dp,(width*h/w).dp)){
                            AsyncImage(s.db.asset(id),if(sourceReady)"원본" else null,Modifier.fillMaxSize(),
                                contentScale=ContentScale.FillBounds,
                                onLoading={sourceReady=false;sourceError=false},
                                onSuccess={sourceReady=true;sourceError=false},
                                onError={sourceReady=false;sourceError=true})
                            if(!sourceReady)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                                if(sourceError)Text("원본을 열 수 없어요. 저장소를 확인해 주세요.",color=Color.White,modifier=Modifier.padding(12.dp))
                                else CircularProgressIndicator(color=Color.White)
                            }
                            val shown=remember(mask){mask.asImageBitmap()}
                            Canvas(Modifier.fillMaxSize().semantics{contentDescription="마스크"}){
                                if(version>0)drawImage(shown,dstSize=IntSize(size.width.roundToInt(),size.height.roundToInt()),
                                    colorFilter=androidx.compose.ui.graphics.ColorFilter.tint(Color(0xFFFF6484)),alpha=.72f)
                            }
                            if(sourceReady)Box(Modifier.fillMaxSize().pointerInput(erasing,radius){
                                fun translate(pos:Offset)=Offset(pos.x*w/size.width,pos.y*h/size.height)
                                awaitPointerEventScope{
                                    while(true){
                                        val touch=awaitPointerEvent().changes.firstOrNull{it.pressed}?:continue
                                        val start=translate(touch.position)
                                        val line=mutableListOf(start)
                                        val canvas=android.graphics.Canvas(mask)
                                        drawStroke(canvas,BrushPath(erasing,radius.toFloat(),listOf(start)))
                                        version++
                                        touch.consume()
                                        while(true){
                                            val event=awaitPointerEvent().changes.firstOrNull{it.id==touch.id}?:break
                                            if(!event.pressed)break
                                            val next=translate(event.position)
                                            drawStroke(canvas,BrushPath(erasing,radius.toFloat(),listOf(line.last(),next)))
                                            event.consume()
                                            line.add(next)
                                            version++
                                        }
                                        strokes.add(BrushPath(erasing,radius.toFloat(),line))
                                        redo.clear()
                                    }
                                }
                            })
                        }
                    }
                }
                val tools:@Composable ColumnScope.()->Unit={
                    Strip(listOf("브러시","지우개"),if(erasing)"지우개" else "브러시"){erasing=it=="지우개"}
                    Scale("반경  px",radius,2f..192f,1){radius=it}
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(3.dp)){
                        TextButton({redo.add(strokes.removeAt(strokes.lastIndex));repaint()},enabled=strokes.isNotEmpty()){Text("실행 취소")}
                        TextButton({strokes.add(redo.removeAt(redo.lastIndex));repaint()},enabled=redo.isNotEmpty()){Text("다시 실행")}
                        TextButton({clear=true;strokes.clear();redo.clear();repaint()}){Text("전체 지우기")}
                        TextButton({clear=false;strokes.clear();redo.clear();repaint()}){Text("저장본으로")}
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)){
                    val toolsWidth=(maxWidth*.41f).coerceIn(225.dp,345.dp)
                    val toolsHeight=maxHeight*.58f
                    if(maxWidth>=500.dp && maxHeight<390.dp){
                        Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            drawArea(Modifier.weight(1f).fillMaxHeight())
                            Column(Modifier.width(toolsWidth).verticalScroll(rememberScrollState()),
                                verticalArrangement=Arrangement.spacedBy(4.dp),content=tools)
                        }
                    }else{
                        Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)){
                            drawArea(Modifier.weight(1f).fillMaxWidth())
                            Column(Modifier.fillMaxWidth().heightIn(max=toolsHeight).verticalScroll(rememberScrollState()),
                                verticalArrangement=Arrangement.spacedBy(10.dp),content=tools)
                        }
                    }
                }
            }
        }
    }
    if(exit)AlertDialog(onDismissRequest={exit=false},title={Text("마스크 편집을 끝낼까요?")},
        text={Text("저장하지 않은 부분이 사라져요.")},
        confirmButton={TextButton({exit=false;close()}){Text("저장 없이 나가기")}},
        dismissButton={TextButton({exit=false}){Text("계속 그리기")}})
}

fun referenceSummary(e:JSONObject)=when(e.text("reference")){
    "precise"->"캐릭터  "+e.array("references").length()+" / 4"
    "vibe"->"바이브  "+e.array("vibes").length()+" / 16"
    else->"사용 안 함"
}

@Composable fun ReferencePanel(s:Studio,showAdd:Boolean=true){
    val e=s.editor
    val method=e.text("reference","none")
    val v5=s.draft.isV5()
    if(method=="none")return
    val vibe=method=="vibe"
    if(vibe && v5){Note("바이브를 쓰려면 V4.5 모델로 바꿔 주세요.");return}
    if(!vibe && v5 && e.text("mode")=="inpaint"){Note("V5 인페인트에서는 레퍼런스를 지원하지 않아요.");return}
    val field=if(vibe)"vibes" else "references"
    val items=e.array(field).objects()
    val limit=if(vibe)16 else 4
    if(vibe)Note("새 이미지, 모델, 정보량 조합을 처음 인코딩할 때 별도 Anlas가 사용돼요. 이후 기기 내 캐시를 써요.")
    if(showAdd && items.size<limit)AssetPicker(s,"레퍼런스 추가"){id->
        s.edit{obj->
            val rows=obj.array(field)
            if(rows.length()<limit)rows.put(JSONObject().put("asset_id",id)
                .put("strength",if(vibe)0.6 else 1.0).put("information_extracted",1.0)
                .put("kind","character&style").put("fidelity",1.0))
            obj.put(field,rows)
        }
    }
    items.forEachIndexed{i,row->
        fun update(k:String,v:Any)=s.edit{it.getJSONArray(field).getJSONObject(i).put(k,v)}
        HorizontalDivider()
        Row(verticalAlignment=Alignment.CenterVertically){
            AsyncImage(s.db.asset(row.getString("asset_id")),"레퍼런스",Modifier.size(84.dp))
            Text("  "+(i+1)+" / "+limit,Modifier.weight(1f))
            TextButton({s.edit{it.array(field).remove(i)}}){Text("제거")}
        }
        if(!vibe)Choice(linkedMapOf("character&style" to "인물과 스타일","character" to "인물",
            "style" to "스타일")+(if(v5)mapOf("costume" to "의상") else emptyMap()),row.text("kind")){update("kind",it)}
        Scale("강도",row.optDouble("strength",1.0),0f..(if(v5&&!vibe)5f else 1f)){update("strength",it)}
        if(vibe)Scale("추출 정보량",row.optDouble("information_extracted",1.0),0.01f..1f){update("information_extracted",it)}
        else if(!v5)Scale("충실도",row.optDouble("fidelity",1.0),0f..1f){update("fidelity",it)}
    }
}

@Composable fun DirectorPanel(s:Studio){
    val d=s.editor.obj("director")
    val tool=d.text("tool","emotion")
    fun update(k:String,v:Any)=s.edit{it.obj("director").put(k,v)}
    CardSection("디렉터 도구"){
        Choice(directorTools,tool){update("tool",it)}
        if(tool=="emotion"){
            Note("표정")
            for(group in emotions.entries.chunked(6))
                Choice(group.associate{it.key to it.value},d.text("emotion")){update("emotion",it)}
        }
        if(tool=="emotion"||tool=="colorize"){
            Field(if(tool=="emotion")"추가 태그" else "색상과 분위기",d.text("prompt"),2){update("prompt",it.take(2000))}
            Note("효과 강도")
            val levels=listOf("최대","강","중","약","더 약","최약")
            Chips(levels,levels[d.optInt("level",0).coerceIn(0,5)]){update("level",levels.indexOf(it))}
        }
    }
}

