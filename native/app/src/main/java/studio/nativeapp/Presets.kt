package studio.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.json.JSONObject
import org.json.JSONArray

val kinds=linkedMapOf("style" to "그림체","person" to "인물","outfit" to "의상","set" to "세트")
val subjects=linkedMapOf("girl" to "여성","boy" to "남성","other" to "기타")
val byPreset=compareBy<Entry>{it.data.optInt("sort_order")}.thenBy{it.name.lowercase()}.thenBy{it.id}

fun Library.savePreset(before:Entry,proposed:JSONObject)=transaction{
    compare(before)
    require(before.kind in kinds && before.live && before.conflict.isEmpty())
    val data=proposed.copyJson()
    val name=data.text("name").trim()
    require(name.length in 1..80){"이름은 1~80자까지 가능해요"}
    data.put("name",name)
    if(before.kind!="set"){
        val limit=if(before.kind=="style")32000 else 8000
        require(data.text("prompt").trim().length in 1..limit && data.text("negative_prompt").length<=limit){"프롬프트 길이를 확인해요"}
        require(data.optInt("sort_order") in -10000..10000){"순서는 -10000~10000 사이로 입력해요"}
    }
    fun valid(id:String)=find("person/"+id)?.let{it.live && it.conflict.isEmpty()}==true
    when(before.kind){
        "set"->{
            val ids=data.array("preset_ids")
            require(ids.length() in 2..22 && ids.strings().size==ids.length() && ids.strings().all{valid(it)}){"서로 다른 인물 2~22명을 선택해요"}
        }
        "outfit"->require(valid(data.text("preset_id"))){"의상을 입을 인물을 선택해요"}
        "person"->{
            require(data.text("subject_type") in subjects)
            data.put("tag_name",data.text("tag_name").trim().ifBlank{name})
            require(data.text("tag_name").length<=80){"태그는 80자까지 가능해요"}
        }
        "style"->data.put("settings",data.obj("settings").styleSettings())
    }
    put(before.copy(data=data,op=uid()))
}

