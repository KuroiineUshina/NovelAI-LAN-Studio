package studio.nativeapp

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

typealias PhotoSave=(entry:Entry,clean:Boolean,pickFolder:Boolean)->Unit

@Composable fun rememberPhotoSave(s:Studio):PhotoSave{
    var pending by rememberSaveable{mutableStateOf<String?>(null)}
    var removeInfo by rememberSaveable{mutableStateOf(false)}
    val create=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val uri=result.data?.data
        val key=pending
        val clean=removeInfo
        pending=null
        if(key!=null && result.resultCode==Activity.RESULT_OK && uri!=null){
            s.viewModelScope.launch{
                while(s.busy)delay(60)
                s.task{
                    val photo=checkNotNull(s.db.find(key)?.takeIf{it.live}){"원본을 다시 선택해 주세요."}
                    s.db.writeImage(uri,photo,clean)
                    if(clean)"선택한 폴더에 정보를 지운 PNG를 저장했어요" else "선택한 폴더에 원본을 저장했어요"
                }
            }
        }
    }
    return {e,clean,folder->
        if(!s.busy && pending==null){
            if(!folder && Build.VERSION.SDK_INT>=29){
                s.task{
                    try{s.db.saveToAlbum(e,clean)}
                    catch(_:java.io.IOException){error("사진첩 저장에 실패했어요. 저장 공간을 확인하세요.")}
                    catch(_:SecurityException){error("사진첩에 저장할 수 없어요. 정보와 편집에서 폴더를 선택하세요.")}
                    if(clean)"사진첩의 LAN Studio에 정보를 지운 PNG를 저장했어요" else "사진첩의 LAN Studio에 원본을 저장했어요"
                }
            }else{
                pending=e.key
                removeInfo=clean
                val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type=e.exportType(clean)
                    putExtra(Intent.EXTRA_TITLE,e.exportName(clean))
                }
                runCatching{create.launch(intent)}.onFailure{pending=null;s.message="파일을 저장할 앱을 찾을 수 없어요."}
            }
        }
    }
}

internal fun Studio.togglePhotoFavorite(e:Entry){
    val enabled=!e.data.optBoolean("favorite")
    task{
        db.annotate(e,e.tags().toList(),enabled)
        ""
    }
}

@Composable fun PhotoPair(s:Studio,e:Entry,verb:String,compact:Boolean=false,onAction:(Boolean)->Unit){
    val accessible=s.db.file(e.id).isFile || s.link.linked && e.rev.isNotBlank()
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(if(compact)4.dp else 8.dp),
        verticalAlignment=Alignment.CenterVertically){
        for(clean in listOf(false,true)){
            val full=if(clean)"정보 제거 "+verb else "원본 "+verb
            val c=MaterialTheme.colorScheme
            val colors=if(verb=="저장")ButtonDefaults.filledTonalButtonColors(
                containerColor=if(clean)c.secondaryContainer else c.surfaceContainerHighest,
                contentColor=if(clean)c.onSecondaryContainer else c.onSurface
            )else ButtonDefaults.filledTonalButtonColors(containerColor=c.surfaceContainerHigh,contentColor=c.onSurface)
            FilledTonalButton({onAction(clean)},
                Modifier.weight(if(compact && clean)1.36f else if(clean)1.1f else 1f).heightIn(min=if(compact)40.dp else 44.dp)
                    .testTag("photo-"+verb+"-"+(if(clean)"clean-" else "original-")+e.id)
                    .semantics{contentDescription=full},
                enabled=!s.busy && accessible,colors=colors,
                contentPadding=PaddingValues(horizontal=2.dp,vertical=6.dp),shape=RoundedCornerShape(10.dp)){
                Text(full,fontSize=if(compact)11.sp else 14.sp,lineHeight=17.sp,
                    fontWeight=FontWeight.SemiBold,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable fun PhotoQuickActions(s:Studio,e:Entry,save:PhotoSave){
    BoxWithConstraints(Modifier.fillMaxWidth()){
        if(maxWidth>=600.dp){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Box(Modifier.weight(1f)){PhotoPair(s,e,"저장"){save(e,it,false)}}
                Box(Modifier.weight(1f)){PhotoPair(s,e,"복사"){s.shareFile(e,it,true)}}
            }
        }else Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
            PhotoPair(s,e,"저장"){save(e,it,false)}
            PhotoPair(s,e,"복사"){s.shareFile(e,it,true)}
        }
    }
}
