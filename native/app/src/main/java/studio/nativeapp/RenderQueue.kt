package studio.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID

private val executionSession=UUID.randomUUID().toString()

data class Job(val id:String,val request:JSONObject,val status:String,val planned:Int,val completed:Int,
               val images:Int,val cancelled:Boolean,val created:Long,val detail:String) {
    val active get()=status=="waiting" || status=="rendering"
    val label get()=when(status){
        "waiting"->"대기 중";"rendering"->if(cancelled)"현재 회차 후 중단" else "생성 중"
        "cancelled"->"중단";"done"->"완료";"uncertain"->"결과 확인 필요";else->"실패"
    }
}

fun Library.jobs(id:String?=null):List<Job> {
    val q=if(id!=null)"SELECT * FROM queue WHERE id=?" else "SELECT * FROM queue ORDER BY rowid DESC LIMIT 60"
    return readableDatabase.rawQuery(q,if(id!=null)arrayOf(id) else null).use{c->
        buildList{while(c.moveToNext())add(Job(c.getString(0),JSONObject(c.getString(1)),c.getString(2),
            c.getInt(3),c.getInt(4),c.getInt(5),c.getInt(6)!=0,c.getLong(7),c.getString(8)))}
    }
}
fun Library.reserve(request:JSONObject,id:String=uid()):String{
    val count=request.optInt("repeat_count",1)
    require(count in 1..100)
    transaction{
        val active=readableDatabase.rawQuery("SELECT count(*) FROM queue WHERE status IN ('waiting','rendering')",null)
            .use{it.moveToFirst();it.getInt(0)}
        require(active<10){"대기 및 실행 중인 작업은 10개까지예요"}
        writableDatabase.execSQL("INSERT INTO queue(id,payload,status,planned,created) VALUES(?,?,'waiting',?,?)",
            arrayOf<Any>(id,request.toString(),count,System.currentTimeMillis()))
    }
    return id
}
fun Library.stopJob(id:String){
    writableDatabase.execSQL("""UPDATE queue SET cancelled=1,
        status=CASE WHEN status='waiting' THEN 'cancelled' ELSE status END
        WHERE id=? AND status IN ('waiting','rendering')""",arrayOf(id))
}
fun Library.finish(id:String,status:String,detail:String=""){
    writableDatabase.execSQL("UPDATE queue SET status=?,detail=? WHERE id=? AND status IN ('waiting','rendering')",
        arrayOf(status,detail.take(300),id))
}

fun Library.schedule(request:JSONObject,freeOnly:Boolean=false) {
    requireStorage()
    phoneToken()
    check(!prefs.getBoolean("naiRejected",false)){"NovelAI가 토큰을 거절했어요. 설정에서 다시 확인하세요."}
    check(!prefs.contains("pending")){"이전 요청 결과를 먼저 확인하세요"}
    val work=OneTimeWorkRequestBuilder<RenderWorker>().setInputData(workDataOf("session" to executionSession,"freeOnly" to freeOnly)).addTag("studio-render").build()
    val id=reserve(request,work.id.toString())
    try{
        WorkManager.getInstance(ctx).enqueueUniqueWork("studio-render-chain",
            ExistingWorkPolicy.APPEND_OR_REPLACE,work).result.get()
    }catch(e:Exception){
        finish(id,"failed","백그라운드 작업을 등록하지 못했어요")
        throw e
    }
}

fun Library.reconcileJobs(){
    val manager=WorkManager.getInstance(ctx)
    for(j in jobs().filter{it.active}){
        val work=manager.getWorkInfoById(UUID.fromString(j.id)).get()
        if(work==null || work.state.isFinished){
            finish(j.id,if(j.status=="rendering")"uncertain" else "cancelled",
                "이전 실행이 중단됐어요. 자동 재전송하지 않습니다.")
        }
    }
}

