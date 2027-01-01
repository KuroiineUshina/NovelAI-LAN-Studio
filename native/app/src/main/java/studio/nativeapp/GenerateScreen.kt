package studio.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@Composable fun CardSection(title:String,caption:String="",initial:Boolean=true,content:@Composable ColumnScope.()->Unit){
    var open by rememberSaveable{mutableStateOf(initial)}
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainer){
        Column {
            val inline=title=="인물 및 의상"
            Row(Modifier.fillMaxWidth().clickable{open=!open}.padding(horizontal=16.dp,vertical=if(inline)12.dp else 16.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(title,fontWeight=FontWeight.SemiBold,fontSize=17.sp)
                    if(!inline && caption.isNotBlank() && (!open || title!="프롬프트"))Note(caption)
                }
                if(inline){Note(caption);Spacer(Modifier.width(10.dp))}
                Chevron(open,ink=MaterialTheme.colorScheme.primary)
            }
            if(open)Column(Modifier.fillMaxWidth().padding(start=14.dp,end=14.dp,bottom=16.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
        }
    }
}
@Composable fun Choice(options:Map<String,String>,key:String,choose:(String)->Unit){
    Chips(options.values.toList(),options[key].orEmpty()){v->choose(options.entries.first{it.value==v}.key)}
}
@Composable fun Scale(label:String,value:Double,range:ClosedFloatingPointRange<Float>,precision:Int=100,set:(Double)->Unit){
    Column{
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(label,Modifier.weight(1f))
            TextButton({set((value-1.0/precision).coerceAtLeast(range.start.toDouble()))},contentPadding=PaddingValues(2.dp),
                modifier=Modifier.width(38.dp)){Text("−")}
            Text(if(precision==1)value.roundToInt().toString() else "%.2f".format(value),fontWeight=FontWeight.Bold)
            TextButton({set((value+1.0/precision).coerceAtMost(range.endInclusive.toDouble()))},contentPadding=PaddingValues(2.dp),
                modifier=Modifier.width(38.dp)){Text("+")}
        }
        Slider(value=value.toFloat().coerceIn(range),onValueChange={set((it*precision).roundToInt().toDouble()/precision)},
            valueRange=range,modifier=Modifier.height(32.dp))
    }
}
@Composable fun Balance(s:Studio){
    val acc=s.account
    val active=acc?.optBoolean("active")==true
    Column(Modifier.fillMaxWidth()){
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(if(acc==null)"Anlas" else acc.text("tier_name")+"  /  "+acc.text("remaining_anlas","?")+" Anlas",fontWeight=FontWeight.SemiBold)
                if(acc!=null)Note((if(active)"구독 "+acc.text("subscription_anlas") +"  /  구매 "+acc.text("paid_anlas") else "비활성 계정")+
                    "  "+DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(acc.optLong("refreshed"))))
            }
            TextButton({s.refreshAccount()},enabled=!s.busy&&!s.nai.busy){Text("잔액 조회")}
        }
        if(acc!=null && !acc.isNull("usage_percent")){
            val pct=acc.optInt("usage_percent")
            val sec=acc.optLong("usage_time_until_next_percent",0)
            val label=if(acc.optBoolean("usage_is_negative"))"무료 한도 소진" else "V5 잔여 "+pct+"%"
            LinearProgressIndicator(progress={pct.coerceIn(0,100)/100f},modifier=Modifier.fillMaxWidth())
            val full=if(pct in 0..99 && sec>0)DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT)
                .format(Date(acc.optLong("refreshed")+sec*1000L*(100-pct))) else ""
            Note(label+(if(full!="")"  /  1% 약 "+(sec/60)+"분  /  완충 예상 "+full else ""))
        }
    }
}

