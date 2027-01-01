package studio.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.time.Instant
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlin.math.round

data class Rendered(val data:ByteArray,val seed:Long?)
fun ByteArray.b64():String=Base64.getEncoder().encodeToString(this)

class ServiceError(val status:Int,detail:String):IOException(detail)

fun interface NovelTransport {
    fun call(path:String,body:JSONObject?,binary:Boolean):ByteArray
}

private const val REQUEST_ALPHABET="abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
private val requestRandom=java.security.SecureRandom()

// NovelAI accepts exactly six ASCII letters/digits here. The persistent operation
// IDs used by the local queue and by the PC sync protocol must remain UUIDs.
internal fun novelJobId():String=buildString(6){
    repeat(6){append(REQUEST_ALPHABET[requestRandom.nextInt(REQUEST_ALPHABET.length)])}
}

internal fun configureNovelRequest(connection:HttpsURLConnection,key:String,post:Boolean,binary:Boolean){
    connection.instanceFollowRedirects=false
    connection.connectTimeout=20_000
    connection.readTimeout=if(post)240_000 else 20_000
    connection.requestMethod=if(post)"POST" else "GET"
    connection.setRequestProperty("Authorization","Bearer "+novelToken(key))
    connection.setRequestProperty("Content-Type","application/json")
    connection.setRequestProperty("Accept",if(binary)"*/*" else "application/json")
    if(post){
        connection.setRequestProperty("X-Correlation-ID",novelJobId())
        connection.setRequestProperty("X-Initiated-At",Instant.now().toString())
    }
}

class NovelHttp internal constructor(private val key:String,private val open:(URL)->HttpsURLConnection):NovelTransport {
    constructor(key:String):this(key,{it.openConnection() as HttpsURLConnection})
    override fun call(path:String,body:JSONObject?,binary:Boolean):ByteArray{
        check(key.isNotBlank()){"설정에서 NovelAI 키를 저장하세요"}
        require(path in listOf("/user/subscription","/ai/generate-image","/ai/upscale","/ai/encode-vibe","/ai/augment-image"))
        require((body==null)==(path=="/user/subscription"))
        val c=open(URL("https://image.novelai.net"+path))
        try{
            configureNovelRequest(c,key,body!=null,binary)
            if(body!=null){
                val bytes=body.toString().toByteArray()
                c.doOutput=true
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use{it.write(bytes)}
            }
            val status=c.responseCode
            if(status !in 200..299){
                // Never show raw response bodies. They may contain private account data.
                runCatching{c.errorStream?.close()}
                throw ServiceError(status,novelHttpMessage(status))
            }
            return c.inputStream.limited(80*1024*1024)
        }finally{c.disconnect()}
    }
}

fun accountStatus(raw:JSONObject):JSONObject{
    val status=JSONObject()
    val balance=raw.obj("trainingStepsLeft")
    val fixed=if(raw.opt("trainingStepsLeft") is JSONObject)balance.optLong("fixedTrainingStepsLeft")
              else raw.optLong("trainingStepsLeft",-1)
    val paid=balance.optLong("purchasedTrainingSteps")
    val usage=raw.obj("usage")
    val tier=raw.optInt("tier")
    status.put("active",if(raw.isNull("active"))JSONObject.NULL else raw.optBoolean("active"))
        .put("tier",if(raw.isNull("tier"))JSONObject.NULL else tier)
        .put("tier_name",listOf("Free","Tablet","Scroll","Opus").getOrNull(tier)?:"Tier "+tier)
        .put("remaining_anlas",if(fixed<0)JSONObject.NULL else fixed+paid)
        .put("subscription_anlas",fixed).put("paid_anlas",paid).put("expires_at",raw.opt("expiresAt"))
        .put("usage_percent",usage.opt("percent")).put("usage_is_negative",usage.opt("isNegative"))
        .put("usage_time_until_next_percent",usage.opt("timeUntilNextPercent"))
        .put("refreshed",System.currentTimeMillis())
    return status
}
private fun imageHeader(data:ByteArray):Boolean{
    fun header(offset:Int,sig:String)=data.size>=offset+sig.length && sig.indices.all{data[offset+it]==sig[it].code.toByte()}
    return data.size>8 && (header(0,"\u0089PNG\r\n\u001a\n") || header(0,"\u00ff\u00d8\u00ff") ||
        (header(0,"RIFF") && header(8,"WEBP")))
}

fun decodeOutput(content:ByteArray):List<Rendered>{
    val images=mutableListOf<Rendered>()
    if(content.size>=2 && content[0].toInt()==80 && content[1].toInt()==75){
        // Match PC order, ignore manifests and never use server filenames on disk.
        val entries=mutableListOf<Pair<String,ByteArray>>()
        var remaining=80*1024*1024
        var files=0
        val block=ByteArray(32*1024)
        ZipInputStream(content.inputStream()).use{stream->
            while(true){
                val entry=stream.nextEntry?:break
                require(++files<=128){"디렉터 응답 항목 수 초과"}
                val out=java.io.ByteArrayOutputStream()
                while(true){
                    val n=stream.read(block)
                    if(n<0)break
                    remaining-=n
                    require(remaining>=0){"디렉터 응답 크기 초과"}
                    if(!entry.isDirectory)out.write(block,0,n)
                }
                val bytes=out.toByteArray()
                if(imageHeader(bytes)){
                    require(entries.size<16){"디렉터 결과 수 초과"}
                    entries.add(entry.name to bytes)
                }
            }
        }
        for((_,data) in entries.sortedBy{it.first})images.add(Rendered(data,null))
    }else if(imageHeader(content)){
        images.add(Rendered(content,null))
    }else{
        val payload=JSONObject(String(content))
        val results=payload.array("images")
        require(results.length()<=16){"생성 결과 수 초과"}
        for(item in results.objects()){
            val data=item.getString("image").substringAfter(',').filterNot{it.isWhitespace()}
            val seed=if(item.isNull("seed"))null else item.getLong("seed")
            val bytes=Base64.getDecoder().decode(data)
            require(imageHeader(bytes)){"이미지 형식을 확인할 수 없어요"}
            images.add(Rendered(bytes,seed))
        }
    }
    require(images.isNotEmpty()){"이미지 없는 응답입니다"}
    return images
}

