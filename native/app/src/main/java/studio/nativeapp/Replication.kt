package studio.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal val syncLock=Any()
private val kindsInOrder=listOf("style","person","outfit","set","image")
private val keyPattern=Regex("^(person|outfit|set|style|image)/[0-9a-fA-F-]{36}$")

fun Entry.isDependent(person:String)=when(kind) {
    "outfit" -> data.text("preset_id")==person
    "set" -> person in data.array("preset_ids").strings()
    else -> false
}

fun Library.requestDelete(e:Entry)=transaction {
    compare(e)
    require(e.live && e.conflict.isEmpty())
    check(inFlight(e.key)==null){"전송 중이던 항목이에요. 먼저 PC와 변경 결과를 대조해요"}
    val deps=if(e.kind=="person")list().filter{it.live && it.isDependent(e.id)} else emptyList()
    check(deps.none{it.op!="" || it.conflict!=""}){"연결된 의상이나 세트를 먼저 동기화하세요"}
    val related=JSONObject()
    for(child in deps)related.put(child.key,child.rev)
    val ctrl=JSONObject().put("related",related).put("deleted",Instant.now().toString())
    if(e.rev.isEmpty()){
        check(deps.isEmpty()){"연결된 항목을 먼저 정리하세요"}
        put(e.copy(state="localTrash",control=ctrl.toString()))
    }else{
        if(e.op.isNotEmpty())ctrl.put("before",e.op)
        put(e.copy(state="deleting",control=ctrl.toString(),op=uid()))
    }
}

fun Library.recover(e:Entry)=transaction {
    compare(e)
    when(e.state){
        "localTrash" -> put(e.copy(state="live",control="",op=e.op.ifEmpty{uid()}))
        "deleting" -> {
            check(!e.meta.optBoolean("attempted")){"PC에 삭제 결과를 확인한 뒤 복구하세요"}
            put(e.copy(state="live",control="",op=e.meta.text("before")))
        }
        "trash" -> {
            val info=e.meta
            val parent=find(info.getString("root"))?:error("원본 항목을 다시 동기화하세요")
            check(parent.state=="trash"){"이미 복구 대기 중입니다"}
            put(parent.copy(state="restoring",op=uid(),conflict=""))
        }
        "expired","saved" -> {
            check(canMakeCopy(e)){"사본을 만들 수 있는 원본이 없어요"}
            copyEntry(e)
            // A render or the editor can still refer to this file. Keep it accessible for explicit cleanup.
            if(e.kind!="image")forget(e.key)
        }
    }
}

fun Library.canMakeCopy(e:Entry):Boolean=when(e.kind){
    "image"->file(e.id).isFile && (e.data.has("model") || e.data.has("request"))
    "set"->e.data.array("preset_ids").length()>=2
    "outfit"->e.data.text("preset_id").isNotBlank() && e.data.text("prompt").isNotBlank()
    else->e.data.text("prompt").isNotBlank()
}

/** A conflict decision is reversible locally. A phone win is still revision-checked by the PC. */
fun Library.chooseVersion(e:Entry,phone:Boolean)=transaction{
    compare(e)
    check(e.conflict.isNotBlank() && e.live && e.kind!="image" && inFlight(e.key)==null)
    val other=JSONObject(e.remote)
    check(other.text("key")==e.key && !other.optBoolean("removed") && other.text("rev").isNotEmpty())
    val pc=other.getJSONObject("data")
    val keep=if(phone)e.data else pc
    val saved=if(phone)pc else e.data
    val info=JSONObject().put("source",if(phone)"PC" else "폰").put("deleted",Instant.now().toString())
    put(Entry(e.kind+"/"+uid(),saved.copyJson(),state="saved",control=info.toString()))
    put(Entry(e.key,keep.copyJson(),rev=other.getString("rev"),op=if(phone)uid() else ""))
}

