package studio.nativeapp

import android.graphics.*
import android.content.Context
import android.net.Uri
import java.io.*
import kotlin.math.*
import java.security.MessageDigest
import androidx.exifinterface.media.ExifInterface

fun ByteArray.sha256()=MessageDigest.getInstance("SHA-256").digest(this).joinToString(""){"%02x".format(it)}
fun File.atomicWrite(bytes:ByteArray){
    parentFile?.mkdirs()
    val temp=File(parentFile,name+"."+uid()+".part")
    try{
        FileOutputStream(temp).use{it.write(bytes);it.fd.sync()}
        check(temp.renameTo(this)){"파일 저장 실패"}
    }finally{temp.delete()}
}
fun Library.asset(id:String):File{
    require(id.matches(Regex("^[a-f0-9-]{36}$")))
    val source=File(root,scope+"assets/"+id+".png")
    return if(source.exists())source else file(id)
}
fun Library.newAsset(bytes:ByteArray):String=synchronized(transferLock){
    requireStorage()
    val id=uid()
    File(root,scope+"assets/"+id+".png").atomicWrite(bytes)
    return id
}
fun InputStream.limited(limit:Int)=use{input->
    val data=ByteArrayOutputStream()
    val buf=ByteArray(64*1024)
    while(true){
        val n=input.read(buf)
        if(n<0)break
        require(data.size()+n<=limit){"파일이 허용 크기를 넘었어요"}
        data.write(buf,0,n)
    }
    data.toByteArray()
}
fun Context.readImage(uri:Uri):ByteArray{
    require(uri.scheme=="content"){"문서 선택기로 이미지를 선택하세요"}
    val bytes=checkNotNull(contentResolver.openInputStream(uri)).limited(20*1024*1024)
    imageSize(bytes)
    return bytes
}
fun imageSize(data:ByteArray):Pair<Int,Int>{
    val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(data,0,data.size,options)
    val w=options.outWidth
    val h=options.outHeight
    require(options.outMimeType in listOf("image/png","image/jpeg","image/webp") && w in 1..8192 && h in 1..8192){"PNG, JPEG, WebP 이미지를 선택하세요. 한 변 최대 8192px"}
    return w to h
}
fun decoded(data:ByteArray,limit:Int=16_777_216,rotate:Boolean=false):Bitmap{
    val (w,h)=imageSize(data)
    val options=BitmapFactory.Options().apply{
        inSampleSize=1
        while(w.toLong()*h/inSampleSize/inSampleSize>limit)inSampleSize*=2
        inPreferredConfig=Bitmap.Config.ARGB_8888
    }
    val bmp=checkNotNull(BitmapFactory.decodeByteArray(data,0,data.size,options)){"이미지 읽기 실패"}
    if(!rotate)return bmp
    val exif=runCatching{ExifInterface(data.inputStream())}.getOrNull()?:return bmp
    if(exif.rotationDegrees==0 && !exif.isFlipped)return bmp
    val m=Matrix()
    if(exif.isFlipped)m.postScale(-1f,1f)
    m.postRotate(exif.rotationDegrees.toFloat())
    val rotated=Bitmap.createBitmap(bmp,0,0,bmp.width,bmp.height,m,true)
    if(rotated!==bmp)bmp.recycle()
    return rotated
}
fun Bitmap.png():ByteArray=ByteArrayOutputStream().use{out->
    check(compress(Bitmap.CompressFormat.PNG,100,out))
    out.toByteArray()
}
fun Library.importAsset(bytes:ByteArray,remote:String?=null):String{
    val bmp=decoded(bytes,rotate=true)
    return try{
        newAsset(bmp.png()).also{noteInput(it,bmp.width,bmp.height,remote)}
    }finally{bmp.recycle()}
}
fun fitSize(w:Int,h:Int):Pair<Int,Int>{
    val factor=min(1.0,sqrt(1048576.0/(w.toLong()*h)))
    var width=(w*factor/64).roundToInt().coerceIn(1,64)*64
    var height=(h*factor/64).roundToInt().coerceIn(1,64)*64
    while(width*height>1048576){
        if(width.toDouble()/height>w.toDouble()/h)width-=64 else height-=64
    }
    return width to height
}
val buckets by lazy {
    val top=listOf(4096,3264,2688,2304,2048,1792,1600,1472,1344,1216,1152,1088)
    val bottom=listOf(3328,2752,2368,2112,1856,1664,1536,1408,1280,1216,1152,1088)
    val portrait=top.indices.flatMap{i->(top[i] downTo bottom[i] step 64).map{h->256+64*i to h}}
    portrait+listOf(1024 to 1024)+portrait.reversed().map{it.second to it.first}
}
fun referenceSize(w:Int,h:Int,v5:Boolean):Pair<Int,Int>{
    val ratio=w.toDouble()/h
    return if(v5)buckets.minBy{abs(ln(ratio)-ln(it.first.toDouble()/it.second))}
        else when{ratio>1.2->1536 to 1024;ratio<1.0/1.2->1024 to 1536;else->1472 to 1472}
}

