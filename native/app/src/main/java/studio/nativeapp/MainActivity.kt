package studio.nativeapp

import android.app.Application
import android.os.Bundle
import android.net.Uri
import android.content.Intent
import android.view.KeyEvent
import android.view.DragEvent
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray

open class StudioApplication:Application(),androidx.work.Configuration.Provider {
    open fun openLibrary():Library=Library(this)
    override val workManagerConfiguration:androidx.work.Configuration by lazy {
        androidx.work.Configuration.Builder().setMinimumLoggingLevel(android.util.Log.WARN).build()
    }
}

data class ConnectionInfo(
    val linked:Boolean, val pending:Boolean, val host:String?, val auto:Boolean, val last:Long,
    val result:String, val missing:Int, val uncertainJob:Boolean, val serverId:String?
)
private fun Library.connectionInfo()=ConnectionInfo(
    prefs.contains("server"),prefs.contains("pairingHost"),prefs.getString("host",null),
    prefs.getBoolean("auto",false),prefs.getLong("lastSync",0),prefs.getString("lastResult","").orEmpty(),
    prefs.getInt("missing",0),prefs.contains("unconfirmedPcJob"),prefs.getString("server",null)
)

class Studio(app:Application):AndroidViewModel(app) {
    val db=(app as? StudioApplication)?.openLibrary()?:Library(app)
    var link by mutableStateOf(db.connectionInfo())
        private set
    private val linkKeys=setOf("server","host","pairingHost","lastSync","lastResult","auto","missing","unconfirmedPcJob")
    private val linkListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener{_,key->
        if(key==null || key in linkKeys){
            val updated=db.connectionInfo()
            if(updated.serverId!=link.serverId){
                pcAccount=null
                pcQueue=false
                if(updated.serverId==null)chooseTarget(false)
            }
            link=updated
        }
        if(key=="account")nai.balanceUpdated()
        if(key=="naiRejected" && db.prefs.getBoolean("naiRejected",false))nai.rejected()
    }
    val liveSync=LiveSync(this)
    var syncing by mutableStateOf(false)
    var connection by mutableStateOf("")
    override fun onCleared(){
        liveSync.stop()
        db.prefs.unregisterOnSharedPreferenceChangeListener(linkListener)
        viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion{db.close()}
        super.onCleared()
    }
    var all by mutableStateOf(emptyList<Entry>())
    val entries by derivedStateOf { all.filter{it.live} }
    var draft by mutableStateOf(emptyDraft())
    var draftConflict by mutableStateOf<JSONObject?>(null)
    var draftRevision by mutableLongStateOf(0L)
    private fun showDraft(state:DraftSnapshot){
        draft=state.value
        draftConflict=state.conflict
        draftRevision=state.version
    }
    fun reloadDraft()=showDraft(db.drafts.snapshot())
    fun modify(block:(JSONObject)->Unit){
        showDraft(db.drafts.update(block))
        liveSync.changed()
    }
    var message by mutableStateOf("이 기기에 저장")
    var busy by mutableStateOf(false)
    var suggestion by mutableStateOf<Pair<String,String>?>(null)
    var tab by mutableIntStateOf(if(db.showConnectionOnUpgrade)3 else 0)
    var presetKind by mutableStateOf("style")
    var editingPreset by mutableStateOf<Entry?>(null)
    var brushSession by mutableStateOf<BrushSession?>(null)
    var jobs by mutableStateOf(emptyList<Job>())
    var editor by mutableStateOf(db.prefs.getString("editor",null)?.let{JSONObject(it)}?:initialEditor())
    val nai=NovelAccount(db,viewModelScope)
    val account get()=nai.status.balance
    val tagEdits=mutableStateMapOf<String,TagDraft>()
    var sizeDraft by mutableStateOf<Pair<String,String>?>(null)
    var pcAccount by mutableStateOf<JSONObject?>(null)
    var pcQueue by mutableStateOf(false)
    private var preferredServer by mutableStateOf(db.prefs.getString("generationServer",null))
    val pcTarget get()=link.serverId!=null && link.serverId==preferredServer
    var lastRegistration by mutableStateOf("")
    fun chooseTarget(pc:Boolean){
        preferredServer=if(pc)link.serverId else null
        db.prefs.edit().putString("generationServer",preferredServer).apply()
    }
    var repeats by mutableIntStateOf(1)
    var hiddenJob by mutableStateOf<String?>(null)
    var queueOpen by mutableStateOf(false)
    var submitIntent by mutableIntStateOf(0)
    var font by mutableStateOf(db.prefs.getString("font","시스템 기본")!!)
    var theme by mutableStateOf(db.prefs.getString("theme","어둡게")!!)
        private set
    fun changeTheme(value:String){
        theme=value
        db.prefs.edit().putString("theme",value).apply()
    }
    var tool by mutableStateOf("")
    var inspected by mutableStateOf<ImageInfo?>(null)
    var inspectorBytes by mutableStateOf<ByteArray?>(null)
    fun inspect(bytes:ByteArray) {
        val parsed=inspectImage(bytes)
        inspectorBytes=bytes
        inspected=parsed
        tab=4
        tool="정보"
    }
    fun readInfo(uri:Uri,release:()->Unit={}) {
        viewModelScope.launch {
            while(busy)delay(80)
            task{
                try{
                    inspect(db.ctx.readImage(uri))
                    "이미지 정보를 기기에서 읽었어요"
                }finally{release()}
            }
        }
    }
    fun pasteInfo(){
        val uri=db.ctx.imageClipboard()
        if(uri!=null)readInfo(uri) else message="클립보드에 이미지가 없어요"
    }
    fun edit(block:(JSONObject)->Unit) {
        val value=editor.copyJson()
        block(value)
        editor=value
        db.prefs.edit().putString("editor",value.toString()).apply()
    }
    fun chooseSource(id:String,dimensions:Pair<Int,Int>,mode:String) {
        edit{
            if(it.text("source")!=id){it.remove("mask");it.remove("maskSource")}
            it.put("source",id).put("sourceW",dimensions.first).put("sourceH",dimensions.second).put("mode",mode)
        }
        if(usesPrompt(mode)){
            val (w,h)=fitSize(dimensions.first,dimensions.second)
            modify{it.obj("parameters").put("width",w).put("height",h)}
        }
        tab=0
    }
    fun refreshAccount()=nai.refresh()
    var provider by mutableStateOf(Provider.valueOf(db.prefs.getString("provider","GPT")!!))
    fun task(action:()->String) {
        if(busy)return
        busy=true
        message="처리 중…"
        viewModelScope.launch {
            try {
                message=withContext(Dispatchers.IO){action()}
            } catch(e:Exception) {
                message=when(e){
                    is ServiceError -> novelHttpMessage(e.status)
                    is java.io.IOException -> "통신 또는 파일 오류. 저장된 작업을 확인하세요"
                    is IllegalArgumentException,is IllegalStateException -> e.message?.take(90)?:"입력값 확인"
                    else -> "처리 실패  "+e.javaClass.simpleName
                }
            } finally {
                all=withContext(Dispatchers.IO){db.list()}
                jobs=withContext(Dispatchers.IO){db.jobs()}
                reloadDraft()
                busy=false
                if(all.any{it.pending}||db.drafts.pending)liveSync.changed()
            }
        }
    }
    init{
        db.prefs.registerOnSharedPreferenceChangeListener(linkListener)
        task{
            nai.restore()
            viewModelScope.launch{nai.whenVisible()}
            db.reconcileJobs()
            db.expireLocal()
            db.expireInputs()
            db.drafts.migrate()
            if(db.prefs.getBoolean("auto",false))SyncWorker.configure(db.ctx,true)
            "내 기기에서 사용 중"
        }
        viewModelScope.launch {
            var lastSync=db.prefs.getLong("lastSync",0)
            var output=db.prefs.getString("lastOutput",null)
            while(isActive){
                delay(if(jobs.any{it.active})1200 else 4000)
                if(!busy){
                    if(jobs.any{it.active} || lastSync!=db.prefs.getLong("lastSync",0) || output!=db.prefs.getString("lastOutput",null)){
                        output=db.prefs.getString("lastOutput",null)
                        lastSync=db.prefs.getLong("lastSync",0)
                        jobs=withContext(Dispatchers.IO){db.jobs()}
                        all=withContext(Dispatchers.IO){db.list()}
                        reloadDraft()
                    }
                }
            }
        }
    }
}