/** A purely local trash removal never sends a delete or changes an active PC record. */
fun Library.discardLocal(e:Entry)=synchronized(syncLock){
    transaction{
        compare(e)
        check(find(e.key)!=null && e.state in setOf("localTrash","expired","saved") && e.conflict.isEmpty() && inFlight(e.key)==null)
        if(e.kind=="image")synchronized(transferLock){
            requireStorage()
            val editor=prefs.getString("editor",null).orEmpty()
            check(!editor.contains(e.id)&&jobs().none{it.active&&it.request.toString().contains(e.id)}){
                "편집 중이거나 대기열에서 사용하는 이미지예요"
            }
            val target=file(e.id)
            clearPreview(e.id)
            for(file in listOf(java.io.File(target.path+".part"),java.io.File(target.path+".etag"),target)){
                if(file.exists())check(file.isFile && file.delete()){"파일 정리를 마치지 못했어요"}
            }
        }
        forget(e.key)
    }
}

fun Library.copyEntry(e:Entry) {
    val d=e.data.copyJson()
    val id=uid()
    if(e.kind=="image"){
        check(file(e.id).isFile){"기기에 원본이 없습니다"}
        val request=d.optJSONObject("request")?:imageRequest(d)
        d.put("request",request).put("created",Instant.now().toString())
        d.put("tagBase",JSONArray(request.array("characters").objects().map{it.text("tag_name")}.filter{it.isNotBlank()}))
        if(!d.optBoolean("favorite"))d.put("expires",Instant.now().plusSeconds(604800).toString())
        d.put("favoriteEdited",true)
        synchronized(transferLock){requireStorage();file(e.id).copyTo(file(id))}
    }else{
        d.put("name",e.name.take(65)+" (폰 "+id.take(5)+")")
    }
    put(Entry(e.kind+"/"+id,d,op=uid()))
}

fun imageRequest(d:JSONObject):JSONObject {
    val settings=d.obj("settings")
    val params=defaultParameters()
    for(k in params.keys().asSequence().toList())if(settings.has(k))params.put(k,settings.get(k))
    if(!d.isNull("seed"))params.put("seed",d.getLong("seed"))
    val chars=d.array("characters")
    val req=JSONObject().put("model",d.text("model","nai-diffusion-5-full"))
        .put("mode",d.text("mode","txt2img"))
        .put("description_prompt",d.text("prompt")).put("description_negative_prompt",d.text("negative"))
        .put("quality_prompt",d.text("quality_prompt")).put("quality_negative_prompt",d.text("quality_negative_prompt"))
        .put("nsfw_enabled",d.optBoolean("nsfw")).put("nsfw_prompt",settings.text("nsfw_prompt"))
        .put("parameters",params).put("characters",chars)
        .put("created",d.text("created",Instant.now().toString()))
    for(k in listOf("quality_preset","director","vibe_references","character_references"))
        if(settings.has(k))req.put(k,settings.get(k))
    return req
}

fun Library.resolve(e:Entry,copy:Boolean)=transaction {
    compare(e)
    val row=if(e.remote.isBlank())null else JSONObject(e.remote)
    check(e.conflict.isNotBlank() && inFlight(e.key)==null)
    if(copy){
        check(canMakeCopy(e)){"폰에 사본을 만들 수 있는 원본이 없어요"}
        copyEntry(e)
    }
    if(row!=null && !row.optBoolean("removed")){
        put(Entry(e.key,row.getJSONObject("data"),row.getString("rev")))
    }else if(row?.optJSONObject("trash")!=null){
        put(e.copy(op="",rev="",state="trash",conflict="",control=row.getJSONObject("trash").toString(),remote=""))
    }else if(e.state=="restoring" || (row!=null && row.optBoolean("removed") && (e.rev.isNotBlank() || e.kind=="image"))){
        // A trash-only item can have just its title on this phone. A failed restore may never
        // convert that placeholder into a new preset or an empty image upload.
        put(e.copy(op="",rev="",conflict="",state="expired",remote="",control=""))
    }else {
        // Never discard an unsynced creation rejected for a duplicate name.
        if(copy)forget(e.key)
        else put(e.copy(op=uid(),state="live",conflict="",remote=""))
    }
}

