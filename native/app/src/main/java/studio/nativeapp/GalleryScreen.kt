package studio.nativeapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlin.math.abs

@Composable private fun BoxScope.GalleryThumbnail(file:java.io.File,name:String){
    key(file){
        var loading by remember{mutableStateOf(true)}
        var failed by remember{mutableStateOf(false)}
        AsyncImage(file,name,Modifier.fillMaxSize(),contentScale=ContentScale.Crop,
            onLoading={loading=true;failed=false},
            onSuccess={loading=false;failed=false},
            onError={loading=false;failed=true})
        if(loading)CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp)
            .semantics{contentDescription="사진 불러오는 중"},strokeWidth=2.dp)
        else if(failed)Column(Modifier.align(Alignment.Center).padding(10.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(7.dp)){
            StudioIcon(2)
            Note("사진을 열 수 없어요")
        }
    }
}

@Composable private fun RemoveFilter(label:String,remove:()->Unit){
    InputChip(selected=true,onClick=remove,label={
        Text(label,maxLines=1,modifier=Modifier.widthIn(max=190.dp),overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    },trailingIcon={Text("×",Modifier.semantics{contentDescription=label+" 필터 해제"})})
}

@Composable fun Gallery(s:Studio){
    val savePhoto=rememberPhotoSave(s)
    var folder by rememberSaveable{mutableStateOf("전체")}
    var category by rememberSaveable{mutableStateOf("모두")}
    var query by rememberSaveable{mutableStateOf("")}
    var tags by rememberSaveable{mutableStateOf(listOf<String>())}
    var selected by rememberSaveable{mutableStateOf<String?>(null)}
    var filters by rememberSaveable{mutableStateOf(false)}
    var export by remember{mutableStateOf(listOf<Entry>())}
    val exportAs=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        val list=export
        export=emptyList()
        if(uri!=null && list.isNotEmpty())s.task{
            checkNotNull(s.db.ctx.contentResolver.openOutputStream(uri,"wt")).use{s.db.exportFavorites(list,it)}
            "즐겨찾기 "+list.size+"장 내보내기 완료"
        }
    }
    val rows=remember(s.entries,folder,category){
        s.entries.filter{it.matches(folder,category,"",emptySet())}.sortedByDescending{it.data.text("created")}
    }
    val tagList=remember(rows){rows.flatMap{it.tags()}.groupingBy{it}.eachCount().toList().sortedByDescending{it.second}}
    val images=remember(rows,query,tags){
        val selectedTags=tags.toSet()
        rows.filter{it.matches(folder,category,query,selectedTags)}
    }
    val filtering=tags.isNotEmpty() || query.isNotBlank() || category!="모두"
    fun reset(){query="";tags=emptyList();category="모두"}
    val grid=rememberLazyGridState()
    LaunchedEffect(folder,category,query,tags,filters){grid.scrollToItem(0)}
    BoxWithConstraints(Modifier.fillMaxSize()){
        val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale
        val wide=maxWidth.value/scale>=574f
        val short=maxHeight.value/scale<180f
        val gap=if(maxHeight<460.dp)4.dp else 8.dp
        val tabs:@Composable ()->Unit={
            Strip(listOf("전체","임시","즐겨찾기"),folder){folder=it;tags=emptyList()}
        }
        val actions:@Composable RowScope.()->Unit={
            Note(images.size.toString()+"장")
            if(!wide)Spacer(Modifier.weight(1f))
            if(filtering)TextButton({reset()}){Text("초기화")}
            OutlinedButton({filters=!filters},contentPadding=PaddingValues(horizontal=15.dp)){
                Text(if(filters)"접기" else "필터")
                Spacer(Modifier.width(7.dp))
                Chevron(filters,ink=MaterialTheme.colorScheme.primary)
            }
        }
        val bar:@Composable ()->Unit={
            if(wide){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Box(Modifier.weight(1f)){tabs()}
                    actions()
                }
            }else{
                Column(verticalArrangement=Arrangement.spacedBy(gap)){
                    tabs()
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        actions()
                    }
                }
            }
        }
        val search:@Composable ()->Unit={Field("태그, 인물, 묘사, 시드 검색",query){query=it}}
        val categories:@Composable ()->Unit={Chips(listOf("모두","일반","NSFW"),category){category=it;tags=emptyList()}}
        Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(gap)){
            if(!short)bar()
            LazyVerticalGrid(GridCells.Adaptive(143.dp),state=grid,verticalArrangement=Arrangement.spacedBy(gap),
                horizontalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=18.dp)){
                // Filter rows share the grid's scroll range. They remain reachable when
                // the IME, large fonts or a landscape window reduce the available height.
                if(short || filtering || filters || folder=="즐겨찾기" || images.isEmpty()){
                    item(key="gallery-controls",span={GridItemSpan(maxLineSpan)}){
                        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(gap)){
                            if(short)bar()
                            if(filtering&&!filters){
                                LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                    if(query.isNotBlank())item{RemoveFilter(query){query=""}}
                                    if(category!="모두")item{RemoveFilter(category){category="모두"}}
                                    rowItems(tags,key={it}){name->RemoveFilter("#"+name){tags=tags-name}}
                                }
                            }
                            if(filters){
                                if(wide)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                    Box(Modifier.weight(1f)){search()}
                                    Box(Modifier.width((255*scale).dp)){categories()}
                                }else{
                                    search()
                                    categories()
                                }
                                if(tagList.isNotEmpty()||tags.isNotEmpty()){
                                    Note(if(tags.size>1)"선택한 태그가 모두 있는 이미지만 표시해요" else "태그를 여러 개 선택할 수 있어요")
                                    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                        rowItems((tags+tagList.map{it.first}).distinct(),key={it}){name->
                                            FilterChip(name in tags,{tags=if(name in tags)tags-name else tags+name},{Text("#"+name)})
                                        }
                                    }
                                }
                            }
                            if(folder=="즐겨찾기"){
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                                    TextButton({
                                        if(images.any{!s.db.file(it.id).isFile})s.message="내보내기 전에 원본을 모두 받아 주세요"
                                        else{export=images;exportAs.launch("lan-studio-favorites.zip")}
                                    },enabled=images.isNotEmpty()&&!s.busy){Text("표시한 항목 ZIP 내보내기")}
                                }
                            }
                            if(images.isEmpty()){
                                Note(if(rows.isEmpty())"아직 이 보관함에 이미지가 없어요" else "검색어와 선택한 태그를 확인하세요")
                                OutlinedButton({s.tab=3}){Text("동기화 열기")}
                            }
                        }
                    }
                }
                items(images,key={it.key}){e->
                    Card(onClick={selected=e.key},modifier=Modifier.animateItem()){
                        Box(Modifier.fillMaxWidth().aspectRatio(.8f).background(MaterialTheme.colorScheme.surfaceVariant)){
                            val file=s.db.file(e.id)
                            if(file.isFile)GalleryThumbnail(file,e.name)
                            else if(s.db.previewFile(e.id).isFile){
                                GalleryThumbnail(s.db.previewFile(e.id),e.name)
                                Text("미리보기",Modifier.align(Alignment.BottomEnd).padding(7.dp).clip(RoundedCornerShape(6.dp))
                                    .background(Color.Black.copy(.74f)).padding(horizontal=7.dp,vertical=4.dp),
                                    color=Color.White,style=MaterialTheme.typography.labelSmall)
                            }else Text("원본 받기",Modifier.align(Alignment.Center))
                            val star=e.data.optBoolean("favorite")
                            IconButton({s.togglePhotoFavorite(e)},enabled=!s.busy&&e.conflict.isEmpty(),
                                modifier=Modifier.align(Alignment.TopEnd).padding(3.dp).semantics{
                                    contentDescription=if(star)"즐겨찾기 해제" else "즐겨찾기에 추가"
                                }){
                                Box(Modifier.size(35.dp).clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(.58f)),
                                    contentAlignment=Alignment.Center){
                                    Text(if(star)"★" else "☆",color=if(star)Color(0xFFFFD37D) else Color.White,
                                        style=MaterialTheme.typography.titleLarge)
                                }
                            }
                            if(e.data.optBoolean("nsfw"))Text("NSFW",Modifier.align(Alignment.BottomStart)
                                .padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(.7f)).padding(4.dp),
                                color=Color.White,style=MaterialTheme.typography.labelSmall)
                        }
                        Column(Modifier.padding(10.dp)){
                            Text(e.tags().take(3).joinToString("  "){"#"+it}.ifBlank{e.name.ifBlank{modes[e.data.text("mode")].orEmpty()}},maxLines=1)
                            Note(when{e.conflict.isNotEmpty()->"충돌 확인 필요";e.pending->"동기화 대기";else->localStamp(e.data.text("created"))})
                            Spacer(Modifier.height(6.dp))
                            PhotoPair(s,e,"저장",true){savePhoto(e,it,false)}
                        }
                    }
                }
            }
        }
    }
    val at=images.indexOfFirst{it.key==selected}
    if(at>=0)GalleryDetail(s,images[at],at,images.size,{step->images.getOrNull(at+step)?.let{selected=it.key}},{selected=null})
    else if(selected!=null)LaunchedEffect(selected){selected=null}
}