fun Library.saveOutput(output:Rendered,request:JSONObject,jobId:String,index:Int):String{
    val imageId=uid()
    val p=request.copyJson()
    val data=output.data
    val (w,h)=imageSize(data)
    val params=p.getJSONObject("parameters")
    val created=Instant.now()
    val tags=p.array("characters").objects().map{it.text("tag_name")}.filter{it.isNotBlank()}.distinct()
    p.put("created",created.toString())
    val seed=output.seed?:if(params.isNull("seed"))null else params.getLong("seed")+index
    params.put("seed",seed?.and(0xffffffffL)?:JSONObject.NULL)
    val settings=params.copyJson().put("nsfw_enabled",p.optBoolean("nsfw_enabled"))
    for(k in listOf("nsfw_prompt","quality_preset","character_references","vibe_references","director"))
        if(p.has(k))settings.put(k,p.get(k))
    val mime=when(data[0]){137.toByte()->"image/png";0xff.toByte()->"image/jpeg";else->"image/webp"}
    val record=JSONObject().put("mime",mime).put("model",p.text("model")).put("mode",p.text("mode","txt2img"))
        .put("prompt",p.text("description_prompt")).put("negative",p.text("description_negative_prompt"))
        .put("quality_prompt",p.text("quality_prompt")).put("quality_negative_prompt",p.text("quality_negative_prompt"))
        .put("seed",params.opt("seed")).put("nsfw",p.optBoolean("nsfw_enabled")).put("tags",JSONArray(tags))
        .put("favorite",false).put("created",created.toString()).put("expires",created.plusSeconds(7*86400).toString())
        .put("width",w).put("height",h).put("characters",p.array("characters"))
        .put("request",p).put("settings",settings).put("job",jobId)
    synchronized(transferLock){requireStorage();file(imageId).atomicWrite(data)}
    transaction{
        put(Entry("image/"+imageId,record,op=uid()))
        writableDatabase.execSQL("UPDATE queue SET images=images+1 WHERE id=?",arrayOf(jobId))
        store("generated/"+imageId,JSONObject().put("mode",record.text("mode")).put("created",created.toString()).toString())
    }
    prefs.edit().putString("lastOutput",imageId).apply()
    return imageId
}

/** Claim before network IO. No caller is allowed to claim twice, including a restarted Worker. */
fun Library.runJob(id:String,service:NovelService,shouldStop:()->Boolean={false},freeOnly:Boolean=false,progress:(Job)->Unit={}){
    val claimed=writableDatabase.compileStatement(
        "UPDATE queue SET status='rendering' WHERE id=? AND status='waiting' AND cancelled=0").use{
        it.bindString(1,id);it.executeUpdateDelete()==1
    }
    if(!claimed)return
    var submitted=false
    try{
        val job=jobs(id).single()
        val random=SecureRandom()
        for(round in 0 until job.planned){
            val current=jobs(id).single()
            if(shouldStop() || current.cancelled){
                finish(id,"cancelled")
                return
            }
            val req=job.request.copyJson()
            val params=req.getJSONObject("parameters")
            if(params.isNull("seed") && usesPrompt(req.text("mode")))params.put("seed",random.nextInt().toLong() and 0xffffffffL)
            progress(current)
            if(freeOnly){
                val check=syncAccount()
                val editor=initialEditor().put("mode",req.text("mode","txt2img"))
                if(req.text("mode")=="director"){
                    val bytes=asset(req.getString("source_asset_id")).inputStream().limited(40*1024*1024)
                    val (width,height)=imageSize(bytes)
                    editor.put("sourceW",width).put("sourceH",height).put("director",req.obj("director"))
                }
                if(check.reason.isNotEmpty() || check.balance==null){
                    finish(id,"failed","무료 조건을 확인할 수 없어 전송하지 않았어요. "+check.reason)
                    return
                }
                if(req.array("character_references").length()>0 || req.array("vibe_references").length()>0 ||
                    estimate(req,editor,check.balance).cost!=0){
                    finish(id,"cancelled","무료 대상이 아니어서 이번 회차를 전송하지 않았어요.")
                    return
                }
                if(shouldStop() || jobs(id).single().cancelled){finish(id,"cancelled");return}
            }
            submitted=true
            val outputs=service.render(req)
            outputs.forEachIndexed{index,output->saveOutput(output,req,id,index)}
            writableDatabase.execSQL("UPDATE queue SET completed=completed+1 WHERE id=?",arrayOf(id))
            submitted=false
        }
        finish(id,"done")
    }catch(e:Exception){
        when(e){
            is ServiceError ->{
                if(e.status==401)rejectToken()
                finish(id,"failed",novelHttpMessage(e.status))
            }
            is java.net.UnknownHostException,is java.net.ConnectException,is javax.net.ssl.SSLHandshakeException ->
                finish(id,"failed",connectionIssue(e))
            is java.net.SocketTimeoutException ->finish(id,"uncertain",connectionIssue(e)+" 재시도 전 Anlas를 확인하세요.")
            is IllegalArgumentException, is IllegalStateException ->
                finish(id,"failed",e.message?.take(160)?:"입력값 확인")
            else ->finish(id,if(submitted)"uncertain" else "failed",
                "연결 또는 저장 중단. 재시도 전 생성 결과와 Anlas를 확인하세요.")
        }
    }
}

class RenderWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params){
    private val notifyId=2000+(id.hashCode() and 0x7fff)
    private val manager=ctx.getSystemService(NotificationManager::class.java)
    private fun notification(job:Job):Notification{
        val intent=Intent(applicationContext,MainActivity::class.java).putExtra("queue",true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open=PendingIntent.getActivity(applicationContext,notifyId,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(applicationContext,"studio-jobs")
            .setContentTitle("랜스튜디오  "+job.label)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentText("완료 "+job.completed+" / "+job.planned+"회   저장 "+job.images+"장")
            .setProgress(job.planned,job.completed,false).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(job.active).setAutoCancel(!job.active).build()
    }
    private fun notify(job:Job){
        if(manager.areNotificationsEnabled())runCatching{manager.notify(notifyId+1_000_000,notification(job))}
    }
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val db=(applicationContext as? StudioApplication)?.openLibrary()?:Library(applicationContext)
        val key=id.toString()
        try{
            val job=db.jobs(key).firstOrNull()?:return@withContext Result.success()
            if(!job.active)return@withContext Result.success()
            if(inputData.getString("session")!=executionSession){
                db.finish(key,if(job.status=="rendering")"uncertain" else "cancelled","앱 재시작 후 자동 재개하지 않아요")
                return@withContext Result.success()
            }
            if(runAttemptCount>0 || job.status=="rendering"){
                db.finish(key,"uncertain","이전 실행이 끊겼어요. 자동 재시도하지 않습니다.")
                return@withContext Result.success()
            }
            manager.createNotificationChannel(NotificationChannel("studio-jobs","생성 작업",NotificationManager.IMPORTANCE_LOW))
            val info=if(Build.VERSION.SDK_INT>=29)ForegroundInfo(notifyId,notification(job),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else ForegroundInfo(notifyId,notification(job))
            setForeground(info)
            db.requireStorage()
            val token=db.phoneToken()
            check(!db.prefs.getBoolean("naiRejected",false)){"NovelAI가 토큰을 거절했어요. 다시 확인하세요."}
            db.runJob(key,NovelService(db,db.novelApi(token)),{isStopped},inputData.getBoolean("freeOnly",false)){j->
                if(manager.areNotificationsEnabled())runCatching{manager.notify(notifyId,notification(j))}
            }
            notify(db.jobs(key).single())
        }catch(e:Exception){
            val sending=db.jobs(key).firstOrNull()?.status=="rendering"
            val detail=when{
                sending -> "전송이 중단됐어요. 다시 시도하기 전에 Anlas 사용 내역을 확인하세요."
                e is IllegalStateException && e.message.orEmpty().startsWith("선택한 저장소") -> "선택한 저장소를 연결해 주세요."
                e is IllegalArgumentException || e.message.orEmpty().contains("토큰") -> "설정에서 NovelAI 토큰을 다시 확인해 주세요."
                else -> "백그라운드 실행을 시작하지 못했어요. 앱을 연 상태로 실행해 주세요."
            }
            db.finish(key,if(sending)"uncertain" else "failed",detail)
            db.jobs(key).firstOrNull()?.let{notify(it)}
        }finally{db.close()}
        Result.success()
    }
}

