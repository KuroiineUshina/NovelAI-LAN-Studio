package studio.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.*
@Composable fun JobNotificationSettings(){
    val ctx=androidx.compose.ui.platform.LocalContext.current
    TextButton({
        val intent=android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,ctx.packageName)
        runCatching{ctx.startActivity(intent)}.onFailure{
            runCatching{ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package",ctx.packageName,null)))}
        }
    }){Text("생성 알림 설정")}
}

@Composable fun JobsDialog(s:Studio) {
    val linked=s.link.linked
    val pc=s.pcQueue && linked
    var remote by remember{mutableStateOf<List<Job>?>(null)}
    var poll by remember{mutableIntStateOf(0)}
    var failure by remember{mutableStateOf("")}
    var uncertain by remember{mutableStateOf(s.db.prefs.getString("unconfirmedPcJob",null))}
    var missing by remember{mutableStateOf(false)}
    var stop by remember{mutableStateOf<String?>(null)}
    var confirmMissing by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(pc,poll){
        if(pc){
            failure=""
            try{
                val peer=withContext(Dispatchers.IO){s.db.currentPeer()}
                if(uncertain!=null){
                    missing=!withContext(Dispatchers.IO){s.db.lookupDesktopReceipt(peer)}
                    uncertain=s.db.prefs.getString("unconfirmedPcJob",null)
                }
                do{
                    val before=remote?.any{it.active}==true
                    remote=withContext(Dispatchers.IO){s.db.desktopJobs(peer)}
                    if(before && remote?.none{it.active}==true)s.liveSync.reconnect()
                    if(remote?.none{it.active}==true)break
                    delay(2800)
                }while(isActive)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){failure="PC 대기열을 확인할 수 없어요. PC 연결을 확인하세요."}
        }
    }
    Dialog(onDismissRequest={s.queueOpen=false}){
        Surface(shape=RoundedCornerShape(22.dp)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Title("생성 대기열")
                if(linked)Strip(listOf("이 기기","PC"),if(pc)"PC" else "이 기기"){s.pcQueue=it=="PC"}
                val queue=if(pc)remote.orEmpty() else s.jobs
                LazyColumn(Modifier.weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    item{Note("중단을 누르면 이미 실행 중인 회차까지 저장해요.")}
                    if(pc){
                        if(uncertain!=null)item{
                            Note(if(missing)"해당 요청 번호로 접수된 작업을 찾지 못했어요. PC에서 사용 내역을 확인하세요." else "이전 요청이 접수됐는지 확인 중이에요.")
                            if(missing)TextButton({confirmMissing=true}){Text("사용 내역을 확인했어요")}
                        }
                        if(failure.isNotEmpty())item{Text(failure,color=MaterialTheme.colorScheme.error)}
                        if(remote==null && failure.isEmpty())item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                        item{
                            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                TextButton({poll++}){Text("새로고침")}
                                OutlinedButton({
                                    s.queueOpen=false
                                    s.task{s.db.connect(s.db.prefs.getString("host","").orEmpty())}
                                },enabled=!s.syncing&&!s.busy){Text("결과 동기화")}
                            }
                        }
                    }
                    if(queue.isEmpty() && (!pc||remote!=null))item{Text("등록된 작업이 없어요")}
                    items(queue,key={it.id}){j->
                        Text(j.label+"   "+j.completed+" / "+j.planned+"회   "+j.images+"장",fontWeight=FontWeight.Bold)
                        Text(j.request.text("description_prompt").ifBlank{modes[j.request.text("mode")].orEmpty()},maxLines=2)
                        Note(models[j.request.text("model")]?:j.request.text("model"))
                        if(j.detail.isNotEmpty())Note(j.detail)
                        if(!pc && j.status=="failed" && !s.nai.status.usable)TextButton({s.queueOpen=false;s.showToken()}){Text("토큰 설정")}
                        if(j.active)OutlinedButton({
                            if(pc)stop=j.id else s.task{s.db.stopJob(j.id);"중단 요청 완료"}
                        },enabled=!j.cancelled&&!s.busy){Text("중단")}
                        HorizontalDivider()
                    }
                }
                TextButton({s.queueOpen=false},modifier=Modifier.align(Alignment.End)){Text("닫기")}
            }
        }
    }
    stop?.let{id->AlertDialog(onDismissRequest={stop=null},title={Text("PC 작업을 중단할까요?")},
        text={Text("다른 기기에서 등록한 작업일 수도 있어요.")},
        confirmButton={TextButton({
            stop=null
            scope.launch{
                try{withContext(Dispatchers.IO){s.db.cancelDesktop(id)};poll++}
                catch(e:CancellationException){throw e}
                catch(_:Exception){failure="중단 요청을 확인하지 못했어요. 새로고침으로 상태를 확인하세요."}
            }
        }){Text("중단")}},dismissButton={TextButton({stop=null}){Text("취소")}})}
    if(confirmMissing)AlertDialog(onDismissRequest={confirmMissing=false},title={Text("새 작업 등록을 허용할까요?")},
        text={Text("PC가 이전 요청을 뒤늦게 처리할 수 있어요. 같은 요청을 다시 보내면 비용이 두 번 나갈 수 있어요.")},
        confirmButton={TextButton({
            uncertain?.let{s.db.acknowledgeMissingReceipt(it)}
            uncertain=null
            confirmMissing=false
        }){Text("확인했어요")}},dismissButton={TextButton({confirmMissing=false}){Text("취소")}})
}

