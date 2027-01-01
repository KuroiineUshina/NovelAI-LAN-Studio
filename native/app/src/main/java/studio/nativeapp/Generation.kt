package studio.nativeapp

import kotlin.math.ceil
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject

val modes=linkedMapOf("txt2img" to "새 이미지","img2img" to "변형","inpaint" to "인페인트","upscale" to "업스케일","director" to "디렉터")
val models=linkedMapOf("nai-diffusion-5-full" to "V5 Full","nai-diffusion-5-curated" to "V5 Curated",
    "nai-diffusion-4-5-full" to "V4.5 Full","nai-diffusion-4-5-curated" to "V4.5 Curated")
val samplers=linkedMapOf("k_dpmpp_2m" to "DPM++ 2M","k_euler" to "Euler",
    "k_euler_ancestral" to "Euler Ancestral","k_dpmpp_2s_ancestral" to "DPM++ 2S Ancestral",
    "k_dpmpp_2m_sde" to "DPM++ 2M SDE","k_dpmpp_sde" to "DPM++ SDE")
val noises=linkedMapOf("karras" to "Karras","exponential" to "Exponential","polyexponential" to "Polyexponential")
val directorTools=linkedMapOf("emotion" to "표정","colorize" to "채색","lineart" to "선화","sketch" to "스케치",
    "bg-removal" to "배경 제거","declutter" to "정리","declutter-keep-bubbles" to "말풍선 유지")
val emotions=linkedMapOf("neutral" to "무표정","happy" to "기쁨","laughing" to "웃음","smug" to "의기양양",
    "playful" to "장난","excited" to "신남","love" to "사랑","shy" to "수줍음","embarrassed" to "당황",
    "surprised" to "놀람","confused" to "혼란","thinking" to "생각","determined" to "결의","nervous" to "긴장",
    "worried" to "걱정","scared" to "겁먹음","sad" to "슬픔","hurt" to "상처","tired" to "피곤",
    "bored" to "지루함","irritated" to "짜증","angry" to "화남","disgusted" to "혐오","aroused" to "달아오름")
val sizeGroups=linkedMapOf(
    "세로" to listOf(512 to 768,832 to 1216,1024 to 1536,576 to 1024,1088 to 1920),
    "가로" to listOf(768 to 512,1216 to 832,1536 to 1024,1024 to 576,1920 to 1088),
    "정사각" to listOf(640 to 640,1024 to 1024,1472 to 1472),
    "기기" to listOf(768 to 1792,1152 to 1280,1024 to 1472))
val deviceSizes=listOf("Fold7 외부","Fold7 내부","iPad Air 4")
val styleOptions=listOf("steps","guidance","guidance_rescale","sampler","noise_schedule")

fun JSONObject.styleSettings():JSONObject {
    val result=JSONObject()
    for(k in styleOptions)if(!isNull(k))result.put(k,get(k))
    return result
}
fun JSONObject.isV5()=text("model").startsWith("nai-diffusion-5-")
fun usesPrompt(mode:String)=mode !in setOf("upscale","director")
fun JSONObject.people()=array("character_preset_ids").strings().toList()
fun JSONObject.selectPeople(ids:List<String>){
    val outfits=obj("character_outfit_ids")
    for(id in outfits.keys().asSequence().toList())if(id !in ids)outfits.remove(id)
    put("character_outfit_ids",outfits).put("character_preset_ids",JSONArray(ids))
}
fun joined(a:String,b:String)=listOf(a.trimEnd(' ',','),b).filter{it.isNotBlank()}.joinToString(", ")

fun snapshotCharacters(draft:JSONObject,rows:List<Entry>):JSONArray{
    val result=JSONArray()
    val all=rows.filter{it.live}.associateBy{it.key}
    val ids=draft.people()
    require(ids.size<=(if(draft.isV5())22 else 6)){"선택한 모델의 인물 수를 초과했어요"}
    for(id in ids){
        val e=all["person/"+id]?:error("선택한 인물이 없어요. 인물 선택을 확인하세요")
        val d=e.data.copyJson().put("preset_id",id)
        val outfitId=draft.obj("character_outfit_ids").text(id)
        if(outfitId.isNotEmpty()){
            val outfit=all["outfit/"+outfitId]
            require(outfit!=null && outfit.isDependent(id)){"선택한 의상을 확인하세요"}
            for(k in listOf("prompt","negative_prompt")){
                if(outfit.data.text(k).isNotBlank())d.put(k,joined(d.text(k),outfit.data.text(k)))
            }
            d.put("outfit",JSONObject().put("id",outfit.id).put("name",outfit.name))
        }
        result.put(d)
    }
    return result
}

