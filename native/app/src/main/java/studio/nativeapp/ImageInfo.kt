package studio.nativeapp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.util.zip.InflaterInputStream
import java.util.zip.GZIPInputStream

data class ImageInfo(val width:Int,val height:Int,val format:String,val metadata:JSONObject?,val camera:Map<String,String>)
private const val MAX_TEXT=256000
private val pngSignature=byteArrayOf(137.toByte(),80,78,71,13,10,26,10)

private fun textChunk(type:String,block:ByteArray):Pair<String,String>?{
    var pos=0
    fun untilZero():String{
        val begin=pos
        while(pos<block.size && block[pos].toInt()!=0)pos++
        require(pos<block.size)
        return String(block,begin,pos++-begin,Charsets.ISO_8859_1)
    }
    val keyword=untilZero()
    require(keyword.length in 1..79)
    var deflated=false
    if(type=="zTXt"){deflated=true;require(block[pos++].toInt()==0)}
    if(type=="iTXt"){
        deflated=block[pos++].toInt()==1
        require(block[pos++].toInt()==0)
        untilZero()
        untilZero()
    }
    val text=if(deflated)InflaterInputStream(block.inputStream(pos,block.size-pos)).limited(MAX_TEXT)
        else block.copyOfRange(pos,block.size)
    val value=if(type=="iTXt")String(text) else String(text,Charsets.UTF_8).let{
        if(it.contains('\uFFFD'))String(text,Charsets.ISO_8859_1) else it
    }
    return keyword to value
}

fun pngText(bytes:ByteArray):JSONObject{
    val result=JSONObject()
    if(bytes.size<8 || !bytes.copyOfRange(0,8).contentEquals(pngSignature))return result
    val stream=DataInputStream(bytes.inputStream(8,bytes.size-8))
    var total=0
    while(stream.available()>=12){
        val length=stream.readInt()
        val type=String(ByteArray(4).also{stream.readFully(it)},Charsets.US_ASCII)
        if(length<0 || length>stream.available()-4 || type=="IEND")break
        if(type in listOf("tEXt","iTXt","zTXt") && length<=MAX_TEXT && total<1_048_576){
            val block=ByteArray(length)
            stream.readFully(block)
            runCatching{textChunk(type,block)}.getOrNull()?.let{(key,v)->
                total+=v.length
                result.put(key,v)
            }
        }else stream.skipBytes(length)
        stream.skipBytes(4)
    }
    return result
}

/** NovelAI and WebUI encode bytes top-to-bottom, then left-to-right. */
private class Bits(val bmp:Bitmap,val alphaOnly:Boolean){
    private val column=IntArray(bmp.height)
    private val stride=if(alphaOnly)1 else 3
    private var bit=0
    private var previous=-1
    fun readByte():Int{
        var v=0
        repeat(8){
            val index=bit/stride
            val x=index/bmp.height
            if(x!=previous){
                require(x<bmp.width)
                bmp.getPixels(column,0,1,x,0,1,bmp.height)
                previous=x
            }
            val shift=if(alphaOnly)24 else (2-bit%3)*8
            v=(v shl 1) or ((column[index%bmp.height] ushr shift) and 1)
            bit++
        }
        return v
    }
    fun header():String=if(bmp.width*bmp.height*stride<120)"" else String(ByteArray(15){readByte().toByte()},Charsets.US_ASCII)
    fun read():JSONObject?{
        val type=header()
        val prefix=if(alphaOnly)"stealth_png" else "stealth_rgb"
        if(type !in listOf(prefix+"info",prefix+"comp"))return null
        var bits=0L
        repeat(4){bits=(bits shl 8)+readByte()}
        require(bits in 8L..(MAX_TEXT*8L) && bits%8==0L && bits+152<=bmp.width*bmp.height*stride)
        val bytes=ByteArray((bits/8).toInt()){readByte().toByte()}
        val text=String(if(type.endsWith("comp"))GZIPInputStream(bytes.inputStream()).limited(MAX_TEXT) else bytes)
        return runCatching{JSONObject(text)}.getOrElse{JSONObject().put("parameters",text)}
    }
}

fun hiddenMetadata(bmp:Bitmap):JSONObject? {
    for(alpha in listOf(true,false))runCatching{Bits(bmp,alpha).read()}.getOrNull()?.let{return it}
    return null
}

fun clearHidden(bmp:Bitmap):Bitmap{
    val alpha=Bits(bmp,true).header() in listOf("stealth_pnginfo","stealth_pngcomp")
    val rgb=Bits(bmp,false).header() in listOf("stealth_rgbinfo","stealth_rgbcomp")
    if(!alpha&&!rgb)return bmp
    val clean=Bitmap.createBitmap(bmp.width,bmp.height,Bitmap.Config.ARGB_8888)
    val row=IntArray(bmp.width)
    for(y in 0 until bmp.height){
        bmp.getPixels(row,0,bmp.width,0,y,bmp.width,1)
        for(i in row.indices){
            val color=row[i]
            val a=Color.alpha(color)
            val updated=if(!alpha)a else if(a>=254)255 else a and 254
            row[i]=(updated shl 24) or (color and (if(rgb)0xfefefe else 0xffffff))
        }
        clean.setPixels(row,0,bmp.width,0,y,bmp.width,1)
    }
    return clean
}