@Composable fun QualitySave(s:Studio,draft:JSONObject,onDismiss:()->Unit){
    val selected=s.entries.find{it.key=="style/"+draft.text("quality_preset_id")}
    var name by remember{mutableStateOf(selected?.name.orEmpty())}
    var include by remember{mutableStateOf(true)}
    fun submit(old:Entry?){
        val row=old?:Entry("style/"+uid(),JSONObject())
        val data=JSONObject().put("name",name.trim()).put("prompt",draft.text("quality_prompt"))
            .put("negative_prompt",draft.text("quality_negative_prompt")).put("sort_order",row.data.optInt("sort_order",0))
            .put("settings",if(include)draft.obj("parameters").styleSettings() else JSONObject())
        onDismiss()
        s.task{
            s.db.savePreset(row,data)
            s.db.drafts.update{current->
                if(current.text("quality_prompt")==data.text("prompt") &&
                    current.text("quality_negative_prompt")==data.text("negative_prompt") &&
                    current.text("quality_preset_id")==draft.text("quality_preset_id")){
                    current.put("quality_preset_id",row.id)
                }
            }
            "그림체 저장 완료"
        }
    }
    val valid=name.isNotBlank() && name.length<=80 && draft.text("quality_prompt").isNotBlank()&&!s.busy
    AlertDialog(onDismissRequest=onDismiss,title={Text("그림체 저장")},text={Column{
        Field("이름",name){name=it}
        Toggle("생성 설정도 저장",include){include=it}
        if(selected!=null)OutlinedButton({submit(selected)},enabled=valid){Text("선택한 그림체 덮어쓰기")}
    }},confirmButton={Button({submit(null)},enabled=valid&&s.entries.none{it.kind=="style"&&it.name.equals(name.trim(),true)}){Text("새로 저장")}},
        dismissButton={TextButton(onDismiss){Text("닫기")}})
}

