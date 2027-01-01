package studio.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private fun List<Entry>.display(id:String):String=
    firstOrNull{it.id==id}?.name?.takeIf{it.isNotBlank()}?:if(id.isBlank())"선택 안 함" else "미등록 "+id.take(6)

private fun parameterPreview(name:String,p:JSONObject):String=when(name){
    "quality"->if(p.optBoolean(name))"켬" else "끔"
    "sampler"->samplers[p.text(name)]?:p.text(name)
    "noise_schedule"->noises[p.text(name)]?:p.text(name)
    "seed"->p.text(name,"무작위")
    else->p.text(name)
}

fun draftPreview(field:String,d:JSONObject,rows:List<Entry>):String{
    val params=d.obj("parameters")
    val people=d.people().joinToString(", "){id->
        val outfit=d.obj("character_outfit_ids").text(id)
        rows.display(id)+(if(outfit.isNotBlank())" ("+rows.display(outfit)+")" else "")
    }.ifEmpty{"선택 안 함"}
    val style=rows.display(d.text("quality_preset_id"))
    val mode=if(d.optBoolean("nsfw_enabled"))"켬" else "끔"
    fun options()=params.keys().asSequence().toList().sorted().joinToString("  /  "){
        draftLabel("parameters."+it)+" "+parameterPreview(it,params)
    }
    return when(field){
        "first_connection"->listOf("model","quality_prompt","character_preset_ids","description_prompt",
            "description_negative_prompt","nsfw_enabled","parameters").joinToString("\n"){
            draftLabel(it)+"  "+draftPreview(it,d,rows)
        }
        "quality_prompt"->listOf("그림체  "+style,d.text(field),"네거티브  "+d.text("quality_negative_prompt")).joinToString("\n")
        "quality_preset_id"->style
        "character_preset_ids","character_outfit_ids"->people
        "nsfw_enabled"->listOf(mode,d.text("nsfw_prompt")).filter{it.isNotBlank()}.joinToString("  ")
        "parameters"->options()
        "model"->models[d.text("model")]?:d.text("model")
        else->if(field.startsWith("parameters."))parameterPreview(field.substringAfter('.'),params) else d.text(field)
    }.ifBlank{"비어 있음"}
}

private fun versionDescription(kind:String,d:JSONObject,rows:List<Entry>):Map<String,String> = buildMap{
    if(kind=="image"){
        put("태그",d.array("tags").strings().joinToString(", "))
        put("즐겨찾기",if(d.optBoolean("favorite"))"켬" else "끔")
        return@buildMap
    }
    put("이름",d.text("name"))
    if(kind=="set")put("인물 순서",d.array("preset_ids").strings().joinToString(" → "){rows.display(it)})
    if(kind=="person"){
        put("태그",d.text("tag_name"))
        put("인물 구분",subjects[d.text("subject_type")].orEmpty())
    }
    if(kind=="outfit")put("인물",rows.display(d.text("preset_id")))
    if(kind!="set"){
        put("프롬프트",d.text("prompt"))
        put("네거티브",d.text("negative_prompt"))
        put("순서",d.optInt("sort_order").toString())
    }
    if(kind=="style"){
        val options=d.obj("settings")
        styleOptions.forEach{key->
            put(draftLabel("parameters."+key),if(options.isNull(key))"변경 안 함" else parameterPreview(key,options))
        }
    }
}

@Composable fun VersionText(source:String,value:String){
    var more by remember(value){mutableStateOf(false)}
    val c=MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(12.dp),
        color=if(source=="폰")c.primaryContainer.copy(alpha=.55f) else c.surfaceContainerHighest){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(source,style=MaterialTheme.typography.labelMedium,color=c.primary)
            SelectionContainer{Text(if(more)value else value.take(250).ifEmpty{"비어 있음"},style=MaterialTheme.typography.bodyMedium)}
            if(value.length>250)TextButton({more=!more}){Text(if(more)"접기" else "전체 보기")}
        }
    }
}

