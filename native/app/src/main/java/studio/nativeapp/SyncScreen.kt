package studio.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable fun Toggle(label:String,value:Boolean,enabled:Boolean=true,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Text(label,Modifier.weight(1f),color=if(enabled)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.76f))
        Switch(value,change,enabled=enabled)
    }
}

@Composable fun DeleteEntry(s:Studio,e:Entry,onDone:()->Unit,label:String="휴지통으로"){
    var confirm by remember{mutableStateOf(false)}
    TextButton({confirm=true},enabled=!s.busy&&e.live&&e.conflict.isEmpty(),
        colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text(label)}
    if(confirm){
        val count=if(e.kind=="person")s.entries.count{it.isDependent(e.id)} else 0
        AlertDialog(onDismissRequest={confirm=false},title={Text("휴지통으로 옮길까요?")},text={
            Text(e.name.take(75)+"\n\n"+(if(e.rev.isBlank())"아직 보내지 않은 자료는 이 기기에만 보관해요."
            else "다음 동기화 때 PC에도 반영해요. 동기화 화면에서 복구할 수 있어요.")+
                if(count>0)"\n연결된 의상과 세트 "+count+"개도 변경돼요." else "")
        },confirmButton={TextButton({
            confirm=false
            s.task{s.db.requestDelete(e);s.db.drafts.removeInactive(); "휴지통으로 옮겼어요"}
            onDone()
        }){Text("이동")}},dismissButton={TextButton({confirm=false}){Text("취소")}})
    }
}