@Composable fun PromptEditor(s:Studio){
    val d=s.draft
    var section by rememberSaveable{mutableStateOf("묘사")}
    var save by remember{mutableStateOf(false)}
    val style=s.entries.find{it.key=="style/"+d.text("quality_preset_id")}
    val styles=s.entries.filter{it.kind=="style" && it.conflict==""}.sortedWith(byPreset)
    val modified=style!=null && (style.data.text("prompt")!=d.text("quality_prompt")||
        (style.data.text("negative_prompt").isNotEmpty()&&style.data.text("negative_prompt")!=d.text("quality_negative_prompt")) ||
        styleOptions.any{!style.data.obj("settings").isNull(it)&&style.data.obj("settings").text(it)!=d.obj("parameters").text(it)})
    val nsfw=d.optBoolean("nsfw_enabled")
    val c=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(15.dp)){
            for(tab in listOf("묘사","품질","NSFW","AI")){
                val selected=section==tab
                Column(Modifier.width(IntrinsicSize.Max).clickable{section=tab}.padding(vertical=5.dp),
                    verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Text(tab,fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Bold,
                        color=if(selected)c.onSurface else c.onSurfaceVariant,modifier=Modifier.testTag("prompt-"+tab))
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if(selected)c.onSurface else Color.Transparent))
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        Row(Modifier.toggleable(nsfw,role=androidx.compose.ui.semantics.Role.Switch){v->s.modify{it.put("nsfw_enabled",v)}}
            .heightIn(min=40.dp).testTag("nsfw-switch"),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(7.dp)){
            Box(Modifier.size(36.dp,22.dp).background(if(nsfw)StudioPurple else c.outline,RoundedCornerShape(12.dp)).padding(3.dp)){
                Box(Modifier.align(if(nsfw)Alignment.CenterEnd else Alignment.CenterStart).size(16.dp)
                    .background(Color.White,androidx.compose.foundation.shape.CircleShape))
            }
            Text("NSFW",fontWeight=FontWeight.Bold,fontSize=13.sp,maxLines=1)
        }
    }
    if(section=="품질" && styles.isNotEmpty()){
        PresetPicker(if(modified)"그림체  /  수정함" else "그림체",styles,listOfNotNull(style?.id)){ids->
            val chosen=styles.find{it.id==ids.firstOrNull()}
            s.modify{if(chosen==null)it.put("quality_preset_id",JSONObject.NULL) else applyStyle(it,chosen)}
        }
    }
    if(section=="NSFW"){
        Text("NSFW 전용 프롬프트",fontWeight=FontWeight.Bold)
        TextField(d.text("nsfw_prompt"),{v->s.modify{it.put("nsfw_prompt",v.take(32000))}},
            Modifier.fillMaxWidth().heightIn(min=130.dp),colors=studioFieldColors(),shape=RoundedCornerShape(9.dp))
        Note(if(nsfw)"이번 생성에 포함돼요." else "NSFW를 켜면 이번 생성에 포함돼요.")
    }else if(section=="AI"){
        var idea by stored(s,"idea")
        Field("원하는 장면",idea,3){idea=it.take(4000)}
        val provider=s.provider
        OptionMenu("AI 제공사",Provider.entries.associate{it.name to it.label},provider.name){
            s.provider=Provider.valueOf(it);s.db.prefs.edit().putString("provider",it).apply()
        }
        val model=s.db.prefs.getString("model_"+provider,"").orEmpty()
        val hasKey=s.db.ctx.getSharedPreferences("vault",0).contains(provider.name)
        if(!hasKey||model.isEmpty())TextButton({s.tool="설정";s.tab=4}){Text(provider.label+" 모델과 API 키 설정")}
        Button({
            val question=idea
            s.task{
                s.suggestion=provider.suggest(model,s.db.vault.get(provider.name),question)
                "묘사와 네거티브를 확인하세요"
            }
        },enabled=!s.busy&&idea.isNotBlank()&&model.isNotBlank()&&hasKey,colors=actionColors()){Text(provider.label+"에 장면 전송  /  유료 API")}
        s.suggestion?.let{pair->
            Text(pair.first)
            Note(pair.second)
            Row{
                Button({s.modify{it.put("description_prompt",pair.first).put("description_negative_prompt",pair.second)}
                    s.suggestion=null;section="묘사"}){Text("묘사에 적용")}
                TextButton({s.suggestion=null}){Text("버리기")}
            }
        }
    }else{
        val prefix=if(section=="묘사")"description" else "quality"
        val pos=prefix+"_prompt"
        val neg=prefix+"_negative_prompt"
        var expanded by rememberSaveable(section){mutableStateOf(false)}
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("포지티브",fontSize=14.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
            Note(d.text(pos).length.toString())
        }
        TextField(d.text(pos),{v->s.modify{it.put(pos,v.take(32000))}},
            modifier=Modifier.fillMaxWidth().height(if(section=="묘사")216.dp else 174.dp)
                .testTag("prompt-body").semantics{contentDescription=section+" 프롬프트"},
            textStyle=MaterialTheme.typography.bodyMedium.copy(lineHeight=22.sp),
            placeholder={Text(if(section=="묘사")"장면, 구도, 표정, 의상, 배경" else "그림체와 품질 태그",fontSize=14.sp)},
            colors=studioFieldColors(),shape=RoundedCornerShape(9.dp))
        Row(Modifier.fillMaxWidth().heightIn(min=40.dp).clickable{expanded=!expanded},
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Text("네거티브",fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Text(d.text(neg).ifBlank{"없음"},modifier=Modifier.weight(1f),fontSize=12.sp,maxLines=1,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,color=c.onSurfaceVariant)
            Chevron(expanded)
        }
        if(expanded)TextField(d.text(neg),{v->s.modify{it.put(neg,v.take(32000))}},
            modifier=Modifier.fillMaxWidth().heightIn(min=108.dp).semantics{contentDescription=section+" 네거티브"},
            textStyle=MaterialTheme.typography.bodyMedium,colors=studioFieldColors(),
            maxLines=12,shape=RoundedCornerShape(9.dp))
        if(section=="품질"){
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton({save=true},enabled=d.text(pos).isNotBlank()){Text("그림체로 저장")}
                TextButton({s.presetKind="style";s.tab=1}){Text("그림체 관리")}
                if(style!=null)key(style.key){DeleteEntry(s,style,{},"그림체 삭제")}
            }
        }
    }
    if(s.draftConflict!=null)OutlinedButton({s.tab=3}){Text("공유 초안 충돌 확인")}
    if(save)QualitySave(s,d){save=false}
}