@Composable fun ZoomImage(s:Studio,e:Entry,move:(Int)->Unit,close:()->Unit){
    var scale by remember(e.key){mutableFloatStateOf(1f)}
    var offset by remember(e.key){mutableStateOf(Offset.Zero)}
    val original=s.db.file(e.id)
    val cached=!original.isFile
    val file=if(cached)s.db.previewFile(e.id) else original
    val shift by rememberUpdatedState(move)
    val dismiss by rememberUpdatedState(close)
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(Color.Black),contentAlignment=Alignment.Center){
        if(file.exists()){
            val request=remember(file){
                ImageRequest.Builder(s.db.ctx).data(file).size(2400,2400).crossfade(false).build()
            }
            AsyncImage(request,e.name,Modifier.fillMaxSize().pointerInput(e.key){
                detectTapGestures(onDoubleTap={pos->
                    scale=if(scale>1f)1f else 2.5f
                    offset=if(scale==1f)Offset.Zero else (Offset(size.width/2f,size.height/2f)-pos)*(scale-1f)
                })
            }.pointerInput(e.key){
                awaitEachGesture{
                    awaitFirstDown(requireUnconsumed=false)
                    var delta=Offset.Zero
                    var zooming=scale>1f
                    do{
                        val ev=awaitPointerEvent()
                        val pan=ev.calculatePan()
                        if(ev.changes.size>1)zooming=true
                        if(zooming){
                            val prev=scale
                            scale=(scale*ev.calculateZoom()).coerceIn(1f,8f)
                            val center=ev.calculateCentroid(useCurrent=false)
                            val origin=if(center.x.isFinite())center-Offset(size.width/2f,size.height/2f) else Offset.Zero
                            val newOffset=(offset-origin)*(scale/prev)+origin+pan
                            val mx=(scale-1f)*size.width*.5f
                            val my=(scale-1f)*size.height*.5f
                            offset=Offset(newOffset.x.coerceIn(-mx,mx),newOffset.y.coerceIn(-my,my))
                        }else delta+=pan
                        if(zooming||delta.getDistance()>viewConfiguration.touchSlop)ev.changes.forEach{if(it.pressed)it.consume()}
                    }while(ev.changes.any{it.pressed})
                    if(!zooming){
                        if(delta.y>76.dp.toPx() && delta.y>abs(delta.x))dismiss()
                        else if(abs(delta.x)>54.dp.toPx() && abs(delta.x)>abs(delta.y))shift(if(delta.x<0)1 else -1)
                    }
                }
            }.graphicsLayer{scaleX=scale;scaleY=scale;translationX=offset.x;translationY=offset.y},contentScale=ContentScale.Fit)
        }
        if(cached){
            val linked=s.link.linked
            if(file.isFile)Text("미리보기",Modifier.align(Alignment.TopStart).padding(12.dp)
                .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(.72f)).padding(7.dp),
                color=Color.White,style=MaterialTheme.typography.labelLarge)
            Button({
                if(linked)s.task{s.db.receiveOriginal(e);"원본 저장 완료"}
                else{close();s.tab=3}
            },modifier=Modifier.align(if(file.exists())Alignment.BottomCenter else Alignment.Center).padding(12.dp),
                enabled=!s.busy && e.rev.isNotBlank()){
                Text(if(linked)"PC에서 원본 받기" else "PC 연결하기")
            }
        }
    }
}