fun referenceImage(image:ByteArray,v5:Boolean):ByteArray{
    val input=decoded(image)
    val src=if(v5)clearHidden(input) else input
    if(src!==input)input.recycle()
    val (w,h)=referenceSize(src.width,src.height,v5)
    val result=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    try{
        val canvas=Canvas(result)
        if(!v5)canvas.drawColor(Color.BLACK)
        val fw=w.toFloat()/src.width
        val fh=h.toFloat()/src.height
        val scale=if(v5)max(fw,fh) else min(fw,fh)
        val rw=(src.width*scale).roundToInt().coerceAtLeast(1)
        val rh=(src.height*scale).roundToInt().coerceAtLeast(1)
        val x=(w-rw)/2
        val y=(h-rh)/2
        canvas.drawBitmap(src,null,Rect(x,y,x+rw,y+rh),Paint(Paint.FILTER_BITMAP_FLAG))
        return result.png()
    }finally{src.recycle();result.recycle()}
}

/** A set cell expands to an 8 by 8 opaque white square. The rest is transparent black. */
fun snapMask(raw:ByteArray,w:Int,h:Int):ByteArray{
    require(w in 1..8192 && h in 1..8192 && w.toLong()*h<=16_777_216)
    val src=decoded(raw)
    val bmp=Bitmap.createScaledBitmap(src,w,h,false)
    val out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    try{
        val block=IntArray(w*8)
        var painted=false
        for(top in 0 until h step 8){
            val bh=min(8,h-top)
            bmp.getPixels(block,0,w,0,top,w,bh)
            for(left in 0 until w step 8){
                val end=min(w,left+8)
                var white=false
                outer@for(y in 0 until bh)for(x in left until end){
                    val argb=block[y*w+x]
                    val luma=(Color.red(argb)*299+Color.green(argb)*587+Color.blue(argb)*114)/1000
                    if(luma*Color.alpha(argb)>127*255){white=true;painted=true;break@outer}
                }
                for(y in 0 until bh)block.fill(if(white) Color.WHITE else 0,y*w+left,y*w+end)
            }
            out.setPixels(block,0,w,0,top,w,bh)
        }
        require(painted){"인페인트 영역이 비어 있어요"}
        return out.png()
    }finally{if(src!==bmp)src.recycle();bmp.recycle();out.recycle()}
}

// Binary square dilation followed by three fractional box passes per axis.
// The normalized 7/16 edge weights approximate the desktop Gaussian blur with sigma 4.
private fun outwardFeather(mask:Bitmap):ByteArray{
    val w=mask.width
    val h=mask.height
    var from=ByteArray(w*h)
    var to=ByteArray(w*h)
    val line=IntArray(max(w,h)+8)
    for(y in 0 until h){
        mask.getPixels(line,0,w,0,y,w,1)
        for(x in 0 until w)from[y*w+x]=(line[x] ushr 24).toByte()
    }
    fun pass(horizontal:Boolean,dilate:Boolean){
        val length=if(horizontal)w else h
        val stride=if(horizontal)1 else w
        val n=if(horizontal)h else w
        for(i in 0 until n){
            val base=if(horizontal)i*w else i
            var index=base
            for(j in 0 until length){
                line[j+4]=from[index].toInt() and 255
                index+=stride
            }
            line.fill(line[4],0,4)
            line.fill(line[length+3],length+4,length+8)
            var sum=0
            for(j in 1..7)sum+=line[j]
            index=base
            for(j in 0 until length){
                val edge=line[j]+line[j+8]
                val amount=if(dilate){if(sum+edge>0)255 else 0}
                    else (sum*16+edge*7+63)/126
                to[index]=amount.toByte()
                sum+=line[j+8]-line[j+1]
                index+=stride
            }
        }
        val swap=from
        from=to
        to=swap
    }
    pass(true,true)
    pass(false,true)
    repeat(3){pass(true,false)}
    repeat(3){pass(false,false)}
    return from
}

private fun blendMask(a:Int,b:Int,amount:Int):Int{
    fun channel(shift:Int)=((((a ushr shift) and 255)*(255-amount)+((b ushr shift) and 255)*amount+127)/255)
    return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

fun pasteUnmasked(raw:ByteArray,output:ByteArray,mask:ByteArray):ByteArray{
    val src=decoded(raw)
    val gen=decoded(output)
    val w=gen.width
    val h=gen.height
    val original=Bitmap.createScaledBitmap(src,w,h,true)
    if(original!==src)src.recycle()
    val alpha=decoded(snapMask(mask,w,h))
    val result=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    try{
        val row=IntArray(w)
        val prev=IntArray(w)
        val grid=IntArray(w)
        val feather=outwardFeather(alpha)
        for(y in 0 until h){
            alpha.getPixels(grid,0,w,0,y,w,1)
            gen.getPixels(row,0,w,0,y,w,1)
            original.getPixels(prev,0,w,0,y,w,1)
            for(x in row.indices)if(grid[x]==0){
                val mix=feather[y*w+x].toInt() and 255
                row[x]=if(mix==0)prev[x] else blendMask(prev[x],row[x],mix)
            }
            result.setPixels(row,0,w,0,y,w,1)
        }
        return result.png()
    }finally{gen.recycle();original.recycle();alpha.recycle();result.recycle()}
}

