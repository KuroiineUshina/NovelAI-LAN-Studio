package studio.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val reuseLabels=linkedMapOf(
    "quality_prompt" to "품질 프롬프트", "description_prompt" to "묘사 프롬프트",
    "quality_negative_prompt" to "품질 네거티브", "description_negative_prompt" to "묘사 네거티브",
    "nsfw_enabled" to "NSFW 옵션과 추가 문구", "character_presets" to "인물 순서와 의상",
    "model" to "모델", "dimensions" to "가로와 세로", "steps" to "스텝", "guidance" to "가이던스",
    "guidance_rescale" to "가이던스 리스케일", "sampler" to "샘플러와 노이즈 스케줄",
    "quality" to "품질 태그", "seed" to "시드", "count" to "생성 수", "strength_noise" to "변형 강도와 노이즈")
private val oldPrefix=Regex("""^\s*nsfw\s*,\s*uncensored(?:\s*,\s*|\s*$)""",RegexOption.IGNORE_CASE)
private val dateTime=DateTimeFormatter.ofPattern("yyyy.MM.dd  HH:mm")
fun localStamp(value:String)=runCatching{
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(dateTime)
}.getOrDefault(value.take(19))
fun Entry.expiration():String{
    if(data.optBoolean("favorite"))return "즐겨찾기  /  계속 보관"
    val date=data.text("expires")
    return if(date.isBlank())"임시 보관" else localStamp(date)+" 만료 예정"
}
fun Entry.matches(folder:String,category:String,query:String,tags:Set<String>):Boolean{
    if(!live||kind!="image")return false
    if(folder!="전체" && (folder=="즐겨찾기")!=data.optBoolean("favorite"))return false
    if(category!="모두" && (category=="NSFW")!=data.optBoolean("nsfw"))return false
    val own=tags().map{it.lowercase()}.toSet()
    if(!tags.all{it.lowercase() in own})return false
    val q=query.trim().lowercase()
    return q.isBlank() || own.any{q in it} || name.contains(q,true) ||
        data.text("quality_prompt").contains(q,true) || data.text("seed")==q ||
        data.array("characters").objects().any{it.text("name").contains(q,true)}
}

/** Apply only explicitly checked fields. Never import source paths, credentials or stale IDs. */
fun reuseImage(current:JSONObject,image:Entry,rows:List<Entry>,options:Set<String>):JSONObject{
    val d=image.data
    val recorded=imageRequest(d)
    val dest=current.copyJson()
    val available=rows.filter{it.live}
    val model=recorded.text("model").removeSuffix("-inpainting")
    if("model" in options && model in models)dest.put("model",model)
    for(k in listOf("description_prompt","description_negative_prompt","quality_prompt","quality_negative_prompt")){
        if(k in options)dest.put(k,recorded.text(k))
    }
    if("nsfw_enabled" in options){
        val desc=recorded.text("description_prompt")
        dest.put("nsfw_enabled",recorded.optBoolean("nsfw_enabled")||oldPrefix.containsMatchIn(desc))
        dest.put("nsfw_prompt",recorded.text("nsfw_prompt"))
        if("description_prompt" in options)dest.put("description_prompt",desc.replaceFirst(oldPrefix,""))
    }
    if("quality_prompt" in options){
        val ref=recorded.obj("quality_preset")
        val styles=available.filter{it.kind=="style"}
        val match=styles.find{!ref.optBoolean("modified") && it.id==ref.text("id")} ?:
            styles.find{recorded.text("quality_prompt").isNotBlank() &&
                it.data.text("prompt").trim()==recorded.text("quality_prompt").trim()}
        dest.put("quality_preset_id",match?.id?:JSONObject.NULL)
    }
    if("character_presets" in options){
        val persons=available.filter{it.kind=="person"}
        val people=persons.map{it.id}.toSet()
        val ids=linkedSetOf<String>()
        val outfits=JSONObject()
        for(ch in recorded.array("characters").objects()){
            val id=ch.text("preset_id")
            if(id !in people)continue
            ids.add(id)
            val outfit=ch.obj("outfit").text("id")
            if(available.any{it.key=="outfit/"+outfit && it.isDependent(id)})outfits.put(id,outfit)
        }
        val tags=image.tags().map{it.lowercase()}.toSet()
        for(person in persons)if(person.data.text("tag_name").lowercase() in tags)ids.add(person.id)
        dest.put("character_outfit_ids",outfits)
        dest.selectPeople(ids.take(if(dest.isV5())22 else 6))
    }
    val p=dest.obj("parameters")
    val source=recorded.obj("parameters")
    for(k in listOf("steps","guidance","guidance_rescale","quality","seed","count"))if(k in options)p.put(k,source.get(k))
    if("sampler" in options){
        if(source.text("sampler") in samplers)p.put("sampler",source.get("sampler"))
        if(source.text("noise_schedule") in noises)p.put("noise_schedule",source.get("noise_schedule"))
    }
    if("dimensions" in options)for(k in listOf("width","height"))p.put(k,source.get(k))
    if("strength_noise" in options)for(k in listOf("strength","noise"))p.put(k,source.get(k))
    return dest
}