class NovelService(val db:Library, private val network:NovelTransport) {
    private fun read(id:String):ByteArray{
        val file=db.asset(id)
        check(file.isFile){"기기에 원본이나 레퍼런스가 없습니다"}
        return file.inputStream().limited(40*1024*1024)
    }

    private fun vibe(bytes:ByteArray,model:String,information:Double):ByteArray{
        val key=(model+"|"+information+"|"+bytes.sha256()).toByteArray().sha256()
        val file=File(db.root,db.scope+"vibe/"+key)
        if(file.isFile && file.length()>0)return file.readBytes()
        val request=JSONObject().put("image",bytes.b64()).put("model",model).put("information_extracted",information)
        val encoded=network.call("/ai/encode-vibe",request,true)
        check(encoded.isNotEmpty()){"바이브 인코딩 결과가 없습니다"}
        file.atomicWrite(encoded)
        return encoded
    }
    internal fun payload(req:JSONObject,source:ByteArray?,mask:ByteArray?):Pair<String,JSONObject>{
        val model=req.getString("model")
        val mode=req.text("mode","txt2img")
        if(mode=="director"){
            val bytes=requireNotNull(source)
            val (w,h)=imageSize(bytes)
            val d=req.obj("director")
            val tool=d.getString("tool")
            require(tool in directorTools)
            val body=JSONObject().put("image",bytes.b64()).put("width",w).put("height",h).put("req_type",tool)
            if(tool=="emotion"||tool=="colorize"){
                val label=if(tool=="emotion")d.text("emotion","happy")+";;" else ""
                body.put("prompt",label+d.text("prompt")).put("defry",d.optInt("level").coerceIn(0,5))
            }
            return "/ai/augment-image" to body
        }
        if(mode=="upscale"){
            return "/ai/upscale" to JSONObject().put("image",requireNotNull(source).b64()).put("model",model)
        }
        val body=StandaloneNovelAIClient.buildPayload(req)
        val params=body.getJSONObject("parameters")
        val input=req.getJSONObject("parameters")
        val refs=req.array("character_references").objects()
        val vibes=req.array("vibe_references").objects()
        require(refs.isEmpty() || vibes.isEmpty())
        if(refs.isNotEmpty()){
            require(!req.isV5()||mode!="inpaint")
            val images=JSONArray()
            val labels=JSONArray()
            val strengths=JSONArray()
            val secondary=JSONArray()
            for(r in refs){
                val kind=r.text("kind","character&style")
                images.put(referenceImage(read(r.getString("asset_id")),req.isV5()).b64())
                val caption=JSONObject().put("base_caption",kind).put("char_captions",JSONArray())
                labels.put(JSONObject().put("caption",caption).put("legacy_uc",false))
                strengths.put(r.optDouble("strength",1.0))
                secondary.put(if(req.isV5())0.0 else round((1-r.optDouble("fidelity",1.0))*10000)/10000)
            }
            params.put("director_reference_images",images).put("director_reference_descriptions",labels)
                .put("director_reference_information_extracted",JSONArray(List(refs.size){1}))
                .put("director_reference_strength_values",strengths)
                .put("director_reference_secondary_strength_values",secondary)
        }
        if(vibes.isNotEmpty()){
            require(!req.isV5())
            val encoded=vibes.map{r->vibe(read(r.getString("asset_id")),model,r.optDouble("information_extracted",1.0)).b64()}
            params.put("reference_image_multiple",JSONArray(encoded))
                .put("reference_strength_multiple",JSONArray(vibes.map{it.optDouble("strength",0.6)}))
                .put("normalize_reference_strength_multiple",false)
        }
        if(mode=="img2img" || mode=="inpaint"){
            val strength=input.optDouble("strength",0.7)
            params.put("image",requireNotNull(source).b64()).put("extra_noise_seed",params.optLong("seed"))
            if(mode=="img2img"){
                body.put("action","img2img")
                params.put("strength",strength).put("noise",input.optDouble("noise",0.2))
            }else{
                body.put("action","infill").put("model",model+"-inpainting")
                val snapped=snapMask(requireNotNull(mask),params.getInt("width"),params.getInt("height"))
                params.put("mask",snapped.b64()).put("add_original_image",false).put("inpaintImg2ImgStrength",strength)
                if(strength<1.0)params.put("img2img",JSONObject().put("strength",strength).put("color_correct",true))
            }
        }
        return "/ai/generate-image" to body
    }
    fun render(req:JSONObject):List<Rendered>{
        val source=req.text("source_asset_id").takeIf{it.isNotEmpty()}?.let{read(it)}
        val mask=req.text("mask_asset_id").takeIf{it.isNotEmpty()}?.let{read(it)}
        val (endpoint,body)=payload(req,source,mask)
        val output=decodeOutput(network.call(endpoint,body,endpoint=="/ai/augment-image"))
        if(req.text("mode")!="inpaint")return output
        return output.map{it.copy(data=pasteUnmasked(requireNotNull(source),it.data,requireNotNull(mask)))}
    }
}