fun validSize(w:Int,h:Int)=w in 64..8192 && h in 64..8192 && w%64==0 && h%64==0 && w*h<=3145728

fun prepareJob(draft:JSONObject,items:List<Entry>,edit:JSONObject,repeats:Int):JSONObject{
    val mode=edit.text("mode","txt2img")
    val model=draft.text("model")
    require(model in models && mode in modes){"모델 또는 생성 방식 확인"}
    require(repeats in 1..100){"연속 생성은 1~100회까지예요"}
    val request=draft.copyJson().put("mode",mode).put("repeat_count",repeats)
    val p=request.obj("parameters")
    val source=edit.text("source")
    if(mode!="txt2img"){
        require(source.isNotBlank()){"원본 이미지를 먼저 선택하세요"}
        request.put("source_asset_id",source)
    }
    if(mode=="inpaint"){
        require(edit.text("mask").isNotBlank() && edit.text("maskSource")==source){"다시 그릴 영역을 표시한 뒤 저장하세요"}
        request.put("mask_asset_id",edit.text("mask"))
    }
    if(usesPrompt(mode)){
        require(draft.text("description_prompt").isNotBlank()){"묘사 프롬프트를 입력하세요"}
        val w=p.getInt("width")
        val h=p.getInt("height")
        require(validSize(w,h)){"가로와 세로는 64 배수, 최대 3.1MP까지 설정하세요"}
        require(p.getInt("steps") in 1..50 && p.getInt("count") in 1..4 && p.getDouble("guidance") in 0.1..20.0 &&
            p.getDouble("guidance_rescale") in 0.0..1.0 && p.getDouble("strength") in 0.0..1.0 && p.getDouble("noise") in 0.0..1.0 &&
            (p.isNull("seed")||p.getLong("seed") in 0L..4294967295L)){"스텝, 생성 수, 가이던스, 시드 범위를 확인하세요"}
        require(p.text("sampler") in samplers && p.text("noise_schedule") in noises){"샘플러와 노이즈 스케줄을 확인하세요"}
        request.put("characters",snapshotCharacters(draft,items))
        val style=items.find{it.key=="style/"+request.text("quality_preset_id")}
        if(style!=null){
            request.put("quality_preset",JSONObject().put("id",style.id).put("name",style.name).put("modified",
                style.data.text("prompt")!=request.text("quality_prompt") ||
                (style.data.text("negative_prompt").isNotEmpty()&&style.data.text("negative_prompt")!=request.text("quality_negative_prompt"))))
        }
        val method=edit.text("reference","none")
        val vibes=if(method=="vibe")edit.array("vibes") else JSONArray()
        val refs=if(method=="precise")edit.array("references") else JSONArray()
        require(vibes.length()<=16 && refs.length()<=4){"레퍼런스 수를 확인하세요"}
        require(!request.isV5() || vibes.length()==0){"바이브는 V4.5에서 사용하세요"}
        require(!request.isV5() || mode!="inpaint" || refs.length()==0){"V5 인페인트에서는 레퍼런스를 끄세요"}
        for(r in refs.objects()){
            require(request.isV5() || r.text("kind")!="costume"){"의상 레퍼런스는 V5에서 사용하세요"}
            require(r.optDouble("strength",1.0) in 0.0..(if(request.isV5())5.0 else 1.0)){"레퍼런스 강도를 확인하세요"}
        }
        request.put("character_references",refs).put("vibe_references",vibes)
    }else{
        p.put("count",1)
        for(k in listOf("quality_prompt","quality_negative_prompt","description_prompt","description_negative_prompt",
            "quality_preset_id","nsfw_prompt","character_outfit_ids","character_preset_ids"))request.remove(k)
        request.put("characters",JSONArray())
        if(mode=="director")request.put("director",edit.obj("director"))
    }
    return request.copyJson()
}

data class Estimate(val cost:Int?,val free:Int=0,val note:String=""){
    fun total(repeats:Int)=cost?.let{it*repeats}
    fun label(repeats:Int)=when(val amount=total(repeats)){
        null->"확인 필요"
        0->"무료"
        else->amount.toString()+" Anlas"
    }
}

