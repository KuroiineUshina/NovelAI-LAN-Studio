package studio.nativeapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject

@Composable fun MoreScreen(s:Studio){
    if(s.tool !in listOf("정보","통계")){
        Strip(listOf("일반","저장소","연동"),if(s.tool in listOf("","설정"))"일반" else s.tool){
            s.tool=if(it=="일반")"설정" else it
        }
    }
    when(s.tool){
        "정보"->InspectScreen(s)
        "통계"->StatsScreen(s)
        "저장소"->StorageSettings(s)
        "연동"->ConnectionsScreen(s)
        else->Settings(s)
    }
}

@Composable fun StorageSettings(s:Studio){
    val db=s.db
    val images=s.entries.filter{it.kind=="image"&&db.file(it.id).isFile}
    var target by remember{mutableStateOf<File?>(null)}
    var onlyFavorites by remember{mutableStateOf(false)}
    val destination=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){tree->
        if(tree!=null){
            val list=images.filter{!onlyFavorites||it.data.optBoolean("favorite")}
            s.task{db.copyOriginals(tree,list).toString()+"장 복사와 원본 대조 완료"}
        }
    }
    val working=s.jobs.any{it.active}
    val current=db.root
    val volumes=remember(current){db.volumes()}
    Form{
        Title("이미지 저장 위치")
        Text(volumes[current]?:"저장소 연결 필요",fontWeight=FontWeight.SemiBold)
        var pathOpen by remember(current){mutableStateOf(false)}
        TextButton({pathOpen=!pathOpen},contentPadding=PaddingValues(vertical=4.dp)){Text(if(pathOpen)"상세 경로 숨기기" else "상세 경로 보기")}
        if(pathOpen)androidx.compose.foundation.text.selection.SelectionContainer{Note(current.path)}
        Note("사용 가능 "+db.freeSpace()+"  /  원본 "+images.size+"장")
        if(working)Note("생성 작업을 마치면 저장 위치를 바꿀 수 있어요")
        for((dir,name) in volumes)if(dir!=current){
            OutlinedButton({target=dir},enabled=!s.busy&&!s.syncing&&!working && current in volumes){Text(name+"로 이동")}
        }
        Note("앱 전용 저장소는 앱을 삭제할 때 함께 지워져요. PC 동기화나 폴더 복사로 원본을 보관할 수 있어요.")
        HorizontalDivider()
        Title("다른 폴더에 원본 보관")
        Note("이 기기에 있는 원본을 생성 정보와 함께 새 하위 폴더로 복사해요. 기존 파일은 변경하지 않아요.")
        Toggle("즐겨찾기만",onlyFavorites){onlyFavorites=it}
        val n=images.count{!onlyFavorites||it.data.optBoolean("favorite")}
        Button({destination.launch(null)},enabled=!s.busy && n>0,colors=actionColors()){Text("폴더 선택  /  "+n+"장 복사")}
        HorizontalDivider()
        Title("임시 보관 정책")
        Note("즐겨찾기와 PC 전송 대기 중인 원본은 유지해요. 동기화한 임시 이미지는 7일 뒤 목록에서 숨겨요. 휴대폰에 원본이 남아 있으면 휴지통에서 사본으로 복구할 수 있어요.")
        TextButton({s.tab=3}){Text("동기화와 휴지통 열기")}
        PreviewArchive(s)
    }
    target?.let{folder->AlertDialog(onDismissRequest={target=null},title={Text("저장 위치를 옮길까요?")},
        text={Text("이미지, 마스크와 편집 파일, 바이브 캐시를 복사하고 모든 파일이 일치해야 기존 기기 폴더에서 정리해요.\n\n"+folder.path)},
        confirmButton={TextButton({target=null;s.task{db.moveLibrary(folder).toString()+"개 파일을 옮겼어요"}},enabled=!s.busy&&!working){Text("이동")}},
        dismissButton={TextButton({target=null}){Text("취소")}})}
}