@Composable fun Sync(s:Studio){
    val db=s.db
    val p=db.prefs
    var address by stored(s,"address")
    var auto by remember{mutableStateOf(p.getBoolean("auto",false))}
    var shared by remember{mutableStateOf(p.getBoolean("syncDraft",true))}
    var tab by rememberSaveable{mutableStateOf("연결")}
    val upgraded=db.hasPreviewArchive
    val conflict=s.all.filter{it.conflict.isNotBlank()}
    val trash=s.all.filter{e->!e.live && e.conflict.isBlank() && (e.state!="trash" || e.meta.text("root")==e.key)}
    val pending=s.all.filter{it.pending}
    val draftConflict=s.draftConflict
    val linked=s.link.linked
    val requested=s.link.pending
    var disconnecting by remember{mutableStateOf(false)}
    if(disconnecting)AlertDialog(
        onDismissRequest={disconnecting=false},
        title={Text("이 기기에서 PC 연결을 끊을까요?")},
        text={Text("자동 동기화를 끄고 폰에 저장된 PC 승인 정보를 지워요. 폰 자료와 전송 대기 중인 변경은 남아요.\n\n다시 연결할 때 같은 보관함에서 승인을 받아야 해요. PC에 남은 기기 승인은 PC 설정에서 해제할 수 있어요.")},
        dismissButton={TextButton({disconnecting=false}){Text("취소")}},
        confirmButton={TextButton({
            disconnecting=false
            s.task{
                db.disconnect()
                address=""
                auto=false
                s.connection=""
                s.pcQueue=false
                s.pcAccount=null
                SyncWorker.configure(db.ctx,false)
                "폰에 저장된 PC 승인 정보를 지웠어요"
            }
        },enabled=!s.busy&&!s.syncing,
            colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text("연결 끊기")}}
    )
    val draftPending=shared && db.drafts.pending && draftConflict==null
    val ready=!s.busy&&!s.syncing&&address.isNotBlank()
    val c=MaterialTheme.colorScheme
    val port=STUDIO_PORT
    val approvedAddress=linked && s.link.host==address
    val pendingAddress=requested && p.getString("pairingHost",null)==address
    val needsApproval=!approvedAddress && !pendingAddress
    Strip(listOf("연결","전송 대기","충돌","휴지통"),tab){tab=it}
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(16.dp),contentPadding=PaddingValues(bottom=40.dp)){
        if(tab=="연결"){
            item{
                Surface(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(18.dp),color=c.surfaceContainer){
                    Column(Modifier.padding(17.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Text(s.link.host?:"PC 연결",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                            SyncBadge(s,detail=true)
                        }
                        if(s.syncing)LinearProgressIndicator(Modifier.fillMaxWidth())
                        val last=s.link.last
                        if(last>0){
                            Note("최근 동기화  "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(last)))
                            Text(s.link.result,style=MaterialTheme.typography.bodySmall)
                        }else if(upgraded){
                            Column{
                                Note("본서버에서 이 폰을 새로 승인해요.\n시험판 자료는 폰에 따로 보관했어요.")
                                PreviewArchive(s,compact=true)
                            }
                        }else Note("PC에 연결하면 양쪽에서 바꾼 내용을 주고받아요.")
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            val counters=linkedMapOf("전송 대기" to pending.size+if(draftPending)1 else 0,
                                "충돌" to conflict.size+if(draftConflict==null)0 else 1,"휴지통" to trash.size)
                            for((label,n) in counters)TextButton({tab=label}){Text(label+" "+n)}
                        }
                    }
                }
            }
            item{
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Field(if(address.isNotBlank())"PC 주소" else "PC 주소   예) 192.168.0.5:"+port,address){address=it.trim().removePrefix("http://").trimEnd('/')}
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        OutlinedButton({val host=address;s.task{db.connect(host,true)}},enabled=ready,modifier=Modifier.weight(1f).heightIn(min=48.dp),
                            shape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                            border=androidx.compose.foundation.BorderStroke(1.dp,if(ready)c.primary else c.outline),
                            colors=ButtonDefaults.outlinedButtonColors(
                                containerColor=if(needsApproval&&ready)c.primary else androidx.compose.ui.graphics.Color.Transparent,
                                contentColor=if(needsApproval&&ready)c.onPrimary else c.primary,
                                disabledContentColor=c.onSurfaceVariant.copy(alpha=.78f))){Text("승인 요청")}
                        Button({val host=address;s.task{db.connect(host)}},enabled=ready&&!needsApproval,modifier=Modifier.weight(1f).heightIn(min=48.dp),
                            shape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                            colors=ButtonDefaults.buttonColors(disabledContainerColor=c.surfaceContainerHighest,disabledContentColor=c.onSurfaceVariant.copy(alpha=.78f))){
                            Text("지금 동기화")
                        }
                    }
                    Note(when{
                        address.isBlank()->"PC 주소를 입력하고 승인을 요청해요."
                        pendingAddress->"PC 설정에서 이 폰을 승인한 뒤 지금 동기화를 눌러요."
                        !linked&&p.contains("boundServer")->"이전에 사용한 PC 보관함의 주소로 다시 승인을 요청해요."
                        needsApproval->"PC 주소를 확인하고 승인 요청을 눌러요."
                        else->"연결된 PC의 주소를 바꾸면 같은 PC인지 다시 확인해요."
                    })
                    if(linked||requested)FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        if(linked)TextButton({
                            val host=p.getString("host","")!!
                            s.task{db.rescan();db.connect(host)}
                        },enabled=!s.busy&&!s.syncing){Text("전체 목록 다시 대조")}
                        TextButton({disconnecting=true},enabled=!s.busy&&!s.syncing,
                            colors=ButtonDefaults.textButtonColors(contentColor=c.error)){Text("연결 끊기")}
                    }
                }
            }
            item{
                HorizontalDivider()
                Toggle("자동 동기화",auto,enabled=linked){
                    auto=it
                    p.edit().putBoolean("auto",it).apply()
                    SyncWorker.configure(db.ctx,it)
                    if(it)s.liveSync.reconnect()
                }
                Note(if(linked)"앱을 열거나 다시 연결하면 바로 확인해요. 백그라운드에서는 Android가 허용할 때 연결해요." else "첫 동기화 후에 켤 수 있어요.")
                Toggle("생성 초안 함께 쓰기",shared){
                    shared=it
                    p.edit().putBoolean("syncDraft",it).apply()
                    if(it)s.liveSync.reconnect()
                }
                Note("연결 후 프롬프트, 인물, 의상과 생성 설정을 공유해요. API 키와 실행 대기열은 각 기기에 남아요.")
                if(db.drafts.backup!=null)OutlinedButton({
                    db.drafts.restoreBackup()
                    s.reloadDraft()
                    s.message="초안 보관본을 불러왔어요"
                },enabled=!s.busy){Text("이전 초안 보관본 불러오기")}
            }
            item{
                var mode by remember{mutableStateOf(p.getString("downloads","30")!!)}
                val map=mapOf("0" to "정보만 받기","preview" to "미리보기만 받기","30" to "최근 30장씩","200" to "최근 200장씩","all" to "모두 받기")
                OptionMenu("이미지 내려받기",map,mode){
                    mode=it
                    p.edit().putString("downloads",mode).apply()
                    if(auto)s.liveSync.reconnect()
                }
                if(mode=="preview")Note("최근 500장의 작은 미리보기를 한 번에 100장씩 받아요. 원본은 상세 화면에서 따로 받을 수 있어요. 미리보기는 캐시에 최대 64MB까지 보관해요.")
                Note("남은 공간 "+db.freeSpace()+"    /    받지 않은 원본 "+s.link.missing+"장")
            }
            item{
                CardSection("PC 연결 도움말",initial=false){
                    Note("PC의 랜스튜디오에서 설정을 열고 연결 기기에서 이 폰을 승인해요. 포트는 8787이에요.")
                    Note("PC의 설정에서 IP와 포트를 확인해요. HTTP를 사용하므로 신뢰할 수 있는 사설망 또는 Tailscale에서만 연결해요.")
                    Note("원본 전송이 중단되면 다음 동기화에서 이어받아요.")
                }
            }
        }else if(tab=="전송 대기"){
            item{Title("전송 대기 "+(pending.size+if(draftPending)1 else 0)+"건")}
            if(draftPending)item{Text("공유 초안 변경")}
            if(pending.isEmpty() && !draftPending)item{Note("아직 전송할 변경이 없어요.")}
            items(pending,key={it.key}){e->
                Card(Modifier.fillMaxWidth()){
                Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text(e.name.ifBlank{e.id}.take(100))
                    Note(when(e.state){"deleting"->"삭제 예정";"restoring"->"복구 예정";else->kinds[e.kind]?:"이미지"})
                    if(e.uploadHold.isNotBlank()){
                        Text("전송 보류",color=c.error,fontWeight=FontWeight.Bold)
                        Note(e.uploadHold+"\n자동 재전송은 멈춘 상태예요.")
                        OutlinedButton({s.task{db.resumeUpload(e);"다음 동기화 때 다시 시도해요"}},enabled=!s.busy&&!s.syncing){
                            Text("다시 전송 대기")
                        }
                    }
                }
                }
            }
        }else if(tab=="충돌"){
            if(draftConflict!=null)item{
                Card(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Title("생성 초안")
                        val remote=draftConflict.obj("draft")
                        val mine=db.drafts.current
                        val fields=draftConflict.array("conflicts").strings()
                        var phone by remember(draftConflict.toString()){mutableStateOf(emptySet<String>())}
                        Note("겹치지 않은 변경은 자동으로 합쳐요. 아래 항목은 어느 쪽을 쓸지 골라 주세요.")
                        for(field in fields){
                            Text(draftLabel(field),fontWeight=FontWeight.SemiBold)
                            VersionText("폰",draftPreview(field,mine,s.entries))
                            VersionText("PC",draftPreview(field,remote,s.entries))
                            if(field in draftConflict.array("unavailable").strings()){
                                Note("PC에서 이 항목을 찾지 못했어요. 우선 PC 선택을 사용하고, 필요한 항목을 보관함에서 다시 골라 주세요.")
                            }else Strip(listOf("PC","폰"),if(field in phone)"폰" else "PC"){
                                phone=if(it=="폰")phone+field else phone-field
                            }
                        }
                        Note("적용 전 초안은 이 기기에 한 개 보관해요.")
                        Button({s.task{db.drafts.chooseFields(phone,draftConflict);"초안 선택을 반영했어요"}},enabled=!s.busy&&!s.syncing){Text("선택한 값으로 합치기")}
                    }
                }
            }
            if(conflict.isEmpty()&&draftConflict==null)item{Note("충돌한 변경이 없어요.")}
            items(conflict,key={it.key}){e->EntryConflict(s,e)}
        }else{
            item{Title("휴지통 "+trash.size+"건");Note("인물 복구 시 연결된 의상과 세트도 복원해요. 임시보관이 만료된 이미지는 기기에 원본이 있으면 새 사본으로 복구할 수 있어요.")}
            items(trash,key={it.key}){e->
                Card(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(14.dp)){
                        Text(e.name.ifBlank{e.id}.take(120))
                        Note((kinds[e.kind]?:"이미지")+"  /  "+when(e.state){
                            "localTrash"->"폰에만 보관"
                            "expired"->"만료 또는 PC에 원본 없음"
                            "saved"->e.meta.text("source")+" 버전 보관본"
                            "restoring"->"복구 대기"
                            "deleting"->"삭제 전송 대기"
                            else->"휴지통  "+e.meta.text("deleted").take(10)
                        })
                        TrashActions(s,e)
                    }
                }
            }
        }
    }
}

fun draftLabel(key:String)=if(key.startsWith("parameters."))mapOf(
    "width" to "가로","height" to "세로","strength" to "변형 강도","noise" to "노이즈",
    "noise_schedule" to "노이즈 스케줄","sampler" to "샘플러","steps" to "스텝"
)[key.substringAfter('.')]?:reuseLabels[key.substringAfter('.')]?:key.substringAfter('.')
    else mapOf("first_connection" to "첫 연결","description_prompt" to "묘사","description_negative_prompt" to "묘사 네거티브",
    "quality_prompt" to "품질","quality_negative_prompt" to "품질 네거티브","character_preset_ids" to "인물",
    "character_outfit_ids" to "의상","quality_preset_id" to "그림체","parameters" to "생성 설정",
    "nsfw_enabled" to "NSFW","nsfw_prompt" to "NSFW 프롬프트","model" to "모델")[key]?:key