fun infoDraft(metadata:JSONObject):JSONObject {
    val imported=emptyDraft()
    val p=imported.obj("parameters")
    val source=metadata.obj("parameters")
    val w=source.optInt("width")
    val h=source.optInt("height")
    if(w in 64..8192 && h in 64..8192 && w%64==0 && h%64==0 && w*h<=3145728)p.put("width",w).put("height",h)
    if(source.optInt("steps") in 1..50)p.put("steps",source.getInt("steps"))
    if(source.optDouble("guidance") in 0.1..20.0)p.put("guidance",source.getDouble("guidance"))
    for(k in listOf("guidance_rescale","strength","noise"))
        if(source.optDouble(k) in 0.0..1.0)p.put(k,source.getDouble(k))
    if(source.text("sampler") in samplers)p.put("sampler",source.getString("sampler"))
    if(source.text("noise_schedule") in noises)p.put("noise_schedule",source.getString("noise_schedule"))
    if(source.optLong("seed",-1) in 0L..4294967295L)p.put("seed",source.getLong("seed"))
    if(metadata.text("model") in models)imported.put("model",metadata.getString("model"))
    return imported.put("quality_prompt",metadata.text("prompt").take(32000))
        .put("quality_negative_prompt",metadata.text("negative_prompt").take(32000))
}

/** This is an allowlist. Local work records and pairing details are never exported. */
fun Entry.publicMetadata():JSONObject{
    val d=data
    val json=JSONObject().put("id",id).put("created_at",d.text("created")).put("tags",JSONArray(tags()))
        .put("description_prompt",d.text("prompt")).put("description_negative_prompt",d.text("negative"))
        .put("character_snapshot",d.array("characters"))
    for(k in listOf("mode","model","seed","quality_prompt","quality_negative_prompt","width","height","settings"))
        if(d.has(k))json.put(k,d.get(k))
    return json
}
fun Library.annotate(e:Entry,labels:List<String>,favorite:Boolean)=transaction{
    compare(e)
    check(e.live && e.conflict.isEmpty()){"충돌을 먼저 확인하세요"}
    require(labels.size<=100 && labels.all{it.length in 1..80}){"태그 길이나 개수를 확인하세요"}
    put(galleryEdit(e,labels,favorite))
}


/** The keyboard buffer survives gallery navigation and live PC updates. */
data class TagDraft(val initial:Set<String>,val input:String){
    fun merged(with:Set<String>):List<String>{
        val base=initial.associateBy{it.lowercase()}
        val typed=tagNames(input).associateBy{it.lowercase()}
        val current=with.associateBy{it.lowercase()}
        return ((current-(base.keys-typed.keys))+(typed-base.keys)).values.toList()
    }
}

fun Library.applyTags(key:String,draft:TagDraft)=transaction{
    val latest=checkNotNull(find(key)){"사진이 변경됐어요"}
    check(latest.live && latest.conflict.isEmpty()){"사진의 동기화 상태를 확인하세요"}
    val changes=draft.merged(latest.tags())
    require(changes.size<=100 && changes.all{it.length in 1..80}){"태그가 너무 길거나 100개를 넘었어요"}
    if(changes.toSet()!=latest.tags())put(galleryEdit(latest,changes,latest.data.optBoolean("favorite")))
}