@Composable fun StatsScreen(s:Studio){
    var local by remember{mutableStateOf<JSONObject?>(null)}
    var pc by remember{mutableStateOf<JSONObject?>(null)}
    var device by remember{mutableStateOf("이 기기")}
    LaunchedEffect(s.all,s.jobs,s.busy){
        if(!s.busy)withContext(Dispatchers.IO){
            local=s.db.mobileStats()
            pc=s.db.setting("stats")?.let{JSONObject(it)}
        }
    }
    Form{
        Title("생성 통계")
        Strip(listOf("이 기기","PC 전체"),device){device=it}
        Note(if(device=="이 기기")"생성 수는 이 기기에서 만든 결과예요. 보관 수에는 PC에서 받은 원본도 포함해요."
            else "마지막 PC 집계에는 이미 업로드한 모바일 결과도 포함돼요. 두 수치를 합치지 않아요.")
        val data=if(device=="이 기기")local else pc
        if(data==null){
            if(device=="이 기기")LinearProgressIndicator(Modifier.fillMaxWidth())
            else{Note("PC 집계를 아직 받지 않았어요");Button({s.tab=3}){Text("동기화 열기")}}
        }else{
            Surface(Modifier.fillMaxWidth(),color=MaterialTheme.colorScheme.primaryContainer,shape=RoundedCornerShape(20.dp)){
                Column(Modifier.padding(20.dp)){
                    Text("전체 생성")
                    Text(data.optInt("lifetime").toString()+"장",fontSize=34.sp,fontWeight=FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    Text("오늘 "+data.optInt("today")+"장   /   최근 7일 "+data.optInt("last_7_days")+"장")
                }
            }
            val daily=data.array("daily").objects()
            val peak=(daily.maxOfOrNull{it.optInt("count")}?:0).coerceAtLeast(1)
            Text("최근 일주일",fontWeight=FontWeight.SemiBold)
            for(day in daily){
                val n=day.optInt("count")
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Text(day.text("date").takeLast(5),Modifier.width(52.dp),style=MaterialTheme.typography.labelLarge)
                    Box(Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)){
                        Box(Modifier.fillMaxWidth(n.toFloat()/peak).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.primary))
                    }
                    Text(n.toString(),Modifier.widthIn(min=34.dp))
                }
            }
            HorizontalDivider()
            Text("임시 "+data.optInt("temporary")+"장   /   즐겨찾기 "+data.optInt("favorites")+"장")
            if(device!="이 기기")TextButton({
                s.task{
                    val fresh=s.db.currentPeer().json("/api/stats")
                    s.db.store("stats",fresh.toString())
                    pc=fresh
                    "PC 통계를 새로 받았어요"
                }
            },enabled=!s.busy){Text("PC 통계 새로고침")}
        }
    }
}

@Composable fun ConnectionsScreen(s:Studio){
    Form{
        CardSection("Discord","웹훅 등록과 수정"){DiscordSettings(s)}
        CardSection("PC 연결","기기 승인과 Tailscale"){
            Text(s.link.host?:"아직 등록한 PC가 없어요")
            Note("PC와 가까이 있을 때는 사설 IP를, 밖에서는 두 기기에서 Tailscale을 켜고 PC의 Tailscale IP를 입력해요. 주소가 바뀌면 같은 PC인지 다시 확인해요.")
            Button({s.tab=3}){Text("연결 관리")}
        }
        CardSection("Claude와 PC 설정","데스크톱 전용 기능",false){
            Note("PC의 랜스튜디오 설정에서 Claude MCP 등록 상태와 최근 요청을 보고 프롬프트 스킬을 설치할 수 있어요. 기기 승인 취소, PC 이미지 폴더 변경과 Windows 시작 설정도 PC에서 관리해요.")
            Note("폰에서 바로 Claude로 묘사를 만들려면 설정에서 Claude 모델과 API 키를 등록해요.")
        }
    }
}
