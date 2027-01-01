package studio.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

fun Entry.mime()=when(data.text("mime")){
    "image/webp"->"image/webp"
    "image/jpeg"->"image/jpeg"
    else->"image/png"
}
fun Entry.suffix()=when(mime()){"image/jpeg"->".jpg";"image/webp"->".webp";else->".png"}
fun Context.copyText(title:String,value:String){
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(title,value))
}
fun Context.imageClipboard():Uri?=getSystemService(ClipboardManager::class.java).primaryClip?.let{
    if(it.itemCount>0)it.getItemAt(0).uri else null
}
fun Context.outgoing(bytes:ByteArray,suffix:String):Uri{
    require(suffix in listOf(".jpg",".png",".webp"))
    val dir=File(cacheDir,"outgoing")
    dir.mkdirs()
    val expiry=System.currentTimeMillis()-86400000L
    dir.listFiles()?.filter{it.isFile && it.lastModified()<expiry}?.forEach{it.delete()}
    val f=File(dir,uid()+suffix)
    f.atomicWrite(bytes)
    return FileProvider.getUriForFile(this,packageName+".files",f)
}
fun Studio.shareFile(e:Entry,strip:Boolean,clipboard:Boolean){
    task{
        val ctx=db.ctx
        val original=db.photoSource(e).readBytes()
        val uri=ctx.outgoing(if(strip)cleanPng(original) else original,if(strip)".png" else e.suffix())
        val clip=ClipData.newUri(ctx.contentResolver,"랜스튜디오",uri)
        Handler(Looper.getMainLooper()).post{
            runCatching{
                if(clipboard)ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                else{
                    val intent=Intent(Intent.ACTION_SEND).apply{
                        type=if(strip)"image/png" else e.mime()
                        putExtra(Intent.EXTRA_STREAM,uri)
                        clipData=clip
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(intent,"이미지 공유").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }.onFailure{message="공유할 앱이나 클립보드를 확인하세요"}
        }
        if(clipboard)"클립보드에 이미지를 복사했어요" else "공유할 이미지 준비 완료"
    }
}

internal fun Entry.exportType(clean:Boolean)=if(clean)"image/png" else mime()
internal fun Entry.exportName(clean:Boolean):String{
    val stamp=java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS",java.util.Locale.ROOT)
        .format(java.time.LocalDateTime.now())
    return "LAN_"+stamp+"_"+id.take(8)+if(clean)"_clean.png" else suffix()
}

// An export is always full resolution, even if only a thumbnail is cached.
internal fun Library.photoSource(e:Entry):File{
    require(e.kind=="image" && e.live){"사진을 다시 선택해 주세요."}
    val original=file(e.id)
    if(!original.isFile){
        check(e.rev.isNotBlank() && prefs.contains("server")){"PC를 연결해 원본을 먼저 받아 주세요."}
        try{receiveOriginal(e)}catch(_:Exception){error("PC에서 원본을 받지 못했어요. 연결을 확인하세요.")}
    }
    check(original.isFile && original.length()>0){"사진 원본을 찾을 수 없어요."}
    return original
}

private fun Library.writePhotoBytes(uri:Uri,input:File,clean:Boolean){
    checkNotNull(ctx.contentResolver.openOutputStream(uri,"wt")){"저장할 파일을 열 수 없어요."}.use{dest->
        if(clean)dest.write(cleanPng(input.readBytes())) else input.inputStream().use{it.copyTo(dest)}
    }
}

fun Library.writeImage(uri:Uri,e:Entry,strip:Boolean)=writePhotoBytes(uri,photoSource(e),strip)

@androidx.annotation.RequiresApi(29)
fun Library.saveToAlbum(e:Entry,clean:Boolean):Uri{
    val input=photoSource(e)
    val resolver=ctx.contentResolver
    val values=android.content.ContentValues().apply{
        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,e.exportName(clean))
        put(android.provider.MediaStore.MediaColumns.MIME_TYPE,e.exportType(clean))
        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_PICTURES+"/LAN Studio/")
        put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
    }
    val album=android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val created=checkNotNull(resolver.insert(album,values)){"사진첩에 파일을 만들지 못했어요."}
    var published=false
    try{
        writePhotoBytes(created,input,clean)
        val ready=android.content.ContentValues().apply{put(android.provider.MediaStore.MediaColumns.IS_PENDING,0)}
        check(resolver.update(created,ready,null,null)==1){"사진첩에 저장하지 못했어요."}
        published=true
        return created
    }finally{
        if(!published)runCatching{resolver.delete(created,null,null)}
    }
}

/** Only invoked by an explicit export and document selection. Stream each original separately. */
fun Library.exportFavorites(rows:List<Entry>,out:OutputStream){
    require(rows.isNotEmpty() && rows.all{it.live && it.kind=="image" && it.data.optBoolean("favorite")})
    require(rows.all{file(it.id).isFile}){"원본이 모두 내려받아진 뒤에 내보낼 수 있어요"}
    val manifest=JSONArray()
    ZipOutputStream(out.buffered()).use{archive->
        rows.forEachIndexed{i,e->
            val name="images/"+(i+1).toString().padStart(4,'0')+"_"+e.id+e.suffix()
            archive.putNextEntry(ZipEntry(name))
            file(e.id).inputStream().use{it.copyTo(archive,65536)}
            archive.closeEntry()
            val d=e.data
            manifest.put(e.publicMetadata().put("file",name).put("favorite_at",d.opt("favorite_at")?:JSONObject.NULL)
                .put("prompt",joined(d.text("quality_prompt"),d.text("prompt")))
                .put("negative_prompt",joined(d.text("quality_negative_prompt"),d.text("negative"))))
        }
        archive.putNextEntry(ZipEntry("manifest.json"))
        archive.write(JSONObject().put("version",2).put("images",manifest).toString(2).toByteArray())
        archive.closeEntry()
    }
}

fun Library.receiveOriginal(e:Entry){
    require(e.kind=="image" && e.rev.isNotEmpty() && e.live)
    val peer=currentPeer()
    synchronized(transferLock){
        val target=file(e.id)
        if(!target.isFile)peer.download(e.id,target)
        clearPreview(e.id)
    }
}
internal val transferLock=Any()