@Composable fun EntryConflict(s:Studio,e:Entry){
    val db=s.db
    val remote=if(e.remote.isNotEmpty())JSONObject(e.remote) else JSONObject()
    val exists=remote.has("data")
    val selectable=exists && e.live && e.kind!="image"
    val mine=versionDescription(e.kind,e.data,s.entries)
    val theirs=versionDescription(e.kind,remote.obj("data"),s.entries)
    val changed=mine.keys.filter{mine[it]!=theirs[it]}
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainer){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text((kinds[e.kind]?:"이미지")+"  /  "+e.name.take(80),fontWeight=FontWeight.Bold)
            Note(e.conflict)
            if(!exists){
                Note(if(remote.has("trash") && !remote.isNull("trash"))"PC 휴지통에 있는 항목이에요." else "PC에 같은 항목이 없어요.")
            }else if(changed.isEmpty()){
                Note("표시 내용은 같지만 연결된 자료나 저장 시점이 달라요.")
            }else for(field in changed){
                Text(field,fontWeight=FontWeight.Medium)
                VersionText("폰",mine[field].orEmpty())
                VersionText("PC",theirs[field].orEmpty())
            }
            if(selectable){
                Note("한쪽을 고르면 나머지 버전은 이 기기 휴지통에 보관해요. 폰 변경은 다음 동기화 때 PC에 반영해요.")
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    for(phone in listOf(true,false)){
                        OutlinedButton({s.task{db.chooseVersion(e,phone);if(phone)"폰 버전 전송 대기" else "PC 버전을 적용했어요"}},
                            modifier=Modifier.weight(1f),enabled=!s.busy&&!s.syncing,contentPadding=PaddingValues(8.dp)){
                            Text(if(phone)"폰 버전 사용" else "PC 버전 사용")
                        }
                    }
                }
            }
            if(db.canMakeCopy(e))Button({s.task{db.resolve(e,true);"폰 사본을 따로 보관했어요"}},
                enabled=!s.busy && !s.syncing,modifier=Modifier.fillMaxWidth(),colors=actionColors()){
                Text(if(exists)"둘 다 보관" else "폰 사본 만들기")
            }
            if(!exists && e.live && e.rev.isEmpty() && e.kind!="image")TextButton({
                s.task{db.resolve(e,false);"보관함에서 다시 편집할 수 있어요"}
            },enabled=!s.busy&&!s.syncing){Text("폰에서 다시 편집")}
            if(!selectable && (e.rev.isNotEmpty() || exists || e.state=="restoring" || e.kind=="image")){
                TextButton({s.task{db.resolve(e,false);"PC 상태를 적용했어요"}},
                    enabled=!s.busy&&!s.syncing){Text(if(e.state=="deleting" && exists)"삭제 취소" else "PC 상태 사용")}
            }
        }
    }
}

@Composable fun TrashActions(s:Studio,e:Entry){
    val db=s.db
    var confirm by remember{mutableStateOf(false)}
    val asCopy=e.state=="expired" || e.state=="saved"
    val canRestore=(!asCopy||db.canMakeCopy(e)) && !(e.state=="deleting" && e.meta.optBoolean("attempted"))
    if(asCopy&&!canRestore)Note("이 기기에 사본을 만들 원본이 없어요.")
    if(asCopy && canRestore && e.kind=="image")Note("사본을 만들어도 원본은 이곳에 남아요.")
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        if(e.state!="restoring")TextButton({s.task{db.recover(e);"복구 요청을 저장했어요"}},
            enabled=!s.busy && !s.syncing && canRestore){
            Text(if(asCopy)"사본 만들기" else if(e.state=="deleting")"삭제 취소" else "복구")
        }
        if(e.state in setOf("expired","localTrash","saved")){
            TextButton({confirm=true},enabled=!s.busy&&!s.syncing,
                colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text("기기에서 삭제")}
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("이 기기에서 영구 삭제할까요?")},
        text={Text(e.name.take(80)+"\n\n휴대폰에 남아 있는 이 항목을 지워요. 복구할 수 없어요. PC 자료는 바뀌지 않아요.")},
        dismissButton={TextButton({confirm=false}){Text("취소")}},
        confirmButton={TextButton({confirm=false;s.task{db.discardLocal(e);"이 기기에서 삭제했어요"}}){Text("영구 삭제")}})
}