@Composable fun GalleryDetail(s:Studio,e:Entry,index:Int,count:Int,move:(Int)->Unit,close:()->Unit){
    var open by rememberSaveable{mutableStateOf(false)}
    val favorite=e.data.optBoolean("favorite")
    val savePhoto=rememberPhotoSave(s)
    var send by remember(e.key){mutableStateOf(false)}
    var bring by remember(e.key){mutableStateOf(false)}
    Dialog(close,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    TextButton(close){Text("닫기")}
                    Spacer(Modifier.weight(1f))
                    Text((index+1).toString()+" / "+count)
                    Spacer(Modifier.weight(1f))
                    TextButton({send=true},enabled=!s.busy,contentPadding=PaddingValues(horizontal=6.dp)){Text("Discord")}
                    TextButton({s.togglePhotoFavorite(e)},enabled=!s.busy&&e.conflict.isEmpty(),
                        contentPadding=PaddingValues(horizontal=6.dp)){Text(if(favorite)"★ 해제" else "☆ 즐겨찾기")}
                }
                BoxWithConstraints(Modifier.weight(1f)){
                    if(maxWidth>=700.dp&&open){
                        Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(14.dp)){
                            Box(Modifier.weight(1f)){ZoomImage(s,e,move,close)}
                            Box(Modifier.width(340.dp)){key(e.key){ImagePanel(s,e,close,savePhoto)}}
                        }
                    }else Column{
                        Box(Modifier.weight(1f)){ZoomImage(s,e,move,close)}
                        if(open)Box(Modifier.weight(1.15f)){key(e.key){ImagePanel(s,e,close,savePhoto)}}
                    }
                }
                if(!open && (s.db.file(e.id).isFile || s.link.linked && e.rev.isNotBlank()))PhotoQuickActions(s,e,savePhoto)
                if(s.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(s.message !in listOf("내 기기에서 사용 중","이 기기에 저장","처리 중…",""))Note(s.message)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                    TextButton({move(-1)},enabled=index>0,contentPadding=PaddingValues(4.dp)){Text("이전")}
                    if(!open)TextButton({bring=true},enabled=!s.busy,contentPadding=PaddingValues(5.dp)){Text("가져오기")}
                    FilledTonalButton({open=!open}){Text(if(open)"정보 접기" else "정보와 편집")}
                    TextButton({move(1)},enabled=index+1<count,contentPadding=PaddingValues(4.dp)){Text("다음")}
                }
            }
        }
    }
    if(send)DiscordDialog(s,e){send=false}
    if(bring)ReuseDialog(s,e,{bring=false}){bring=false;close()}
}

