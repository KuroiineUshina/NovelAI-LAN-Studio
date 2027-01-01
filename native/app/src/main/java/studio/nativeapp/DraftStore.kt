package studio.nativeapp

import org.json.JSONArray
import org.json.JSONObject

fun JSONObject.copyJson()=JSONObject(toString())
fun JSONObject.text(key:String,default:String="")=if(isNull(key)) default else optString(key,default)
fun JSONObject.obj(key:String)=optJSONObject(key)?:JSONObject()
fun JSONObject.array(key:String)=optJSONArray(key)?:JSONArray()
fun JSONArray.objects()=(0 until length()).mapNotNull{optJSONObject(it)}
fun <T> List<T>.toJson()=JSONArray(this)

fun defaultParameters()=JSONObject("""{"width":832,"height":1216,"steps":28,"guidance":5.0,
    "guidance_rescale":0.0,"sampler":"k_dpmpp_2m","noise_schedule":"karras","quality":true,
    "seed":null,"count":1,"strength":0.7,"noise":0.2}""")
fun emptyDraft()=JSONObject("""{"schema_version":4,"quality_prompt":"","quality_negative_prompt":"",
    "description_prompt":"","description_negative_prompt":"","quality_preset_id":null,"nsfw_enabled":false,
    "nsfw_prompt":"","character_preset_ids":[],"character_outfit_ids":{},"model":"nai-diffusion-5-full"}""")
    .put("parameters",defaultParameters())

data class DraftSnapshot(val value:JSONObject,val conflict:JSONObject?,val version:Long)

/** Drafts are local-first. Never send UI state, source file paths, secrets or AI instructions. */
class DraftStore(private val db:Library) {
    private val p=db.prefs
    private val lock=DraftStore::class.java
    private fun read(key:String)=p.getString(key,null)?.let{JSONObject(it)}
    val version get()=p.getLong("draftVersion",0)
    val conflict get()=read("draftConflict")
    val backup get()=read("draftSaved")
    val pending get()=p.contains("draftOp")
    val current get()=read("draftLocal")?:emptyDraft()

    fun migrate()=synchronized(lock){
        if(!p.contains("draftLocal")){
            val fresh=emptyDraft()
            val old=listOf("pos","neg","style","people","outfit","model","seed","steps","guidance","size")
                .any{!p.getString(it,"").isNullOrEmpty()}
            if(old){
                fun value(key:String)=p.getString(key,"").orEmpty()
                fresh.put("description_prompt",value("pos")).put("description_negative_prompt",value("neg"))
                db.find(value("style"))?.let{applyStyle(fresh,it)}
                db.find(value("people"))?.let{
                    fresh.put("character_preset_ids",if(it.kind=="set") it.data.array("preset_ids") else JSONArray().put(it.id))
                }
                db.find(value("outfit"))?.let{
                    fresh.obj("character_outfit_ids").put(it.data.text("preset_id"),it.id)
                }
                if(value("model").isNotBlank())fresh.put("model",value("model"))
                val params=fresh.obj("parameters")
                value("seed").toLongOrNull()?.let{params.put("seed",it)}
                value("steps").toIntOrNull()?.let{params.put("steps",it)}
                value("guidance").toDoubleOrNull()?.let{params.put("guidance",it)}
                value("size").split("x").mapNotNull{it.toIntOrNull()}.takeIf{it.size==2}?.let{
                    params.put("width",it[0]).put("height",it[1])
                }
            }
            val edit=p.edit().putString("draftLocal",fresh.toString())
            if(old)edit.putString("draftOp",uid())
            edit.apply()
        }
    }
    fun edit(d:JSONObject)=synchronized(lock){
        p.edit().remove("draftConflict").putString("draftLocal",d.toString()).putString("draftOp",uid())
            .putLong("draftVersion",version+1).apply()
    }

    fun snapshot()=synchronized(lock){DraftSnapshot(current,conflict,version)}

    /** An arriving PC draft must not advance the base between the local read
     * and write. This lock covers only a local value transformation, never HTTP. */
    fun update(block:(JSONObject)->Unit):DraftSnapshot=synchronized(lock){
        val next=current
        val before=next.toString()
        block(next)
        if(next.toString()!=before)edit(next)
        DraftSnapshot(next,conflict,version)
    }