private const val MAX_AGE=60_000L
fun JSONObject?.freshQuoteAccount(now:Long=System.currentTimeMillis()):JSONObject?{
    if(this==null || !has("refreshed") || now-optLong("refreshed") !in 0..MAX_AGE)return null
    return this
}

fun estimate(draft:JSONObject,edit:JSONObject,account:JSONObject?):Estimate{
    val mode=edit.text("mode","txt2img")
    val p=draft.obj("parameters")
    val known=account!=null && !account.isNull("active") && !account.isNull("tier")
    val opus=known && account!!.optBoolean("active") && account.optInt("tier")>=3
    val pixels=if(usesPrompt(mode))p.optLong("width")*p.optLong("height") else edit.optLong("sourceW")*edit.optLong("sourceH")
    if(pixels<=0)return Estimate(null,0,"원본 또는 크기를 확인하세요")
    val small=pixels<=1048576
    fun unitCost(n:Long,steps:Int)=ceil(2.951823174884865e-6*n + 5.753298233447344e-7*n*steps).toInt()
    if(mode=="upscale")return Estimate(if(small)1 else null)
    if(mode=="director"){
        val base=unitCost(pixels.coerceIn(1048576L,3145728L),28)
        if(edit.obj("director").text("tool")=="bg-removal")return Estimate(base*3+5,0,"배경 제거는 항상 유료예요")
        if(!known && small)return Estimate(null,0,"구독 상태를 확인해 주세요")
        return if(opus && small)Estimate(0,1,"Opus 무료") else Estimate(base)
    }
    val steps=p.optInt("steps")
    val count=p.optInt("count",1)
    if(steps<=0 || count<1)return Estimate(null,0,"스텝과 장수를 확인하세요")
    val strength=if(mode=="img2img")p.optDouble("strength",1.0).coerceIn(0.0,1.0) else 1.0
    val price=max(2,ceil(unitCost(pixels,steps)*(if(draft.isV5())1.5 else 1.0)*strength).toInt())
    if(price>140)return Estimate(null,0,"예상 소모를 계산할 수 없어요")
    val eligible=mode=="txt2img" && small && steps<=28
    if(eligible && !known)return Estimate(null,0,"구독 상태를 확인해 주세요")
    if(eligible && opus && draft.isV5() && account!!.isNull("usage_is_negative"))
        return Estimate(null,0,"V5 무료 한도를 확인해 주세요")
    val exhausted=eligible && opus && draft.isV5() && account!!.optBoolean("usage_is_negative")
    val free=if(eligible && opus && !exhausted)1 else 0
    val extra=when(edit.text("reference")){
        "precise"->5*edit.array("references").length()
        "vibe"->2*max(0,edit.array("vibes").length()-4)
        else->0
    }
    val reason=when{
        exhausted -> "V5 무료 한도 소진"
        free>0 && count>1 -> "회당 1장 무료, "+(count-1)+"장 유료"
        free>0 -> "Opus 무료"
        !small -> "1,048,576픽셀 초과"
        steps>28 -> "28스텝 초과"
        mode!="txt2img" -> "이미지 편집"
        else -> "Opus 무료 대상 아님"
    }
    return Estimate((count-free)*price+extra*count,free,reason+if(extra>0)" / 레퍼런스 +"+(extra*count)+" Anlas" else "")
}


// Keep the cost and the action on the same surface. A tap on refresh never submits a job.
enum class GenerationAction { CHECKING, TOKEN, RECEIPT, REFRESH, FREE, PAID, EXTRA, UNPRICED }
fun generationAction(pc:Boolean,uncertain:Boolean,tokenReady:Boolean,checking:Boolean,
                     hasAccount:Boolean,estimate:Estimate,vibes:Boolean):GenerationAction=when{
    pc && uncertain->GenerationAction.RECEIPT
    checking->GenerationAction.CHECKING
    !pc && !tokenReady->GenerationAction.TOKEN
    !hasAccount->GenerationAction.REFRESH
    estimate.cost==null->GenerationAction.UNPRICED
    vibes->GenerationAction.EXTRA
    estimate.cost==0->GenerationAction.FREE
    else->GenerationAction.PAID
}

fun initialEditor()=JSONObject().put("mode","txt2img").put("reference","none")
    .put("director",JSONObject().put("tool","emotion").put("emotion","happy").put("level",0).put("prompt",""))