private fun Library.incoming(row:JSONObject,sent:Entry?=null,reason:String="",accepted:String=""){
    val key=row.getString("key")
    require(keyPattern.matches(key)){"동기화 ID가 올바르지 않아요"}
    val old=find(key)
    val same=sent!=null && old!=null && sent.op==old.op
    if(reason.isNotEmpty() && old!=null && sent!=null){
        put(old.copy(conflict=reason,remote=row.toString()))
        return
    }
    if(old!=null && !same && (old.op.isNotEmpty() || old.conflict.isNotEmpty() || old.state=="localTrash")){
        if(old.conflict.isNotEmpty())put(old.copy(remote=row.toString()))
        else if(sent!=null && old.live){
            if(row.optBoolean("removed") || (old.kind!="image" && accepted.isNotEmpty() && accepted!=row.text("rev"))){
                put(old.copy(conflict="전송 도중 다른 기기에서 변경됨",remote=row.toString()))
            }else if(old.kind=="image"){
                // Replay only changes made after the immutable submitted snapshot. Preserve new remote tags.
                val latest=old.tags().associateBy{it.lowercase()}
                val before=sent.tags().associateBy{it.lowercase()}
                val current=Entry(key,row.getJSONObject("data"),row.getString("rev"))
                val received=current.tags().associateBy{it.lowercase()}
                val finalTags=(received-(before.keys-latest.keys))+(latest-before.keys)
                val favorite=if(old.data.optBoolean("favorite")!=sent.data.optBoolean("favorite"))
                    old.data.optBoolean("favorite") else current.data.optBoolean("favorite")
                put(galleryEdit(current,finalTags.values.toList(),favorite))
            }else put(old.copy(rev=row.getString("rev")))
        }
        return
    }
    if(row.optBoolean("removed")){
        val trash=row.optJSONObject("trash")
        if(trash!=null){
            val data=old?.data?:JSONObject().put("name",trash.text("title"))
            put(Entry(key,data,state="trash",control=trash.toString()))
        }else if(old!=null){
            put(old.copy(state="expired",op="",rev="",remote="",control="",conflict=""))
        }
    }else{
        put(Entry(key,row.getJSONObject("data"),row.getString("rev")))
    }
}

private class UploadHold(detail:String):IllegalStateException(detail)

fun Library.resumeUpload(e:Entry)=transaction{
    compare(e)
    require(e.pending && e.kind=="image" && e.uploadHold.isNotBlank())
    put(e.copy(control=""))
}

private fun Library.uploadNew(peer:RemoteLibrary,server:String,e:Entry) {
    requireStorage()
    val photo=file(e.id)
    if(!photo.isFile || photo.length()==0L)throw UploadHold("폰에서 원본을 찾을 수 없어요. 저장소를 확인해 주세요.")
    if(photo.length()>20L*1024*1024)throw UploadHold("원본이 PC 전송 한도 20MB를 넘어요.")
    try{
        peer.upload(server,e,photo)
    }catch(ex:PeerError){
        throw when(ex.status){
            413->UploadHold("PC에서 원본 크기 제한을 초과했어요.")
            422->UploadHold("PC가 원본 또는 생성 정보를 확인하지 못했어요.")
            409->UploadHold("PC에 원본 ID가 겹쳐요. PC 자료는 덮어쓰지 않았어요.")
            else->ex
        }
    }
}

private fun Library.send(peer:RemoteLibrary,server:String,e:Entry) {
    val body=JSONObject().put("server",server).put("key",e.key).put("op",e.op).put("base",e.rev)
    when {
        e.state=="deleting" -> {
            body.put("action","delete").put("related",e.meta.obj("related"))
        }
        e.state=="restoring" -> body.put("action","restore").put("base",e.meta.getString("token"))
        e.kind=="image" -> {
            if(e.rev.isEmpty() && e.data.has("request"))uploadNew(peer,server,e)
            val changes=tagChange(e,server)?:JSONObject()
            if(e.data.optBoolean("favoriteEdited") || !e.data.has("tagBase"))
                changes.put("favorite",e.data.optBoolean("favorite"))
            body.put("action","annotate").put("data",changes)
        }
        else -> body.put("action","put").put("data",e.data)
    }
    val response=peer.json("/api/native/change",body)
    val row=response.getJSONObject("item")
    val reason=response.text("conflict")
    check(row.getString("key")==e.key && (reason.isNotEmpty() || response.text("op")==e.op))
    transaction{
        incoming(row,e,reason,response.text("accepted_rev"))
        completeSend(e)
    }
}