class MainActivity:ComponentActivity(){
    private val studio by viewModels<Studio>()
    override fun onStart(){super.onStart();studio.liveSync.start();studio.nai.whenVisible()}
    override fun onStop(){studio.liveSync.stop();super.onStop()}
    private fun receive(input:Intent?){
        if(input==null)return
        if(input.action==Intent.ACTION_SEND && input.type.orEmpty().startsWith("image/")){
            IntentCompat.getParcelableExtra(input,Intent.EXTRA_STREAM,Uri::class.java)?.let{studio.readInfo(it)}
        }else if(input.getBooleanExtra("queue",false)){
            studio.tab=0
            studio.queueOpen=true
        }
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean{
        if(event.isCtrlPressed && (event.keyCode==KeyEvent.KEYCODE_ENTER || event.keyCode==KeyEvent.KEYCODE_NUMPAD_ENTER)
            && studio.tab==0 && !studio.queueOpen){
            if(event.action==KeyEvent.ACTION_DOWN&&event.repeatCount==0)studio.submitIntent++
            return true
        }
        if(event.isCtrlPressed && event.keyCode==KeyEvent.KEYCODE_V && studio.tab==4 && studio.tool=="정보"){
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0)studio.pasteInfo()
            return true
        }
        return super.onKeyDown(keyCode,event)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(savedInstanceState==null)receive(intent)
        window.decorView.setOnDragListener{_,ev->
            when(ev.action){
                DragEvent.ACTION_DRAG_STARTED -> ev.clipDescription?.hasMimeType("image/*")==true
                DragEvent.ACTION_DROP -> {
                    val uri=ev.clipData?.let{if(it.itemCount>0)it.getItemAt(0).uri else null}
                    if(uri!=null){
                        val permissions=requestDragAndDropPermissions(ev)
                        studio.readInfo(uri){permissions?.release()}
                    }
                    uri!=null
                }
                else->true
            }
        }
        setContent{LanTheme(studio)}
    }
}