@Composable fun PeopleEditor(s:Studio){
    val ids=s.draft.people()
    val max=if(s.draft.isV5())22 else 6
    val entries=s.entries.filter{it.conflict==""}.sortedWith(byPreset)
    val people=entries.filter{it.kind=="person"}
    val sets=entries.filter{it.kind=="set"}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        Text("인물",fontSize=16.sp,fontWeight=FontWeight.Bold)
        Note(ids.size.toString()+"/"+max)
        Spacer(Modifier.weight(1f))
        TextButton({s.presetKind="person";s.tab=1},contentPadding=PaddingValues(horizontal=6.dp)){Text("인물 관리")}
    }
    var create by rememberSaveable{mutableStateOf(false)}
    var setName by rememberSaveable{mutableStateOf("")}
    fun set(new:List<String>){s.modify{it.selectPeople(new)}}
    if(people.isEmpty())Note("인물 탭에서 먼저 추가해 주세요.")
    val ready=sets.filter{e->
        val members=e.data.array("preset_ids").strings()
        members.size<=max && members.all{id->people.any{it.id==id}}
    }
    if(ready.isNotEmpty()){
        val selected=ready.find{it.data.array("preset_ids").strings().toList()==ids}
        PresetPicker("인물 세트",ready,listOfNotNull(selected?.id)){choice->
            set(ready.find{it.id==choice.firstOrNull()}?.data?.array("preset_ids")?.strings()?.toList().orEmpty())
        }
    }
    if(people.isNotEmpty()){
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            for(person in people){
                val selected=person.id in ids
                val scheme=MaterialTheme.colorScheme
                Surface(onClick={set(if(selected)ids-person.id else ids+person.id)},enabled=selected || ids.size<max,
                    shape=RoundedCornerShape(9.dp),color=if(selected)StudioPurple else scheme.surfaceContainerHighest){
                    Text(person.name,Modifier.padding(horizontal=12.dp,vertical=9.dp),fontWeight=FontWeight.SemiBold,
                        fontSize=14.sp,color=if(selected)Color.White else scheme.onSurface,maxLines=2)
                }
            }
        }
        if(people.size>12)PresetPicker("인물 검색",people,ids,maximum=max){set(it)}
    }
    for((idx,id) in ids.withIndex()){
        val name=people.find{it.id==id}?.name?:"찾을 수 없는 인물"
        Row(verticalAlignment=Alignment.CenterVertically){
            Text((idx+1).toString()+".  "+name,Modifier.weight(1f),fontWeight=FontWeight.Bold)
            for(direction in listOf(-1,1)){
                val to=idx+direction
                TextButton({set(ids.toMutableList().apply{add(to,removeAt(idx))})},
                    enabled=to in ids.indices,modifier=Modifier.width(40.dp)){Text(if(direction<0)"↑" else "↓")}
            }
            TextButton({set(ids-id)}){Text("빼기")}
        }
        val options=entries.filter{it.kind=="outfit" && it.isDependent(id)}
        if(options.isNotEmpty()){
            val current=s.draft.obj("character_outfit_ids").text(id)
            PresetPicker(if(current=="")"기본 의상" else "의상",options,listOfNotNull(current.takeIf{it!=""})){chosen->
                val v=chosen.firstOrNull().orEmpty()
                s.modify{d->if(v=="")d.obj("character_outfit_ids").remove(id) else d.obj("character_outfit_ids").put(id,v)}
            }
        }
    }
    if(ids.isNotEmpty())FlowRow{
        TextButton({set(emptyList())}){Text("선택 해제")}
        TextButton({create=true},enabled=ids.size in 2..22){Text("세트로 저장")}
        ready.singleOrNull{it.data.array("preset_ids").strings().toList()==ids}?.let{group->
            key(group.key){DeleteEntry(s,group,{},"세트 삭제")}
        }
    }
    if(create)AlertDialog(onDismissRequest={create=false},title={Text("인물 세트 저장")},text={
        Field("세트 이름",setName){setName=it}
    },confirmButton={Button({
        val data=JSONObject().put("name",setName.trim()).put("preset_ids",JSONArray(ids))
        s.task{s.db.savePreset(Entry("set/"+uid(),JSONObject()),data);"인물 세트 저장 완료"}
        create=false;setName=""
    },enabled=setName.isNotBlank()&&setName.length<=80&&!s.busy){Text("저장")}},dismissButton={TextButton({create=false}){Text("취소")}})
}

