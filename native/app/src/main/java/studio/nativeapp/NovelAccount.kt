package studio.nativeapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

private const val TOKEN="NAI"
private const val BLOCKED="naiRejected"
private const val BALANCE="account"

internal fun novelToken(raw:String):String{
    fun clean(value:String)=value.trim{it.isWhitespace() || it=='\uFEFF' || it=='\u200B'}
    fun unquote(value:String):String{
        val v=clean(value)
        return clean(v.removeSurrounding("\"").removeSurrounding("'"))
    }
    var value=unquote(raw)
    value=value.replaceFirst(Regex("""(?i)^Authorization\s*:\s*"""),"")
    value=unquote(value)
    value=value.replaceFirst(Regex("""(?i)^Bearer\s+"""),"")
    value=unquote(value)
    require(value.length in 8..4096 && value.all{it.code in 33..126} &&
        value.none{it in "\"',:;{}<>\\"}){
        "NovelAI의 Persistent API Token 한 개만 붙여넣어 주세요. 공백이나 줄바꿈을 확인하세요."
    }
    return value
}

internal fun novelHttpMessage(status:Int):String{
    val advice=when(status){
        400,422 -> "요청 형식을 확인하세요. 모델, 크기와 생성 설정을 확인해 주세요."
        401 -> "NovelAI가 토큰을 거절했어요. Persistent API Token을 확인해 주세요."
        402 -> "Anlas가 부족해요."
        403 -> "NovelAI가 접근을 거부했어요. 계정과 구독 상태를 확인하세요."
        404 -> "NovelAI 요청 주소를 찾을 수 없어요."
        409,429 -> "동시 요청 또는 사용 한도에 도달했어요. 잠시 뒤 확인하세요."
        in 500..599 -> "NovelAI 서버가 요청을 처리하지 못했어요. 잠시 뒤 확인하세요."
        else -> "NovelAI가 요청을 처리하지 못했어요."
    }
    return "HTTP $status  $advice"
}

internal fun accountIssue(e:Exception):String{
    if(e is ServiceError && (e.status==400 || e.status==422))
        return "HTTP "+e.status+"  NovelAI가 구독 조회를 거부했어요. 앱 버전과 토큰 형식을 확인하세요."
    return connectionIssue(e)
}

internal fun connectionIssue(e:Exception):String=when(e){
    is ServiceError -> novelHttpMessage(e.status)
    is UnknownHostException -> "NovelAI 주소를 찾지 못했어요. 인터넷과 DNS를 확인하세요."
    is SSLException -> "NovelAI 보안 연결에 실패했어요. 기기 시각과 네트워크를 확인하세요."
    is ConnectException -> "NovelAI에 연결할 수 없어요. 인터넷 연결을 확인하세요."
    is SocketTimeoutException -> "NovelAI 응답 시간이 초과됐어요."
    is org.json.JSONException -> "NovelAI 계정 응답을 읽지 못했어요."
    is IOException -> "NovelAI 통신이 중단됐어요. 인터넷 연결을 확인하세요."
    else -> "NovelAI 계정 정보를 확인할 수 없어요."
}

internal fun Library.phoneToken():String{
    val raw=try{vault.get(TOKEN)}catch(_:Exception){
        error("이 폰에서 저장한 토큰을 열 수 없어요. 설정에서 토큰을 다시 저장하세요.")
    }
    check(raw.isNotBlank()){"설정에서 NovelAI 토큰을 먼저 저장하세요."}
    return novelToken(raw)
}

enum class TokenState { NONE, STORED, VERIFIED, REJECTED, UNREADABLE }

data class TokenStatus(
    val state:TokenState=TokenState.NONE,
    val balance:JSONObject?=null,
    val reason:String=""
){
    val stored get()=state!=TokenState.NONE
    val usable get()=state==TokenState.STORED || state==TokenState.VERIFIED
    val label get()=when(state){
        TokenState.NONE->"토큰 없음"
        TokenState.STORED->"이 기기에 저장됨"
        TokenState.VERIFIED->"저장됨 / 계정 확인 완료"
        TokenState.REJECTED->"저장됨 / 인증 거절"
        TokenState.UNREADABLE->"저장된 토큰 확인 필요"
    }
}

internal fun Library.savedStatus():TokenStatus{
    if(!vault.contains(TOKEN))return TokenStatus()
    try{phoneToken()}catch(e:Exception){
        return TokenStatus(TokenState.UNREADABLE,reason=if(e is IllegalArgumentException)
            "저장된 토큰의 형식을 확인하고 다시 입력해 주세요." else "저장된 토큰을 열 수 없어요. 다시 입력해 주세요.")
    }
    if(prefs.getBoolean(BLOCKED,false))return TokenStatus(TokenState.REJECTED,reason=novelHttpMessage(401))
    val previous=prefs.getString(BALANCE,null)?.let{runCatching{JSONObject(it)}.getOrNull()}
    return TokenStatus(if(previous==null)TokenState.STORED else TokenState.VERIFIED,previous)
}

