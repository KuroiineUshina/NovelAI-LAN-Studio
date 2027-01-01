package studio.nativeapp

import org.json.JSONObject
import java.util.UUID

/** Capture revisions at the same instant as the generation request. Never execute a later PC preset by mistake. */
fun desktopSelection(request:JSONObject,entries:List<Entry>):JSONObject{
    val selected=JSONObject()
    val map=entries.associateBy{it.key}
    fun add(key:String){
        val row=map[key]
        check(row!=null && row.live && row.rev.isNotEmpty() && row.op.isEmpty() && row.conflict.isEmpty()){
            "선택한 그림체와 인물, 의상을 먼저 동기화해 주세요"
        }
        selected.put(key,row.rev)
    }
    if(request.text("quality_preset_id").isNotEmpty())add("style/"+request.text("quality_preset_id"))
    for(id in request.people()){
        add("person/"+id)
        val outfit=request.obj("character_outfit_ids").text(id)
        if(outfit.isNotBlank())add("outfit/"+outfit)
    }
    return selected
}

private fun Library.remoteId():String=UUID.fromString(checkNotNull(prefs.getString("server",null)){
    "PC를 연결해 주세요"
}).toString()

private fun Library.attachAssets(peer:RemoteLibrary,request:JSONObject){
    val known=mutableMapOf<String,String>()
    fun remote(id:String):String=known.getOrPut(id){
        val linked=find("image/"+id)
        if(linked!=null && linked.live && linked.rev.isNotEmpty())id
        else synchronized(transferLock){
            requireStorage()
            val file=asset(id)
            check(file.isFile){"사용할 원본을 먼저 내려받으세요"}
            peer.uploadAsset(file)
        }
    }
    val source=request.text("source_asset_id")
    if(source.isNotBlank()){
        val target=remote(source)
        request.put("source_asset_id",target)
        val mask=request.text("mask_asset_id")
        if(mask.isNotBlank())synchronized(transferLock){
            request.put("mask_asset_id",peer.uploadAsset(asset(mask),target))
        }
    }
    for(key in listOf("character_references","vibe_references")){
        for(row in request.array(key).objects())row.put("asset_id",remote(row.getString("asset_id")))
    }
}

private val desktopSubmitLock=Any()

/** Submit only from the user action for the selected PC. Never replay an uncertain receipt. */
fun Library.submitDesktop(snapshot:JSONObject,expected:JSONObject,peer:RemoteLibrary=currentPeer()):String=
    synchronized(desktopSubmitLock){
        val server=remoteId()
        check(!prefs.contains("unconfirmedPcJob")){"먼저 PC 대기열에서 이전 접수 결과를 확인해 주세요"}
        val body=snapshot.copyJson()
        body.remove("characters")
        body.remove("quality_preset")
        body.remove("schema_version")
        attachAssets(peer,body)
        val op=uid()
        val payload=JSONObject().put("op",op).put("server",server).put("expected",expected).put("job",body)
        check(prefs.edit().putString("unconfirmedPcJob",op).commit())
        val id=try{
            val ack=peer.json("/api/native/jobs",payload)
            check(ack.optBoolean("accepted"))
            UUID.fromString(ack.getString("id")).toString()
        }catch(err:Exception){
            if(err is PeerError && err.status in listOf(400,401,403,404,409,413,422,429)){
                check(prefs.edit().remove("unconfirmedPcJob").commit())
                error(when(err.status){
                    401,403->"PC의 연결 승인을 확인해 주세요"
                    404->"PC 동기화 서버를 업데이트해 주세요"
                    409->"PC 계정과 동기화 상태를 확인하고 다시 선택해 주세요"
                    429->"PC 대기열이나 요청 간격을 확인해 주세요"
                    else->"생성 설정과 파일을 다시 확인해 주세요"
                })
            }
            error("PC 대기열에서 접수 여부를 확인하세요. 자동 재전송하지 않아요")
        }
        check(prefs.edit().remove("unconfirmedPcJob").putString("lastPcJob",id).commit())
        id
    }

/** Polling never creates or replays a job. The user must confirm before clearing an unknown result. */
fun Library.lookupDesktopReceipt(peer:RemoteLibrary=currentPeer()):Boolean=synchronized(desktopSubmitLock){
    val op=prefs.getString("unconfirmedPcJob",null)?:return@synchronized true
    val result=peer.json("/api/native/jobs/receipt/"+UUID.fromString(op)+"?server_id="+remoteId())
    if(!result.optBoolean("accepted"))return@synchronized false
    val id=UUID.fromString(result.getString("id")).toString()
    check(prefs.edit().remove("unconfirmedPcJob").putString("lastPcJob",id).commit())
    true
}
fun Library.acknowledgeMissingReceipt(op:String)=synchronized(desktopSubmitLock){
    if(prefs.getString("unconfirmedPcJob",null)==op)check(prefs.edit().remove("unconfirmedPcJob").commit())
}

fun Library.desktopJobs(peer:RemoteLibrary=currentPeer()):List<Job>{
    val result=peer.json("/api/native/jobs?server_id="+remoteId())
    return result.getJSONArray("items").objects().map{j->
        val request=j.obj("request")
        val status=when(j.text("status")){
            "queued"->"waiting";"running"->"rendering";"succeeded"->"done";else->j.text("status")
        }
        Job(UUID.fromString(j.getString("id")).toString(),request,status,request.optInt("repeat_count",1),
            j.optInt("completed"),j.optInt("images"),j.optBoolean("cancelled"),
            runCatching{java.time.Instant.parse(j.text("created")).toEpochMilli()}.getOrDefault(0),
            if(status=="failed")"PC에서 오류 내용을 확인해 주세요" else "")
    }
}

fun Library.cancelDesktop(id:String,peer:RemoteLibrary=currentPeer()){
    val result=peer.json("/api/jobs/"+UUID.fromString(id)+"/cancel",JSONObject())
    check(result.optBoolean("cancel_requested")){"이미 종료된 작업이에요"}
}

fun Library.desktopBalance():JSONObject{
    val status=currentPeer().json("/api/anlas?refresh=true")
    check(status.optBoolean("available")){"PC에 NovelAI API 키를 등록하세요"}
    return status.put("refreshed",System.currentTimeMillis())
}