@Composable fun OptionsEditor(p:JSONObject,set:(String,Any)->Unit){
    Scale("스텝",p.optDouble("steps",28.0),1f..50f,1){set("steps",it.roundToInt())}
    Scale("가이던스",p.optDouble("guidance",5.0),0.1f..20f,10){set("guidance",it)}
    Scale("가이던스 리스케일",p.optDouble("guidance_rescale",0.0),0f..1f){set("guidance_rescale",it)}
    Note("샘플러")
    Choice(samplers,p.text("sampler")){set("sampler",it)}
    Note("노이즈 스케줄")
    Choice(noises,p.text("noise_schedule")){set("noise_schedule",it)}
}

@Composable private fun DimensionField(label:String,value:String,change:(String)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
        Text(label,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
        TextField(value,{if(it.length<=4&&it.all{ch->ch in '0'..'9'})change(it)},singleLine=true,
            modifier=Modifier.fillMaxWidth().testTag("dimension-"+label).semantics{contentDescription=label},
            shape=RoundedCornerShape(9.dp),colors=studioFieldColors(),
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
    }
}

@Composable fun Parameters(s:Studio){
    val p=s.draft.obj("parameters")
    var sizes by rememberSaveable{mutableStateOf(false)}
    var advanced by rememberSaveable{mutableStateOf(false)}
    fun set(k:String,v:Any){s.modify{it.obj("parameters").put(k,v)}}
    fun size(w:Int,h:Int){
        s.sizeDraft=null
        s.modify{it.obj("parameters").put("width",w).put("height",h)}
    }
    val w=p.optInt("width")
    val h=p.optInt("height")
    var group by rememberSaveable{mutableStateOf(sizeGroups.entries.find{(w to h) in it.value}?.key?:"세로")}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text("이미지",fontSize=16.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
        CompactMenu(models,s.draft.text("model")){v->s.modify{it.put("model",v)}}
    }
    val draft=s.sizeDraft
    val sw=draft?.first?:w.toString()
    val sh=draft?.second?:h.toString()
    val newW=sw.toIntOrNull()?:0
    val newH=sh.toIntOrNull()?:0
    val valid=validSize(newW,newH)
    Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){DimensionField("가로",sw){s.sizeDraft=it to sh}}
        FilledTonalButton({size(newH,newW)},enabled=valid,modifier=Modifier.size(52.dp).semantics{contentDescription="가로와 세로 바꾸기"},shape=RoundedCornerShape(9.dp),
            contentPadding=PaddingValues(0.dp)){Text("⇄",fontSize=22.sp)}
        Column(Modifier.weight(1f)){DimensionField("세로",sh){s.sizeDraft=sw to it}}
    }
    if(!valid)Note("64~8192 사이의 64 배수로 입력하세요. 최대 약 3.1MP예요.")
    if(draft!=null){
        Note("현재 크기  "+w+" × "+h+"    /    변경 전")
        FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp)){
            OutlinedButton({s.sizeDraft=null}){Text("되돌리기")}
            Button({size(newW,newH)},enabled=valid){Text("크기 적용")}
        }
    }
    Reveal("크기 프리셋","",sizes){sizes=!sizes}
    if(sizes){
        CompactStrip(sizeGroups.keys.toList(),group){group=it}
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for((i,pair) in sizeGroups.getValue(group).withIndex()){
                val label=(if(group=="기기")deviceSizes[i]+" " else "")+pair.first+" × "+pair.second
                FilterChip(pair==(w to h),{size(pair.first,pair.second)},{Text(label)})
            }
        }
    }
    Text("장수",fontWeight=FontWeight.SemiBold,fontSize=14.sp)
    CompactStrip(listOf("1","2","3","4"),p.optInt("count",1).toString()){set("count",it.toInt())}
    Reveal("고급",p.text("steps")+"단계, 가이던스 "+p.text("guidance"),advanced){advanced=!advanced}
    if(advanced){
        OptionsEditor(p,::set)
        Toggle("기본 품질 태그",p.optBoolean("quality")){set("quality",it)}
        Field("시드  /  비우면 매번 무작위",p.text("seed")){v->
            if(v=="")set("seed",JSONObject.NULL) else v.toLongOrNull()?.takeIf{it in 0L..4294967295L}?.let{set("seed",it)}
        }
    }
    if(s.editor.text("mode") in listOf("img2img","inpaint")){
        Scale("변형 강도",p.optDouble("strength",0.7),0f..1f){set("strength",it)}
        if(s.editor.text("mode")=="img2img")Scale("노이즈",p.optDouble("noise",0.2),0f..1f){set("noise",it)}
    }
}

