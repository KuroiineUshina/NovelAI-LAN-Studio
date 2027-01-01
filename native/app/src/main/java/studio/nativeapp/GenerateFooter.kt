package studio.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val StudioPurple=Color(0xFF5F4FD6)

@Composable fun CompactStrip(options:List<String>,current:String,tight:Boolean=false,select:(String)->Unit){
    val scheme=MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(),color=scheme.surfaceContainerHighest,shape=RoundedCornerShape(10.dp)){
        Row(Modifier.padding(3.dp)){
            options.forEach{value->
                val active=current==value
                Surface({select(value)},Modifier.weight(when(value){"변형"->.69f;"새 이미지"->1.26f;"디렉터"->.9f;else->1.05f})
                    .semantics{selected=active;role=Role.RadioButton},
                    shape=RoundedCornerShape(7.dp),color=if(active)scheme.secondaryContainer else Color.Transparent){
                    Box(Modifier.heightIn(min=34.dp).padding(vertical=5.dp),contentAlignment=Alignment.Center){
                        Text(value,fontWeight=FontWeight.SemiBold,fontSize=if(tight)12.sp else 13.sp,lineHeight=17.sp,
                            textAlign=TextAlign.Center,color=if(active)scheme.onSecondaryContainer else scheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
@Composable fun CompactMenu(options:Map<String,String>,selected:String,pick:(String)->Unit){
    var expanded by remember{mutableStateOf(false)}
    Box{
        Surface({expanded=true},shape=RoundedCornerShape(8.dp),color=MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier=Modifier.semantics{contentDescription="모델"}){
            Row(Modifier.padding(horizontal=13.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)){
                Text(options.getValue(selected),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                Chevron(expanded)
            }
        }
        DropdownMenu(expanded,{expanded=false}){
            for((k,v)in options)DropdownMenuItem(text={Text(v)},onClick={expanded=false;pick(k)})
        }
    }
}
@Composable fun Reveal(label:String,detail:String,open:Boolean,toggle:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=40.dp).clickable{toggle()},verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(9.dp)){
        Text(label,fontSize=14.sp,fontWeight=FontWeight.Bold)
        Text(detail,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp,modifier=Modifier.weight(1f))
        Chevron(open)
    }
}

@Composable fun ReferenceCard(s:Studio){
    val mode=s.editor.text("reference","none")
    var add by rememberSaveable{mutableStateOf(false)}
    StudioPanel{
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text("레퍼런스",fontSize=16.sp,fontWeight=FontWeight.Bold)
            Box(Modifier.weight(1f)){
                CompactStrip(listOf("캐릭터","바이브"),if(mode=="vibe")"바이브" else "캐릭터",true){v->
                    s.edit{it.put("reference",if(v=="바이브")"vibe" else "precise")}
                }
            }
            Surface({
                add=!add
                if(add && mode=="none")s.edit{it.put("reference","precise")}
            },shape=RoundedCornerShape(8.dp),color=MaterialTheme.colorScheme.surfaceContainerHighest){
                Text(if(add)"닫기" else "＋ 추가",fontSize=13.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(horizontal=10.dp,vertical=11.dp))
            }
        }
        if(mode!="none"){
            val field=if(mode=="vibe")"vibes" else "references"
            val size=s.editor.array(field).length()
            if(size>0 || add || mode=="vibe" && s.draft.isV5())ReferencePanel(s,showAdd=add)
            if(size>0 || add || mode=="vibe")TextButton({s.edit{it.put("reference","none")};add=false}){Text("레퍼런스 끄기")}
        }
    }
}

@Composable private fun Metric(title:String,value:String,modifier:Modifier=Modifier,color:Color=MaterialTheme.colorScheme.onSurface){
    Column(modifier,verticalArrangement=Arrangement.spacedBy(2.dp)){
        Text(title,fontSize=11.sp,lineHeight=15.sp,fontWeight=FontWeight.SemiBold,color=MaterialTheme.colorScheme.onSurfaceVariant,
            overflow=TextOverflow.Ellipsis,maxLines=1)
        Text(value,fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Bold,color=color,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
@Composable fun GenerateFooter(s:Studio,quote:Estimate,repeatInput:String,changeRepeat:(String)->Unit,
    issue:String,clear:()->Unit,short:Boolean,action:GenerationAction,acc:org.json.JSONObject?,
    pcIssue:String,refresh:()->Unit,submit:()->Unit){
    val c=MaterialTheme.colorScheme
    val status=s.nai.status
    val pc=s.pcTarget
    val linked=s.link.linked
    val recent=if(pc)null else s.jobs.firstOrNull()
    val accountIssue=if(pc)pcIssue else status.reason
    val checking=action==GenerationAction.CHECKING
    val left=when{
        checking->"조회 중"
        !pc && !status.stored->"토큰 필요"
        !pc && !status.usable->"인증 확인"
        accountIssue.isNotBlank()->"조회 실패"
        acc==null->"다시 조회"
        else->acc.text("remaining_anlas","확인 필요")
    }
    val percent=acc?.optInt("usage_percent",-1)?:-1
    val limit=when{
        acc==null->"확인 필요"
        acc.optInt("tier")<3 || !acc.optBoolean("active")->"Opus 전용"
        acc.optBoolean("usage_is_negative")->"소진"
        percent>=0->percent.toString()+"%"
        else->"확인 필요"
    }
    val total=quote.total(s.repeats)
    val amount=when{
        repeatInput.isEmpty()->"횟수 확인"
        s.sizeDraft!=null && usesPrompt(s.editor.text("mode","txt2img"))->"크기 확인"
        total==null || acc==null->"확인 필요"
        action==GenerationAction.EXTRA->total.toString()+" + α"
        total==0->"무료"
        else->total.toString()+" Anlas"
    }
    val label=when(action){
        GenerationAction.RECEIPT->"PC 접수 확인"
        GenerationAction.CHECKING->"조회 중"
        GenerationAction.TOKEN->"토큰 설정"
        GenerationAction.REFRESH->"잔액 다시 조회"
        GenerationAction.UNPRICED->"비용 미확인 실행"
        GenerationAction.EXTRA->"추가 비용 허용 후 생성"
        GenerationAction.PAID->if(pc)"PC 생성  "+amount else "생성  "+amount
        GenerationAction.FREE->if(pc)"PC 생성" else "생성"
    }
    val receipt=s.lastRegistration
    LaunchedEffect(receipt){
        if(receipt.isNotBlank()){
            kotlinx.coroutines.delay(1750)
            if(s.lastRegistration==receipt)s.lastRegistration=""
        }
    }
    fun queue(){s.pcQueue=pc || s.link.uncertainJob;s.queueOpen=true}
    val metrics:@Composable ()->Unit={
        BoxWithConstraints(Modifier.fillMaxWidth()){
            val tiny=maxWidth.value/androidx.compose.ui.platform.LocalDensity.current.fontScale<330f
            val device:@Composable ()->Unit={
                Box(Modifier.width(if(tiny)108.dp else 119.dp)){
                    CompactStrip(listOf("이 기기","PC"),if(pc)"PC" else "이 기기",true){
                        if(!s.busy){s.chooseTarget(it=="PC");s.lastRegistration=""}
                    }
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min=if(short)33.dp else 45.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(if(linked)5.dp else 7.dp)){
                if(linked)device()
                Metric(if(linked)"예상" else "예상 소모",amount,Modifier.weight(1.18f),if(amount=="무료")c.secondary else c.onSurface)
                if(!short || linked)Metric("잔액",left,Modifier.weight(.96f).clickable{if(pc)refresh() else s.showToken()})
                if(!linked || !tiny)Column(Modifier.weight(1f)){
                    Metric(if(linked)"V5 한도" else "V5 무료 한도",limit)
                    if(percent>=0)LinearProgressIndicator(progress={if(limit=="소진")0f else percent.coerceIn(0,100)/100f},
                        modifier=Modifier.fillMaxWidth().height(3.dp))
                }
                IconButton(refresh,modifier=Modifier.size(34.dp).semantics{contentDescription="Anlas 새로고침"},
                    enabled=!checking&&!s.busy){Text("↻",fontSize=23.sp,color=c.onSurfaceVariant)}
            }
        }
    }
    val controls:@Composable ()->Unit={
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text("연속",color=c.onSurfaceVariant,fontSize=12.sp,fontWeight=FontWeight.SemiBold)
            BasicTextField(repeatInput,changeRepeat,modifier=Modifier.width(48.dp).heightIn(min=48.dp)
                .background(c.surfaceContainerHighest,RoundedCornerShape(10.dp)).semantics{contentDescription="연속 횟수"},
                singleLine=true,cursorBrush=SolidColor(c.primary),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                textStyle=MaterialTheme.typography.bodyLarge.copy(color=c.onSurface,textAlign=TextAlign.Center,fontWeight=FontWeight.Bold),
                decorationBox={inner->Box(contentAlignment=Alignment.Center){inner()}})
            Surface({queue()},shape=RoundedCornerShape(10.dp),color=c.surfaceContainerHighest,modifier=Modifier.testTag("open-queue")){
                val active=if(pc)0 else s.jobs.count{it.active}
                Text(when{ s.link.uncertainJob->"접수 확인";receipt.isNotBlank()->"등록됨";active>0->"진행 "+active;else->"대기열" },
                    Modifier.heightIn(min=48.dp).padding(horizontal=10.dp,vertical=14.dp),fontSize=13.sp,lineHeight=19.sp,fontWeight=FontWeight.SemiBold)
            }
            Button(submit,enabled=!s.busy && !checking,modifier=Modifier.testTag("create-image").weight(1f).heightIn(min=48.dp),
                shape=RoundedCornerShape(11.dp),colors=actionColors(),contentPadding=PaddingValues(horizontal=5.dp,vertical=9.dp)){
                Text(label,fontWeight=FontWeight.Bold,fontSize=if(label.length>=8)14.sp else 16.sp,lineHeight=18.sp,textAlign=TextAlign.Center)
            }
        }
    }
    Surface(color=c.surface,shadowElevation=5.dp){
        Column{
            HorizontalDivider(color=c.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=if(short)5.dp else 10.dp),
                verticalArrangement=Arrangement.spacedBy(if(short)3.dp else 8.dp)){
                val lastFailure=recent!=null && (recent.status in setOf("failed","uncertain") || recent.status=="cancelled" && recent.detail.isNotEmpty()) && s.hiddenJob!=recent.id
                val error=when{
                    issue.isNotEmpty()->issue
                    lastFailure->recent!!.detail.ifBlank{"생성 결과를 대기열에서 확인하세요."}
                    accountIssue.isNotEmpty() && !short->accountIssue
                    action==GenerationAction.EXTRA->"바이브 인코딩 비용이 추가될 수 있어요."
                    action==GenerationAction.UNPRICED->"예상 비용을 계산할 수 없어요. 실행 시 Anlas가 차감될 수 있어요."
                    else->""
                }
                if(error.isNotBlank()){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(error,fontSize=12.sp,lineHeight=17.sp,color=c.error,maxLines=if(short)1 else 2,
                            overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f).clickable{
                                when{issue.isNotEmpty()->clear();lastFailure->queue();else->refresh()}
                            })
                        if(lastFailure || issue.isNotEmpty())Text("닫기",fontSize=12.sp,
                            modifier=Modifier.clickable{if(issue.isNotEmpty())clear() else s.hiddenJob=recent?.id}.padding(7.dp))
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth()){
                    if(maxWidth>650.dp)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(24.dp)){
                        Box(Modifier.weight(1f)){metrics()}
                        Box(Modifier.weight(1f)){controls()}
                    }else Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        if(!short || linked)metrics() else Text("예상 소모  "+amount,fontSize=12.sp,lineHeight=15.sp)
                        controls()
                    }
                }
            }
        }
    }
}