@Composable fun ImagePanel(s:Studio,e:Entry,close:()->Unit,save:PhotoSave){
    val d=e.data
    val draft=s.tagEdits[e.key]
    val labels=draft?.input?:e.tags().joinToString(", ")
    val tags=tagNames(labels)
    var reuse by remember{mutableStateOf(false)}
    val file=s.db.file(e.id)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text((models[d.text("model")]?:d.text("model"))+"  /  "+modes[d.text("mode")].orEmpty()+
            "  "+d.optInt("width")+" × "+d.optInt("height"),fontWeight=FontWeight.Bold)
        Note(localStamp(d.text("created"))+"  /  "+e.expiration())
        Button({reuse=true},enabled=!s.busy){Text("설정 골라서 가져오기")}
        if(file.isFile){
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val columns=if(maxWidth.value/androidx.compose.ui.platform.LocalDensity.current.fontScale>=355f)4 else 2
                Column{
                    for(group in modes.entries.filter{it.key!="txt2img"}.chunked(columns)){
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            for((key,name) in group)OutlinedButton({
                                close()
                                s.task{s.setSource(e.id,key);"편집 원본을 선택했어요"}
                            },Modifier.weight(1f),enabled=!s.busy,contentPadding=PaddingValues(horizontal=4.dp)){Text(name)}
                        }
                    }
                }
            }
        }
        Field("태그를 쉼표로 구분",labels,2){v->
            if(v==e.tags().joinToString(", "))s.tagEdits.remove(e.key)
            else s.tagEdits[e.key]=TagDraft(draft?.initial?:e.tags(),v)
        }
        if(draft!=null && draft.initial!=e.tags())Note("다른 기기의 변경과 함께 저장해요. 추가하거나 지운 태그만 반영해요.")
        FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
            TextButton({if(draft!=null)s.task{
                s.db.applyTags(e.key,draft)
                if(s.tagEdits[e.key]==draft)s.tagEdits.remove(e.key)
                "태그를 저장했어요"
            }},enabled=!s.busy && e.conflict.isEmpty() && draft!=null && tags.size<=100 && tags.all{it.length<=80}){Text("태그 저장")}
            if(draft!=null)TextButton({s.tagEdits.remove(e.key)}){Text("되돌리기")}
            DeleteEntry(s,e,close)
        }
        if(file.isFile || s.link.linked && e.rev.isNotBlank()){
            HorizontalDivider()
            Text("저장과 공유",fontWeight=FontWeight.Bold)
            Note("원본은 생성 정보와 EXIF를 유지해요. 정보 제거는 내용을 지운 PNG 사본을 만들어요.")
            PhotoQuickActions(s,e,save)
            PhotoPair(s,e,"공유"){s.shareFile(e,it,false)}
            Text("저장할 폴더 선택",fontWeight=FontWeight.Bold)
            PhotoPair(s,e,"파일로 저장"){save(e,it,true)}
            if(file.isFile)TextButton({close();s.task{s.inspect(file.readBytes());"원본 정보 읽기 완료"}},enabled=!s.busy){Text("EXIF")}
        }
        HorizontalDivider()
        val request=imageRequest(d)
        for((key,name) in reuseLabels.entries.take(4))CopyBlock(s,name,request.text(key))
        if(d.optBoolean("nsfw"))CopyBlock(s,"NSFW",request.text("nsfw_prompt").ifEmpty{"사용"})
        d.array("characters").objects().forEachIndexed{i,ch->
            val label=ch.text("name").ifBlank{"인물 "+(i+1)}+"  "+ch.obj("outfit").text("name")
            CopyBlock(s,label,ch.text("prompt"))
            CopyBlock(s,"인물 네거티브",ch.text("negative_prompt"))
        }
        CopyBlock(s,"생성 설정",d.obj("settings").toString(2))
    }
    if(reuse)ReuseDialog(s,e,{reuse=false}){reuse=false;close()}
}