/** Long lists stay searchable on small screens, even with large type selected. */
@Composable fun PresetPicker(label:String,rows:List<Entry>,selected:List<String>,maximum:Int=1,
    allowEmpty:Boolean=true,onSelect:(List<String>)->Unit){
    var show by remember{mutableStateOf(false)}
    val names=remember(rows,selected){selected.mapNotNull{id->rows.find{it.id==id}?.name}}
    Surface(onClick={show=true},shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier=Modifier.fillMaxWidth()){
        Row(Modifier.padding(13.dp),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Note(label+if(maximum>1)"   "+selected.size+" / "+maximum else "")
                Text(names.joinToString(", ").ifBlank{"선택하기"},maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            Chevron()
        }
    }
    if(show){
        var query by remember{mutableStateOf("")}
        var working by remember{mutableStateOf(selected)}
        Dialog(onDismissRequest={show=false}){
            Surface(shape=RoundedCornerShape(22.dp)){
                Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Title(label)
                    Field("이름이나 태그 검색",query){query=it}
                    if(maximum>1)Note("선택 순서대로 적용해요   "+working.size+" / "+maximum)
                    val found=rows.filter{it.name.contains(query.trim(),true)||it.data.text("tag_name").contains(query.trim(),true)}
                    if(found.isEmpty())Note("일치하는 항목이 없어요")
                    LazyColumn(Modifier.weight(1f,false)){
                        items(found,key={it.key}){row->
                            val index=working.indexOf(row.id)
                            val can=index>=0 || working.size<maximum || maximum==1
                            Row(Modifier.fillMaxWidth().clickable(enabled=can){
                                if(maximum==1){show=false;onSelect(listOf(row.id))}
                                else working=if(index>=0)working-row.id else working+row.id
                            }.padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(row.name,Modifier.weight(1f),color=if(index>=0)MaterialTheme.colorScheme.primary
                                    else if(can)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                                if(index>=0)Text(if(maximum>1)(index+1).toString() else "✓",color=MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        if(allowEmpty)TextButton({working=emptyList();if(maximum==1){onSelect(working);show=false}}){Text("해제")}
                        TextButton({show=false}){Text("취소")}
                        if(maximum>1)Button({show=false;onSelect(working)},enabled=working.size<=maximum && (allowEmpty||working.isNotEmpty())){Text("적용")}
                    }
                }
            }
        }
    }
}

@Composable fun PresetForm(s:Studio,e:Entry,close:()->Unit){
    val kind=e.kind
    val original=e.data
    val creating=e.op==""&&e.rev==""
    var name by rememberSaveable{mutableStateOf(e.name)}
    var pos by rememberSaveable{mutableStateOf(original.text("prompt"))}
    var neg by rememberSaveable{mutableStateOf(original.text("negative_prompt"))}
    var subject by rememberSaveable{mutableStateOf(original.text("subject_type","girl"))}
    var tag by rememberSaveable{mutableStateOf(original.text("tag_name"))}
    var order by rememberSaveable{mutableStateOf(original.optInt("sort_order").toString())}
    var ids by rememberSaveable{mutableStateOf(if(kind=="set")original.array("preset_ids").strings().toList()
        else listOfNotNull(original.text("preset_id").takeIf{it.isNotBlank()}))}
    var settings by rememberSaveable{mutableStateOf(original.obj("settings").toString())}
    var selected by rememberSaveable{mutableStateOf(styleOptions.filter{!original.obj("settings").isNull(it)})}
    val people=s.entries.filter{it.kind=="person" && it.conflict==""}.sortedWith(byPreset)
    val limit=if(kind=="style")32000 else 8000
    val valid=!s.busy && name.trim().length in 1..80 &&
        (if(kind=="set")ids.size in 2..22 else order.toIntOrNull() in -10000..10000 && pos.isNotBlank() && pos.length<=limit && neg.length<=limit) &&
        (kind!="outfit"||ids.size==1) && tag.length<=80
    fun save(){
        val obj=original.copyJson().put("name",name.trim())
        if(kind!="set")obj.put("prompt",pos).put("negative_prompt",neg).put("sort_order",order.toInt())
        if(kind=="person")obj.put("tag_name",tag.ifBlank{name}).put("subject_type",subject)
        if(kind=="set")obj.put("preset_ids",JSONArray(ids))
        if(kind=="outfit")obj.put("preset_id",ids.first())
        if(kind=="style"){
            val values=JSONObject(settings)
            val filtered=JSONObject()
            val defaults=defaultParameters()
            for(key in selected)filtered.put(key,if(values.isNull(key))defaults.get(key) else values.get(key))
            obj.put("settings",filtered)
        }
        s.task{s.db.savePreset(e,obj);close();"기기에 저장했어요"}
    }
    var confirmExit by rememberSaveable{mutableStateOf(false)}
    val changed=name!=e.name || pos!=original.text("prompt") || neg!=original.text("negative_prompt") ||
        subject!=original.text("subject_type","girl") || tag!=original.text("tag_name") ||
        order!=original.optInt("sort_order").toString() ||
        (kind=="style" && (settings!=original.obj("settings").toString() ||
            selected.toSet()!=styleOptions.filter{!original.obj("settings").isNull(it)}.toSet())) ||
        (kind=="set" && ids!=original.array("preset_ids").strings().toList()) ||
        (kind=="outfit" && ids.firstOrNull().orEmpty()!=original.text("preset_id"))
    fun leave(){
        if(!s.busy){if(changed)confirmExit=true else close()}
    }
    BackHandler{leave()}
    if(confirmExit)AlertDialog(onDismissRequest={confirmExit=false},
        title={Text("편집을 그만둘까요?")},
        text={Text("저장하지 않은 변경 사항이 사라져요.")},
        confirmButton={TextButton({confirmExit=false;close()}){Text("저장 없이 나가기")}},
        dismissButton={TextButton({confirmExit=false}){Text("계속 편집")}})
    
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            IconButton({leave()},Modifier.semantics{contentDescription="목록으로 돌아가기"},enabled=!s.busy){
                Box(Modifier.graphicsLayer{rotationZ=90f}){Chevron(ink=MaterialTheme.colorScheme.primary)}
            }
            Title(kinds.getValue(kind)+if(creating)" 추가" else " 편집")
            Spacer(Modifier.weight(1f))
            if(!creating)DeleteEntry(s,e,close)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Field("이름",name){name=it.take(80)}
            if(kind=="person"){
                Field("자동 태그  /  비우면 이름 사용",tag){tag=it.take(80)}
                OptionMenu("인물 구분",subjects,subject){subject=it}
            }
            if(kind=="outfit"||kind=="set"){
                if(people.isEmpty())Note("보관함에 인물을 먼저 추가해요")
                else PresetPicker(if(kind=="outfit")"입힐 인물" else "인물 2명 이상",people,ids,
                    maximum=if(kind=="outfit")1 else 22,allowEmpty=false){ids=it}
                if(kind=="set")for((i,id) in ids.withIndex()){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text((i+1).toString()+".  "+(people.find{it.id==id}?.name?:"미등록"),Modifier.weight(1f))
                        for(direction in listOf(-1,1)){
                            val to=i+direction
                            TextButton({ids=ids.toMutableList().apply{add(to,removeAt(i))}},enabled=to in ids.indices){Text(if(direction<0)"위" else "아래")}
                        }
                        TextButton({ids=ids-id}){Text("빼기")}
                    }
                }
            }
            if(kind!="set"){
                Field("프롬프트",pos,3){pos=it.take(limit)}
                Field("네거티브",neg,2){neg=it.take(limit)}
                Field("표시 순서  /  작은 숫자부터",order){if(it==""||it=="-" || it.toIntOrNull() in -10000..10000)order=it}
            }
            if(kind=="style"){
                val values=JSONObject(settings)
                val params=defaultParameters().apply{for(key in styleOptions)if(!values.isNull(key))put(key,values.get(key))}
                CardSection("저장할 생성 설정",selected.size.toString()+" / "+styleOptions.size,selected.isNotEmpty()){
                    Note("선택하지 않은 설정은 그림체를 적용해도 바뀌지 않아요.")
                    val names=listOf("스텝","가이던스","리스케일","샘플러","노이즈 스케줄")
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        for((idx,key) in styleOptions.withIndex())FilterChip(key in selected,{
                            selected=if(key in selected)selected-key else selected+key
                        },{Text(names[idx])})
                    }
                    TextButton({settings=s.draft.obj("parameters").styleSettings().toString();selected=styleOptions}){Text("현재 생성 설정 모두 가져오기")}
                    OptionsEditor(params){key,v->
                        settings=JSONObject(settings).put(key,v).toString()
                        if(key !in selected)selected=selected+key
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom=10.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            OutlinedButton({leave()},Modifier.weight(1f),enabled=!s.busy){Text("취소")}
            Button({save()},Modifier.weight(1f),enabled=valid){Text("저장")}
        }
    }
}

@Composable fun Presets(s:Studio){
    val kind=s.presetKind
    var query by rememberSaveable{mutableStateOf("")}
    val rows=remember(kind,s.entries,query){
        s.entries.filter{it.kind==kind && (it.name.contains(query.trim(),true)||it.data.text("tag_name").contains(query.trim(),true))}
            .sortedWith(byPreset)
    }
    val editing=s.editingPreset
    if(editing!=null){
        key(editing.key){PresetForm(s,editing){s.editingPreset=null}}
        return
    }
    Strip(kinds.values.toList(),kinds.getValue(kind)){v->s.presetKind=kinds.entries.first{it.value==v}.key;query=""}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.weight(1f)){Field("이름 검색",query){query=it}}
        Button({s.editingPreset=Entry(kind+"/"+uid(),JSONObject())},enabled=!s.busy){Text(kinds[kind]+" 추가")}
    }
    if(rows.isEmpty())Note(if(query.isBlank())"자주 쓸 "+kinds.getValue(kind)+" 항목을 추가해요." else "검색 결과가 없어요")
    val names=s.entries.filter{it.kind=="person"}.associate{it.id to it.name}
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=20.dp)){
        items(rows,key={it.key}){e->
            Surface(onClick={if(e.conflict!="")s.tab=3 else s.editingPreset=e},enabled=!s.busy,shape=RoundedCornerShape(16.dp),
                color=MaterialTheme.colorScheme.surfaceContainer,modifier=Modifier.fillMaxWidth()){
                Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(e.name,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                        Note(when{e.conflict!=""->"충돌";e.pending->"전송 대기";else->"동기화됨"})
                        Chevron(toRight=true)
                    }
                    val d=e.data
                    val sub=when(kind){
                        "person"->"#"+d.text("tag_name")+"   /   의상 "+s.entries.count{it.kind=="outfit"&&it.isDependent(e.id)}+"개"
                        "outfit"->names[d.text("preset_id")].orEmpty()+"   /   "+d.text("prompt")
                        "set"->d.array("preset_ids").strings().joinToString(" → "){names[it]?:"미등록"}
                        else->d.text("prompt")
                    }
                    Text(sub,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