internal fun Library.rejectToken(){
    prefs.edit().remove(BALANCE).putBoolean(BLOCKED,true).apply()
}

private fun Library.resetAccount(){
    prefs.edit().remove(BALANCE).remove(BLOCKED).apply()
}

private fun Library.checkBalance(token:String):JSONObject{
    val raw=novelApi(token).call("/user/subscription",null,false)
    val account=JSONObject(String(raw,Charsets.UTF_8).removePrefix("\uFEFF"))
    if(!account.has("trainingStepsLeft") && !account.has("tier") && !account.has("active"))
        throw org.json.JSONException("Unexpected account response")
    return accountStatus(account)
}

internal fun Library.syncAccount():TokenStatus{
    val initial=savedStatus()
    if(!initial.stored || initial.state==TokenState.UNREADABLE)return initial
    return try{
        val account=checkBalance(phoneToken())
        prefs.edit().putString(BALANCE,account.toString()).remove(BLOCKED).apply()
        TokenStatus(TokenState.VERIFIED,account)
    }catch(e:Exception){
        if(e is CancellationException)throw e
        if(e is ServiceError && e.status==401){
            rejectToken()
            TokenStatus(TokenState.REJECTED,reason=novelHttpMessage(401))
        }else initial.copy(reason=accountIssue(e))
    }
}

// The account state contains only a status and an allowlisted balance. No token,
// account response body, or arbitrary exception is copied into the UI, logs or draft.
class NovelAccount(private val db:Library,private val scope:CoroutineScope){
    var status by mutableStateOf(TokenStatus())
        private set
    var action by mutableStateOf("")
        private set
    val busy get()=action.isNotEmpty()
    var notice by mutableStateOf("")
        private set

    internal fun restore(){status=db.savedStatus()}
    internal fun rejected(){status=TokenStatus(TokenState.REJECTED,reason=novelHttpMessage(401))}
    internal fun balanceUpdated(){
        if(busy || !status.usable)return
        val raw=db.prefs.getString(BALANCE,null)?:return
        val data=runCatching{JSONObject(raw)}.getOrNull()?:return
        status=TokenStatus(TokenState.VERIFIED,data)
    }
    fun clearNotice(){notice=""}
    private var lastCheck=0L
    fun whenVisible(){
        if(status.usable && status.balance.freshQuoteAccount()==null && !busy &&
            System.currentTimeMillis()-lastCheck>=30_000L)refresh()
    }
    private fun start(label:String,block:suspend ()->Unit){
        if(busy)return
        action=label
        notice=""
        scope.launch{
            try{block()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){notice="기기 저장소에 접근할 수 없어요. 토큰과 저장 공간을 확인해 주세요."}
            finally{action=""}
        }
    }
    fun save(raw:String,onSaved:()->Unit)=start("저장 중"){
        val token=try{novelToken(raw)}catch(e:IllegalArgumentException){notice=e.message.orEmpty();return@start}
        // Check a replacement first. A typo or an outage must not erase a verified account.
        val replace=withContext(Dispatchers.IO){
            status.state==TokenState.VERIFIED && runCatching{db.phoneToken()}.getOrNull()!=token
        }
        val probe=if(replace){
            action="새 토큰 확인 중"
            try{withContext(Dispatchers.IO){db.checkBalance(token)}}
            catch(e:CancellationException){throw e}
            catch(e:Exception){notice=accountIssue(e)+" 기존 토큰을 유지했어요.";return@start}
        }else null
        action="저장 중"
        val stored=withContext(Dispatchers.IO){
            db.vault.put(TOKEN,token)
            db.resetAccount()
            if(probe!=null)db.prefs.edit().putString(BALANCE,probe.toString()).apply()
            db.savedStatus()
        }
        status=stored
        if(!stored.usable){notice="저장 확인에 실패했어요. 입력값을 유지했어요.";return@start}
        onSaved()
        if(probe==null)verify()
    }
    private suspend fun verify(){
        lastCheck=System.currentTimeMillis()
        action="잔액 확인 중"
        status=withContext(Dispatchers.IO){db.syncAccount()}
    }
    fun refresh()=start("잔액 확인 중"){verify()}
    fun remove()=start("삭제 중"){
        withContext(Dispatchers.IO){
            db.vault.put(TOKEN,"")
            db.resetAccount()
        }
        status=TokenStatus()
    }
}

