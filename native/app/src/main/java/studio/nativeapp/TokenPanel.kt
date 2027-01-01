package studio.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONObject

fun Studio.showToken(){
    tool="설정"
    tab=4
}

@Composable fun freshAccount(s:Studio,pc:Boolean=false):JSONObject?{
    val account=if(pc)s.pcAccount else s.account
    val expiry=account?.optLong("refreshed")?:0L
    var expired by remember(expiry,pc){mutableStateOf(account.freshQuoteAccount()==null)}
    LaunchedEffect(expiry,pc){
        if(!expired){
            delay((expiry+60001L-System.currentTimeMillis()).coerceIn(0L,60001L))
            expired=true
        }
    }
    if(!pc && (s.nai.status.reason.isNotEmpty() || s.nai.busy))return null
    return if(expired)null else account.freshQuoteAccount()
}

@Composable fun StudioPanel(content:@Composable ColumnScope.()->Unit){
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surfaceContainer){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
    }
}

@Composable fun TokenPanel(s:Studio){
    val nai=s.nai
    val info=nai.status
    val c=MaterialTheme.colorScheme
    val working=s.jobs.any{it.active}
    var value by remember{mutableStateOf("")}
    var deleting by remember{mutableStateOf(false)}
    val focus=LocalFocusManager.current
    fun save(){
        if(value.isBlank() || nai.busy || working || s.busy)return
        focus.clearFocus()
        nai.save(value){value=""}
    }
    StudioPanel{
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("NovelAI",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f),fontSize=18.sp)
            if(info.stored)TextButton({deleting=true},enabled=!nai.busy&&!working&&!s.busy,contentPadding=PaddingValues(4.dp)){
                Text("토큰 삭제",color=c.error)
            }
        }
        Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("API 토큰",fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Text(info.label,fontSize=13.sp,color=when{
                info.state==TokenState.VERIFIED->c.secondary
                !info.usable && info.stored->c.error
                else->c.onSurfaceVariant
            })
        }
        TextField(value,{value=it;nai.clearNotice()},modifier=Modifier.fillMaxWidth().testTag("nai-credential"),
            singleLine=true,enabled=!nai.busy&&!working,
            placeholder={Text(if(info.stored)"새 토큰을 입력해 교체" else "Persistent API Token 붙여넣기",fontSize=14.sp)},
            visualTransformation=PasswordVisualTransformation(),
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false,imeAction=ImeAction.Done),
            keyboardActions=KeyboardActions(onDone={save()}),shape=RoundedCornerShape(9.dp),colors=studioFieldColors())
        Button({save()},modifier=Modifier.fillMaxWidth().heightIn(min=46.dp),colors=actionColors(),shape=RoundedCornerShape(10.dp),
            enabled=value.isNotBlank()&&!nai.busy&&!s.busy&&!working){
            Text(when{nai.busy->nai.action;info.stored->"토큰 교체";else->"토큰 저장"},fontWeight=FontWeight.Bold)
        }
        if(nai.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(nai.notice.isNotBlank())Text(nai.notice,fontSize=14.sp,color=c.error)
        if(!nai.busy && info.reason.isNotEmpty() && nai.notice.isBlank())Text(info.reason,fontSize=14.sp,color=c.error)
        if(working)Note("대기 중인 생성이 끝나면 토큰을 변경할 수 있어요.")
        if(info.stored){
            if(info.balance!=null && info.reason.isNotEmpty())Note("아래 잔액은 이전 조회 값이에요.")
            Balance(s)
        }
        Note("토큰을 이 폰에 암호화해 저장하고 NovelAI에서 잔액을 확인해요. PC와 공유하지 않아요.")
        if(!info.stored)Note("NovelAI에서 발급한 Persistent API Token을 사용하세요.")
    }
    if(deleting)AlertDialog(onDismissRequest={deleting=false},
        title={Text("이 기기에서 토큰을 삭제할까요?")},text={Text("이 폰의 저장된 토큰과 잔액만 지워요. PC 계정과 보관함은 그대로예요.")},
        confirmButton={TextButton({deleting=false;value="";nai.remove()},enabled=!working&&!nai.busy){Text("삭제")}},
        dismissButton={TextButton({deleting=false}){Text("취소")}})
}

@Composable fun studioFieldColors():TextFieldColors{
    val c=MaterialTheme.colorScheme
    return TextFieldDefaults.colors(unfocusedContainerColor=c.surfaceContainerHighest,
        focusedContainerColor=c.surfaceContainerHighest,disabledContainerColor=c.surfaceContainerHighest,
        focusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent,
        unfocusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent,
        disabledIndicatorColor=androidx.compose.ui.graphics.Color.Transparent)
}
