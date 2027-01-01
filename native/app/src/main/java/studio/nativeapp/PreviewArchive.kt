package studio.nativeapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable fun PreviewArchive(s:Studio,compact:Boolean=false){
    val db=s.db
    if(!db.hasPreviewArchive)return
    var snapshot by remember{mutableStateOf<FormerLibrary?>(null)}
    val destination=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){tree->
        val images=snapshot?.originals.orEmpty()
        if(tree!=null && images.isNotEmpty()){
            snapshot=null
            s.task{
                val n=Library(db.ctx,"").use{it.copyOriginals(tree,images)}
                "시험판 원본 "+n+"장 복사 완료"
            }
        }
    }
    val open={s.task{snapshot=db.readFormerLibrary();""}}
    if(compact){
        TextButton(open,enabled=!s.busy,contentPadding=PaddingValues(horizontal=4.dp)){Text("시험판 자료 보기")}
    }else{
        HorizontalDivider()
        Title("시험판 자료")
        Note("이 폰에 남은 자료를 읽거나 복사할 수 있어요. 정식 보관함과 따로 보관하며 PC에 보내지 않아요.")
        OutlinedButton(open,enabled=!s.busy){Text("시험판 자료 보기")}
    }
    val data=snapshot?:return
    val saved=data.entries.filter{it.kind!="image"}
    AlertDialog(onDismissRequest={snapshot=null},title={Text("시험판 자료")},text={
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=460.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{
                Note("프리셋 "+saved.size+"개  /  기기 원본 "+data.originals.size+"장")
                if(data.pendingJob)Note("시험판에 완료를 확인하지 못한 작업이 있어요. 자동으로 실행되지 않아요.")
            }
            if(data.originals.isNotEmpty())item{
                OutlinedButton({destination.launch(null)},enabled=!s.busy){Text("원본을 다른 폴더에 복사")}
                Note("생성 정보를 포함한 원본을 복사해요.")
            }
            data.draft?.let{d->
                item{
                    CopyBlock(s,"묘사",d.text("description_prompt"))
                    CopyBlock(s,"묘사 네거티브",d.text("description_negative_prompt"))
                    CopyBlock(s,"품질",d.text("quality_prompt"))
                    CopyBlock(s,"품질 네거티브",d.text("quality_negative_prompt"))
                }
            }
            items(saved,key={it.key}){e->
                HorizontalDivider()
                Text((kinds[e.kind]?:e.kind)+"  /  "+e.name,style=MaterialTheme.typography.titleSmall)
                CopyBlock(s,"프롬프트",e.data.text("prompt"))
                CopyBlock(s,"네거티브",e.data.text("negative_prompt"))
                if(e.kind=="set"){
                    val members=e.data.array("preset_ids").strings().mapNotNull{id->saved.firstOrNull{it.key=="person/"+id}?.name}
                    Note(members.joinToString(", "))
                }
            }
        }
    },confirmButton={TextButton({snapshot=null}){Text("닫기")}})
}