@Composable fun Generate(s:Studio){
    val mode=s.editor.text("mode","txt2img")
    val d=s.draft
    val inputs=usesPrompt(mode)
    var repeatInput by rememberSaveable{mutableStateOf(s.repeats.toString())}
    val pc=s.pcTarget
    val server=s.link.serverId
    var pcQuery by remember{mutableIntStateOf(0)}
    var pcLoading by remember(server,pc){mutableStateOf(false)}
    var pcIssue by remember(server,pc){mutableStateOf("")}
    val account=freshAccount(s,pc)
    val expired=account==null
    LaunchedEffect(pc,server,pcQuery,expired){
        if(!pc || !expired)return@LaunchedEffect
        pcLoading=true
        pcIssue=""
        try{
            val result=withContext(Dispatchers.IO){s.db.desktopBalance()}
            if(server==s.link.serverId)s.pcAccount=result
        }catch(e:CancellationException){throw e}
        catch(_:Exception){pcIssue="PC 연결과 계정을 확인해 주세요."}
        finally{pcLoading=false}
    }
    val checking=if(pc)pcLoading else s.nai.busy
    val quote=estimate(d,s.editor,account)
    val hasVibes=inputs && s.editor.text("reference")=="vibe" && s.editor.array("vibes").length()>0
    val action=generationAction(pc,s.link.uncertainJob,s.nai.status.usable,checking,account!=null,quote,hasVibes)
    val leftScroll=rememberScrollState()
    val rightScroll=rememberScrollState()
    val scope=rememberCoroutineScope()
    var problem by remember{mutableStateOf("")}
    fun refresh(){
        if(pc){
            if(pcLoading)return
            s.pcAccount=null
            pcQuery++
        }else if(!s.nai.status.usable)s.showToken() else s.refreshAccount()
    }
    fun submit(shortcut:Boolean=false){
        if(s.busy || checking || s.queueOpen)return
        if(inputs && s.sizeDraft!=null){
            problem="변경 중인 크기를 먼저 적용하거나 되돌려 주세요."
            scope.launch{leftScroll.animateScrollTo(leftScroll.maxValue);rightScroll.animateScrollTo(rightScroll.maxValue)}
            return
        }
        problem=""
        when(action){
            GenerationAction.CHECKING->return
            GenerationAction.TOKEN->{s.showToken();return}
            GenerationAction.RECEIPT->{s.pcQueue=true;s.queueOpen=true;return}
            GenerationAction.REFRESH->{refresh();return}
            GenerationAction.UNPRICED,GenerationAction.EXTRA,GenerationAction.PAID->if(shortcut){
                problem="비용이 발생할 수 있어요. 하단의 실행 버튼을 눌러 주세요."
                return
            }
            GenerationAction.FREE->Unit
        }
        runCatching{
            require(!s.db.prefs.contains("pending")){"이전 결과를 먼저 확인하세요"}
            val repeats=requireNotNull(repeatInput.toIntOrNull()?.takeIf{it in 1..100}){"연속 횟수는 1~100회예요"}
            require(pc==s.pcTarget && server==s.link.serverId){"실행 기기를 다시 확인해 주세요."}
            val request=prepareJob(s.draft,s.entries,s.editor,repeats)
            val live=if(pc)s.pcAccount else s.account
            if(live.freshQuoteAccount()==null || live!==account ||
                !pc && (s.nai.busy || !s.nai.status.usable || s.nai.status.reason.isNotBlank())){
                refresh()
                return
            }
            val now=estimate(request,s.editor,live)
            val extra=request.array("vibe_references").length()>0
            require(now.total(repeats)==quote.total(s.repeats) && extra==hasVibes){"예상 비용이 바뀌었어요. 새 금액을 확인하세요."}
            val expected=if(pc)desktopSelection(request,s.entries) else null
            val editor=s.editor.copyJson()
            val free=action==GenerationAction.FREE
            s.pcQueue=pc
            s.task{
                if(pc){
                    check(s.db.prefs.getString("server",null)==server){"PC 연결이 바뀌었어요."}
                    if(free){
                        val latest=s.db.desktopBalance()
                        s.pcAccount=latest
                        check(estimate(request,editor,latest).cost==0){"무료 조건이 바뀌어 PC에 전송하지 않았어요."}
                    }
                    s.db.submitDesktop(request,requireNotNull(expected))
                    s.liveSync.reconnect()
                }else s.db.schedule(request,free)
                s.lastRegistration=uid()
                ""
            }
        }.onFailure{problem=it.message?:"설정을 확인하세요"}
    }
    LaunchedEffect(s.draft,s.sizeDraft,repeatInput,s.editor,pc){problem=""}
    LaunchedEffect(s.submitIntent){if(s.submitIntent!=0){s.submitIntent=0;submit(true)}}
    val main:@Composable ()->Unit={
        BoxWithConstraints(Modifier.fillMaxWidth()){
            val room=maxWidth.value/androidx.compose.ui.platform.LocalDensity.current.fontScale
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Box(Modifier.weight(1f)){
                    CompactStrip(modes.values.toList(),modes.getValue(mode),tight=room<360){v->
                        s.edit{it.put("mode",modes.entries.first{pair->pair.value==v}.key)}
                    }
                }
                if(room>=349)Text(if(s.draftConflict==null)"저장됨" else "충돌",modifier=Modifier.clickable{s.tab=3},
                    fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if(mode!="txt2img")StudioPanel{SourcePanel(s)}
        if(inputs){
            StudioPanel{PromptEditor(s)}
            ReferenceCard(s)
        }
        if(mode=="director")StudioPanel{DirectorPanel(s)}
    }
    val extra:@Composable ()->Unit={
        if(inputs){
            StudioPanel{PeopleEditor(s)}
            StudioPanel{Parameters(s)}
        }
        if(s.db.prefs.contains("pending"))StudioPanel{
            Text("이전 버전의 생성 결과를 확인하지 못했어요. Anlas 사용 내역을 먼저 확인하세요.")
            OutlinedButton({s.task{check(s.db.prefs.edit().remove("pending").commit());"다음 생성 허용"}}){Text("확인했어요")}
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent{
        if(it.isCtrlPressed && (it.key==Key.Enter || it.key==Key.NumPadEnter) && it.type==KeyEventType.KeyDown){
            if(it.nativeKeyEvent.repeatCount==0)submit(true)
            true
        }else false
    }){
        val wide=maxWidth>=700.dp && inputs
        val short=maxHeight<455.dp
        val edge=if(maxWidth<345.dp)12.dp else 16.dp
        Column(Modifier.fillMaxSize()){
            Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal=edge),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                Column(Modifier.weight(if(wide)1.57f else 1f).verticalScroll(leftScroll).padding(bottom=20.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    main()
                    if(!wide)extra()
                }
                if(wide)Column(Modifier.weight(1f).verticalScroll(rightScroll).padding(bottom=20.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){extra()}
            }
            GenerateFooter(s,quote,repeatInput,{value->
                if(value.isEmpty() || value.length<=3 && value.all{it in '0'..'9'} && value.toIntOrNull() in 1..100){
                    repeatInput=value
                    s.repeats=value.toIntOrNull()?:1
                }
            },problem,{problem=""},short,action,account,pcIssue,::refresh){submit()}
        }
    }
    if(s.queueOpen)JobsDialog(s)
}
