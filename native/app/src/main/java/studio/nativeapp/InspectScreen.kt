package studio.nativeapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable fun CopyBlock(s:Studio,name:String,value:String){
    if(value.isBlank())return
    Column(Modifier.fillMaxWidth()){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(name,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
            TextButton({s.db.ctx.copyText(name,value);s.message=name+" 복사 완료"}){Text("복사")}
        }
        SelectionContainer{
            Text(value,Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp),style=MaterialTheme.typography.bodyMedium)
        }
    }
}
@Composable fun InspectScreen(s:Studio){
    var save by remember{mutableStateOf(false)}
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->if(uri!=null)s.readInfo(uri)}
    Form{
        Title("이미지 정보")
        if(s.inspected==null)Surface(onClick={pick.launch("image/*")},enabled=!s.busy,
            shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainer){
            Column(Modifier.fillMaxWidth().padding(horizontal=22.dp,vertical=34.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
                Surface(shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.primaryContainer){
                    Box(Modifier.padding(17.dp)){StudioIcon(2)}
                }
                Text("눌러서 이미지를 선택해요",fontWeight=FontWeight.SemiBold)
                Note("PNG, JPEG, WebP  /  최대 20MB")
            }
        }
        Note("붙여넣기, 끌어 놓기, 다른 앱의 공유 메뉴도 지원해요. 생성 정보만 확인하면 원본을 저장하거나 PC로 보내지 않아요.")
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button({pick.launch("image/*")},enabled=!s.busy){Text("이미지 선택")}
            OutlinedButton({s.pasteInfo()},enabled=!s.busy){Text("붙여넣기")}
            if(s.inspected!=null)TextButton({s.inspectorBytes=null;s.inspected=null;save=false}){Text("비우기")}
        }
        s.inspected?.let{info->
            val bytes=s.inspectorBytes
            AsyncImage(bytes,"검사한 이미지",Modifier.fillMaxWidth().heightIn(max=290.dp).clip(RoundedCornerShape(16.dp)))
            Text(info.format+"  /  "+info.width+" × "+info.height)
            if(bytes!=null)FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for((key,label) in modes)if(key!="txt2img")OutlinedButton({
                    s.task{val id=s.db.importAsset(bytes);s.setSource(id,key);"편집용으로 가져왔어요"}
                },enabled=!s.busy){Text(label)}
            }
            val meta=info.metadata
            if(meta==null)Note("지원하는 형식의 생성 정보가 없어요")
            else{
                Title(meta.text("source")+"  "+meta.text("model_label"))
                val draft=remember(meta){infoDraft(meta)}
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button({save=true},enabled=draft.text("quality_prompt").isNotBlank()&&!s.busy){Text("그림체로 저장")}
                    OutlinedButton({
                        s.modify{it.put("description_prompt",draft.text("quality_prompt")).put("description_negative_prompt",draft.text("quality_negative_prompt"))}
                        s.edit{it.put("mode","txt2img")}
                        s.tab=0;s.message="묘사와 네거티브를 가져왔어요"
                    },enabled=draft.text("quality_prompt").isNotBlank()&&!s.busy){Text("묘사로 적용")}
                }
                if(meta.text("prompt").length>32000 || meta.text("negative_prompt").length>32000)
                    Note("가져오기는 각 32,000자까지 가능해요. 아래에서 전체를 복사할 수 있어요.")
                CopyBlock(s,"프롬프트",meta.text("prompt"))
                CopyBlock(s,"네거티브",meta.text("negative_prompt"))
                meta.array("characters").objects().forEachIndexed{i,ch->
                    CopyBlock(s,"인물 "+(i+1),ch.text("prompt"))
                    CopyBlock(s,"인물 "+(i+1)+" 네거티브",ch.text("negative_prompt"))
                    if(ch.has("center"))Note("위치 "+ch.obj("center"))
                }
                if(meta.obj("parameters").length()>0)CopyBlock(s,"생성 설정",meta.obj("parameters").toString(2))
                if(save)QualitySave(s,draft){save=false}
            }
            if(info.camera.isNotEmpty()){
                HorizontalDivider()
                Title("카메라 EXIF")
                info.camera.forEach{(key,value)->Row(Modifier.fillMaxWidth()){Text(key,Modifier.weight(.42f));Text(value,Modifier.weight(.58f))}}
            }
        }
    }
}