@Composable fun ReuseDialog(s:Studio,e:Entry,dismiss:()->Unit,done:()->Unit){
    var checked by remember{mutableStateOf(reuseLabels.keys.toSet())}
    AlertDialog(onDismissRequest=dismiss,title={Text("초안으로 가져오기")},text={
        Column{
            Note("선택 "+checked.size+" / "+reuseLabels.size+"개")
            FlowRow{
                TextButton({checked=reuseLabels.keys.toSet()}){Text("모두 선택")}
                TextButton({checked=emptySet()}){Text("모두 해제")}
            }
            HorizontalDivider()
            Column(Modifier.weight(1f,false).verticalScroll(rememberScrollState())){
                for((key,label) in reuseLabels){
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{checked=if(key in checked)checked-key else checked+key},
                        verticalAlignment=Alignment.CenterVertically){
                        Checkbox(key in checked,null,Modifier.padding(11.dp))
                        Text(label)
                    }
                }
            }
            HorizontalDivider()
        }
    },confirmButton={TextButton({
        s.modify{draft->
            val result=reuseImage(draft,e,s.entries,checked)
            for(k in result.keys())draft.put(k,result.get(k))
        }
        s.edit{it.put("mode","txt2img")}
        s.tab=0
        s.message=checked.size.toString()+"개 항목을 반영했어요"
        done()
    },enabled=checked.isNotEmpty()&&!s.busy){Text("가져오기")}},dismissButton={TextButton(dismiss){Text("취소")}})
}