    fun removeInactive()=synchronized(lock){
        val data=current
        val list=data.people()
        val costumes=data.obj("character_outfit_ids")
        val style=data.text("quality_preset_id")
        val before=data.toString()
        fun deleted(key:String)=db.find(key)?.live==false
        if(style.isNotBlank() && deleted("style/"+style))data.put("quality_preset_id",JSONObject.NULL)
        for(person in costumes.keys().asSequence().toList()){
            val id=costumes.text(person)
            if(id.isNotEmpty() && deleted("outfit/"+id))costumes.remove(person)
        }
        data.selectPeople(list.filterNot{deleted("person/"+it)})
        if(data.toString()!=before)edit(data)
    }
    fun choose(usePhone:Boolean)=synchronized(lock){
        val conflict=conflict?:return@synchronized
        chooseFields(if(usePhone)conflict.array("conflicts").strings() else emptySet(),conflict)
    }
    fun chooseFields(phone:Set<String>,shown:JSONObject)=synchronized(lock){
        val latest=conflict?:return@synchronized
        check(shown.toString()==latest.toString()){"PC 초안이 바뀌었어요. 다시 선택하세요"}
        require(phone.none{it in latest.array("unavailable").strings()}){"PC에서 찾을 수 없는 항목이에요"}
        val remote=latest.getJSONObject("draft")
        val mine=current
        val result=if("first_connection" in phone)mine else
            (latest.optJSONObject("merged")?:remote).copyJson()
        for(name in phone){
            if(name.startsWith("parameters.")){
                val k=name.substringAfter('.')
                result.obj("parameters").put(k,mine.obj("parameters").get(k))
                continue
            }
            val fields=when(name){
                "first_connection"->emptyList()
                "quality_prompt"->listOf(name,"quality_preset_id","quality_negative_prompt")
                "character_preset_ids"->listOf(name,"character_outfit_ids")
                "nsfw_enabled"->listOf(name,"nsfw_prompt")
                else->listOf(name)
            }
            for(key in fields)result.put(key,mine.get(key))
        }
        val editor=p.edit().putString("draftBase",remote.toString()).remove("draftConflict")
            .putString("draftSaved",(if(result.toString()==mine.toString())remote else mine).toString())
            .putString("draftLocal",result.toString()).putLong("draftVersion",version+1)
        if(result.toString()!=remote.toString())editor.putString("draftOp",uid())
        else editor.remove("draftOp")
        check(editor.commit())
    }
    fun restoreBackup()=synchronized(lock){
        backup?.let{
            val old=current
            edit(it)
            p.edit().putString("draftSaved",old.toString()).apply()
        }
    }

    fun exchange(peer:RemoteLibrary,server:String){
        migrate()
        // Ask about a lost acknowledgement before rebasing later edits. Never
        // submit a superseded scene just to discover whether it reached the PC.
        val attempt=synchronized(lock){read("draftAttempt")}
        val accepted=if(attempt!=null){
            check(attempt.getString("server")==server){"이전 초안을 전송한 PC를 확인하세요"}
            val id=java.util.UUID.fromString(attempt.getString("op")).toString()
            try{
                peer.json("/api/native/draft/receipt/"+id+"?server_id="+server).getBoolean("accepted")
            }catch(e:PeerError){
                if(e.status!=404)throw e
                false // Older servers can still detect conflicts on the original base.
            }
        }else false
        val event=synchronized(lock){
            val op=p.getString("draftOp",null)
            if(attempt!=null && op!=attempt.getString("op")){
                val editor=p.edit().remove("draftAttempt")
                if(accepted)editor.putString("draftBase",attempt.getJSONObject("draft").toString())
                check(editor.commit())
            }
            val data=JSONObject().put("server",server).put("op",op?:uid())
                .put("base",read("draftBase")).put("draft",if(op!=null) current else null)
            if(op!=null){
                val receipt=JSONObject().put("server",server).put("op",op).put("draft",data.getJSONObject("draft"))
                check(p.edit().putString("draftAttempt",receipt.toString()).commit())
            }
            data
        }
        val result=peer.json("/api/native/draft",event)
        synchronized(lock){
            val editor=p.edit().remove("draftAttempt")
            editor.putLong("remoteDraftVersion",result.optLong("revision",-1))
            val remote=result.getJSONObject("draft").toString()
            val submitted=if(event.has("draft"))event.getString("op") else null
            val latest=p.getString("draftOp",null)
            if(result.array("conflicts").length()>0){
                if(latest==submitted)editor.putString("draftConflict",result.toString())
            }else{
                editor.putString("draftBase",remote).remove("draftConflict")
                if(submitted==latest){
                    if(current.toString()!=remote)editor.putLong("draftVersion",version+1)
                    editor.putString("draftLocal",remote).remove("draftOp")
                }else if(submitted!=null){
                    // Preserve typing done during a transfer. Next round merges only new edits.
                    editor.putString("draftBase",event.getJSONObject("draft").toString())
                }else{
                    editor.putString("draftBase",event.optJSONObject("base")?.toString())
                }
            }
            check(editor.commit())
        }
    }
}

fun applyStyle(draft:JSONObject,e:Entry){
    draft.put("quality_preset_id",e.id).put("quality_prompt",e.data.text("prompt"))
    e.data.text("negative_prompt").takeIf{it.isNotEmpty()}?.let{draft.put("quality_negative_prompt",it)}
    val settings=e.data.obj("settings")
    for(k in settings.keys())if(!settings.isNull(k))draft.obj("parameters").put(k,settings.get(k))
}