fun Library.rescan()=synchronized(syncLock){
    transaction{
        store("cursor","0")
        store("proof","")
        store("scanning","1")
    }
}

private fun Library.pull(peer:RemoteLibrary,server:String):Int{
    var count=0
    var cursor=setting("cursor")?.toLongOrNull()?:0L
    var epoch=setting("epoch")
    var proof=setting("proof").orEmpty()
    var scanning=cursor==0L || setting("scanning")=="1"
    var resets=0
    do{
        require(proof.matches(Regex("[0-9a-f]{0,64}")))
        val response=peer.json("/api/native/pull?server_id="+server+"&after="+cursor+
            if(proof.isNotBlank() && cursor>0)"&proof="+proof else "")
        check(response.getString("server")==server)
        val incomingEpoch=response.getString("epoch")
        if(response.optBoolean("reset") || (cursor!=0L && epoch!=null && epoch!=incomingEpoch)){
            check(cursor!=0L && resets++==0){"PC 복원 기록을 확인하세요"}
            cursor=0L
            scanning=true
            proof=""
            epoch=incomingEpoch
            continue
        }
        val next=response.getLong("cursor")
        val rows=response.getJSONArray("items")
        val more=response.optBoolean("more")
        check(next>=cursor && (!more||next>cursor))
        transaction{
            if(scanning){
                writableDatabase.execSQL("CREATE TABLE IF NOT EXISTS replica_seen(k TEXT PRIMARY KEY)")
                if(cursor==0L)writableDatabase.execSQL("DELETE FROM replica_seen")
            }
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                incoming(row)
                if(scanning)writableDatabase.execSQL("INSERT OR IGNORE INTO replica_seen VALUES(?)",arrayOf(row.getString("key")))
            }
            if(scanning && !more){
                // A backup may omit entire keys. Retain the phone copy for manual recovery.
                writableDatabase.execSQL("""UPDATE entries SET state='expired',rev='',control=''
                    WHERE state IN ('live','trash') AND op='' AND conflict=''
                    AND (rev<>'' OR state='trash') AND NOT EXISTS
                        (SELECT 1 FROM replica_seen WHERE replica_seen.k=entries.k)""")
                writableDatabase.execSQL("DELETE FROM replica_seen")
            }
            store("scanning",if(scanning && more)"1" else "")
            store("cursor",next.toString())
            store("epoch",incomingEpoch)
            store("proof",response.text("proof"))
        }
        count+=rows.length()
        epoch=incomingEpoch
        cursor=next
        proof=response.text("proof")
        if(!more)return count
    }while(true)
}

fun Library.hasPending():Boolean=readableDatabase.rawQuery(
    "SELECT 1 FROM entries WHERE op<>'' AND conflict='' AND state<>'localTrash' AND (state<>'live' OR control='') LIMIT 1",null).use{it.moveToFirst()}

fun Library.needsSync(peer:RemoteLibrary,server:String):Boolean{
    val shared=prefs.getBoolean("syncDraft",true)
    if(hasPending()||setting("scanning")=="1" || (shared && drafts.pending && drafts.conflict==null))return true
    val state=peer.json("/api/native/check?server_id="+server)
    check(state.text("server")==server)
    return state.text("epoch")!=setting("epoch") || state.getLong("cursor").toString()!=setting("cursor") ||
        state.text("proof")!=setting("proof") || (shared && state.optLong("revision")!=prefs.getLong("remoteDraftVersion",-1))
}