@Composable fun Title(text:String)=Text(text,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
@Composable fun Note(text:String)=Text(text,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp)
@Composable fun Field(label:String,value:String,lines:Int=1,onChange:(String)->Unit){
    OutlinedTextField(value,onChange,label={Text(label)},modifier=Modifier.fillMaxWidth(),minLines=lines,
        singleLine=lines==1,shape=RoundedCornerShape(14.dp))
}
@Composable fun Chips(values:List<String>,selected:String,click:(String)->Unit){
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        values.forEach{v-> FilterChip(selected==v,{click(v)},{Text(v)})}
    }
}
@Composable fun Form(body:@Composable ColumnScope.()->Unit){
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom=36.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp),content=body)
}
@Composable fun stored(s:Studio,key:String,default:String=""):MutableState<String>{
    val p=s.db.prefs
    val v=remember(key){mutableStateOf(p.getString(key,default)!!)}
    LaunchedEffect(key,v.value){p.edit().putString(key,v.value).apply()}
    return v
}

@Composable fun Key(s:Studio,id:String,label:String){
    var value by remember(id){mutableStateOf("")}
    var saved by remember(id){mutableStateOf(s.db.ctx.getSharedPreferences("vault",0).contains(id))}
    OutlinedTextField(value,{value=it},label={Text(label+if(saved)"  저장됨" else "")},singleLine=true,
        visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
    Row{
        Button({
            val text=value.trim()
            s.task{s.db.vault.put(id,text);saved=true;value="";"키 저장 완료"}
        },enabled=!s.busy&&value.isNotBlank(),colors=actionColors()){Text("키 저장")}
        if(saved)TextButton({s.task{s.db.vault.put(id,"");saved=false;"키 삭제 완료"}},enabled=!s.busy){Text("키 삭제")}
    }
}
@Composable fun Settings(s:Studio){
    var model by stored(s,"model_"+s.provider)
    Form{
        TokenPanel(s)
        StudioPanel{
        Title("일반")
        Chips(listOf("시스템","어둡게","밝게"),s.theme){s.changeTheme(it)}
        JobNotificationSettings()
        CardSection("글꼴",s.font,false){
            for((name,id) in studioFonts)TextButton({
                s.font=name
                s.db.prefs.edit().putString("font",name).apply()
            }){Text((if(s.font==name)"✓  " else "")+name,style=studioTypography(name).bodyLarge)}
            Note("기본 글꼴 외에는 기존 랜스튜디오에 포함된 글꼴이에요. 각 글꼴의 OFL 라이선스를 앱에 함께 넣었어요.")
        }
        }
        StudioPanel{
        Title("AI 묘사 도우미")
        Note("선택한 제공사로 입력한 장면만 전송해요. 각 제공사의 API 요금과 NovelAI 생성 비용은 별개예요.")
        OptionMenu("AI 제공사",Provider.entries.associate{it.name to it.label},s.provider.name){v->
            s.provider=Provider.valueOf(v)
            s.db.prefs.edit().putString("provider",s.provider.name).apply()
        }
        if(s.provider==Provider.OpenRouter)Note("제공사/모델 형식으로 입력해요. 선택한 모델 제공사에도 장면이 전달될 수 있어요.")
        Field("사용 가능한 모델 ID",model){model=it.trim()}
        Key(s,s.provider.name,s.provider.label+" API 키")
        Note("키는 이 기기에서 Android Keystore 키로 암호화해요.")
        }
    }
}