fun cleanPng(data:ByteArray):ByteArray{
    val (w,h)=imageSize(data)
    require(w.toLong()*h<=16_777_216){"16MP를 넘는 원본은 PC에서 정보를 제거하세요"}
    val input=decoded(data)
    val bmp=clearHidden(input)
    if(input!==bmp)input.recycle()
    val exif=runCatching{ExifInterface(data.inputStream())}.getOrNull()
    val result=if(exif!=null && (exif.rotationDegrees!=0||exif.isFlipped)){
        val transform=Matrix()
        if(exif.isFlipped)transform.postScale(-1f,1f)
        transform.postRotate(exif.rotationDegrees.toFloat())
        Bitmap.createBitmap(bmp,0,0,w,h,transform,true)
    }else bmp
    return try{result.png()}finally{if(result!==bmp)result.recycle();bmp.recycle()}
}

fun parseNovel(comment:JSONObject,extra:JSONObject):JSONObject{
    val positive=comment.obj("v4_prompt").obj("caption")
    val neg=comment.obj("v4_negative_prompt").obj("caption")
    val nc=neg.array("char_captions")
    val chars=positive.array("char_captions").objects().mapIndexed{i,ch->
        JSONObject().put("prompt",ch.text("char_caption"))
            .put("negative_prompt",nc.optJSONObject(i)?.text("char_caption").orEmpty())
            .put("center",ch.array("centers").optJSONObject(0))
    }
    val p=JSONObject()
    for(k in listOf("width","height","steps","scale","cfg_rescale","sampler","noise_schedule","seed","strength","noise")){
        if(!comment.isNull(k))p.put(when(k){"scale"->"guidance";"cfg_rescale"->"guidance_rescale";else->k},comment.get(k))
    }
    val label=extra.text("Source")
    val family=when{
        Regex("""\bv5\b""",RegexOption.IGNORE_CASE).containsMatchIn(label)->"5"
        label.contains("v4.5",true)->"4-5"
        else->null
    }
    val id=family?.let{"nai-diffusion-"+it+if(label.contains("curated",true))"-curated" else "-full"}
    return JSONObject().put("source","NovelAI").put("model",id).put("model_label",label)
        .put("prompt",positive.text("base_caption").ifBlank{comment.text("prompt").ifBlank{extra.text("Description")}})
        .put("negative_prompt",neg.text("base_caption").ifBlank{comment.text("uc")})
        .put("characters",JSONArray(chars)).put("parameters",p).put("request_type",comment.opt("request_type"))
}

fun parseWebUI(text:String):JSONObject{
    val lines=text.trim().lines().toMutableList()
    val settings=if(lines.lastOrNull()?.startsWith("Steps:")==true)lines.removeAt(lines.lastIndex) else ""
    val prompts=lines.joinToString("\n").split("Negative prompt:",limit=2)
    val p=JSONObject()
    var model=""
    for(field in settings.split(",")){
        val value=field.substringAfter(':',"").trim().trim('"')
        when(field.substringBefore(':').trim()){
            "Steps" ->p.put("steps",value.toIntOrNull())
            "CFG scale"->p.put("guidance",value.toDoubleOrNull())
            "Seed"->p.put("seed",value.toLongOrNull())
            "Sampler"->p.put("sampler",value)
            "Denoising strength"->p.put("strength",value.toDoubleOrNull())
            "Model"->model=value
            "Size"->{p.put("width",value.substringBefore('x').toIntOrNull());p.put("height",value.substringAfter('x').toIntOrNull())}
        }
    }
    return JSONObject().put("source","WebUI").put("model_label",model).put("parameters",p)
        .put("prompt",prompts[0].trim()).put("negative_prompt",prompts.getOrNull(1)?.trim().orEmpty())
}
private fun parseEmbedded(extra:JSONObject):JSONObject?{
    val comment=extra.optJSONObject("Comment")?:runCatching{JSONObject(extra.text("Comment"))}.getOrNull()
    if(comment!=null)return parseNovel(comment,extra)
    if(extra.has("parameters"))return parseWebUI(extra.text("parameters"))
    if(extra.has("prompt")||extra.has("v4_prompt"))return parseNovel(extra,JSONObject())
    return null
}

fun inspectImage(data:ByteArray):ImageInfo {
    val (w,h)=imageSize(data)
    val camera=linkedMapOf<String,String>()
    val format=when(data[0]){137.toByte()->"PNG";0xff.toByte()->"JPEG";else->"WebP"}
    var gen=parseEmbedded(pngText(data))
    if(gen==null && w.toLong()*h<=16_777_216){
        val bmp=decoded(data)
        try{gen=hiddenMetadata(bmp)?.let{parseEmbedded(it)}}finally{bmp.recycle()}
    }
    runCatching{
        val exif=ExifInterface(data.inputStream())
        for((tag,label) in linkedMapOf("Make" to "제조사","Model" to "기종","DateTimeOriginal" to "촬영일",
            "DateTime" to "수정일","LensModel" to "렌즈","ExposureTime" to "노출","FNumber" to "조리개",
            "PhotographicSensitivity" to "ISO","FocalLength" to "초점 거리","Software" to "소프트웨어")){
            exif.getAttribute(tag)?.takeIf{it.isNotBlank()}?.let{camera[label]=it.take(320)}
        }
        if(exif.latLong!=null)camera["위치 정보"]="포함"
        if(gen==null){
            val comment=exif.getAttribute(ExifInterface.TAG_USER_COMMENT).orEmpty().take(MAX_TEXT).trim('\u0000',' ')
            gen=runCatching{parseEmbedded(JSONObject(comment))}.getOrNull()
                ?:if(comment.contains("Steps:"))parseWebUI(comment) else null
        }
    }
    return ImageInfo(w,h,format,gen,camera)
}