/** Called only after authenticated pairing. All retries concern storage, never image generation. */
fun Library.replicate(peer:RemoteLibrary,server:String,downloadLimit:Int=30):String=synchronized(syncLock){
    val previous=prefs.getString("server",null)
    require(previous==server || (previous==null && !prefs.contains("boundServer"))){"연결한 PC가 바뀌었어요"}
    val ordered=localChanges().sortedBy{
        if(it.state=="deleting") 10-kindsInOrder.indexOf(it.kind) else kindsInOrder.indexOf(it.kind)
    }
    var failed=0
    var transferred=0
    var lastError=""
    for(entry in ordered){
        // At most one old unacknowledged write plus the latest local edit per pass.
        for(pass in 0..1){
            var sent:Entry?=null
            transaction{
                val current=find(entry.key)
                if(current!=null && current.pending && current.uploadHold.isEmpty()){
                    val replay=inFlight(current.key)
                    sent=replay?:run{
                        val value=if(current.state=="deleting")
                            current.copy(control=current.meta.put("attempted",true).toString()).also{put(it)}
                        else current
                        startSend(value)
                        value
                    }
                }
            }
            val e=sent?:break
            try{
                send(peer,server,e)
                val latest=find(e.key)
                if(latest?.conflict.isNullOrBlank())transferred++
                if(latest==null || !latest.pending)break
            }catch(err:UploadHold){
                // Only a local validation failure or an explicit rejection reaches here.
                // Timeouts and lost acknowledgements must replay the immutable request instead.
                transaction{
                    val current=find(e.key)
                    if(current!=null && current.pending && current.rev.isEmpty()){
                        put(current.copy(control=JSONObject().put("uploadHold",err.message).toString()))
                    }
                    completeSend(e)
                }
                break
            }catch(err:IllegalStateException){
                if(err is PeerError && err.status in setOf(401,403))throw err
                failed++
                lastError=err.message.orEmpty().take(85)
                break
            }catch(err:java.io.FileNotFoundException){
                failed++
                lastError="전송할 원본 없음"
                break
            }
        }
    }
    val count=pull(peer,server)
    drafts.removeInactive()
    if(prefs.getBoolean("syncDraft",true))drafts.exchange(peer,server)
    if(count>0 || transferred>0 || setting("stats")==null || setting("statsDate")!=java.time.LocalDate.now().toString()){
        try{
            val stats=peer.json("/api/stats")
            if(stats.has("lifetime")){
                store("stats",stats.toString())
                store("statsDate",java.time.LocalDate.now().toString())
            }
        }catch(_:Exception){ /* retain the last known counts when offline */ }
    }
    var downloaded=0
    expireLocal()
    val all=list()
    val missing=all.filter{it.live && it.kind=="image" && it.rev.isNotEmpty() && !file(it.id).isFile}
        .sortedByDescending{it.data.text("created")}
    val previews=if(downloadLimit==PREVIEW_ONLY)syncPreviews(peer,server,missing) else PreviewResult(0,0)
    if(downloadLimit>0)for(e in missing){
        if(downloaded>=downloadLimit || failed>=10)break
        try{
            synchronized(transferLock){
                if(!file(e.id).isFile)peer.download(e.id,file(e.id))
                clearPreview(e.id)
            }
            downloaded++
        }catch(ex:Exception){
            failed++
            lastError=if(ex is IllegalStateException)ex.message.orEmpty().take(85) else "원본 전송 대기"
        }
    }
    val held=all.count{it.uploadHold.isNotEmpty()}
    val summary="수신 "+count+"  /  전송 "+transferred+"  /  원본 "+downloaded+"  /  충돌 "+
        (all.count{it.conflict!=""}+if(drafts.conflict!=null)1 else 0)+
        (if(downloadLimit==PREVIEW_ONLY)"  /  미리보기 "+previews.copied+"장" else "")+
        (if(previews.failed>0)"  /  미리보기 대기 "+previews.failed+"건" else "")+
        (if(held>0)"  /  원본 보류 "+held+"건" else "")+
        (if(failed>0)"  /  실패 "+failed+"건  "+lastError else "")
    prefs.edit().putLong("lastSync",System.currentTimeMillis()).putString("lastResult",summary)
        .putInt("missing",missing.size-downloaded).apply()
    summary
}

