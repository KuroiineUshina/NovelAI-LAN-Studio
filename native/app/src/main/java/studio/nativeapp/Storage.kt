package studio.nativeapp

import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

fun InputStream.fileDigest():String=use{stream->
    val hash=MessageDigest.getInstance("SHA-256")
    val buf=ByteArray(65536)
    while(true){
        val n=stream.read(buf)
        if(n<0)break
        hash.update(buf,0,n)
    }
    hash.digest().joinToString(""){"%02x".format(it)}
}

fun Library.volumes():Map<File,String>{
    val result=linkedMapOf(ctx.filesDir to "내부 저장소")
    ctx.getExternalFilesDirs(null).filterNotNull().forEachIndexed{i,dir->
        result[File(dir,"studio")]=if(i==0)"앱 전용 외부 저장소" else "이동식 저장소 "+i
    }
    return result
}
val Library.root:File get()=prefs.getString("storageRoot",null)?.let{File(it)}?:ctx.filesDir

fun Library.requireStorage(){
    check(root in volumes() && (root.isDirectory || root.mkdirs()) && root.canWrite()){"선택한 저장소를 연결하세요"}
}

private fun Library.libraryFiles(folder:File):List<File>{
    val valid=Regex(Regex.escape(scope)+"""[a-f0-9-]{36}\.png(?:\.part|\.etag)?""")
    val asset=Regex("""[a-f0-9-]{36}\.png""")
    val encoding=Regex("""[a-f0-9]{64}""")
    return buildList{
        addAll(folder.listFiles().orEmpty().filter{it.isFile&&it.name.matches(valid)})
        addAll(File(folder,scope+"assets").listFiles().orEmpty().filter{it.isFile&&it.name.matches(asset)})
        addAll(File(folder,scope+"vibe").listFiles().orEmpty().filter{it.isFile&&it.name.matches(encoding)})
    }
}

/** The old location is authoritative until every copy verifies and the new path commits. */
fun Library.moveLibrary(target:File):Int=synchronized(syncLock){
    val source=root
    requireStorage()
    require(target in volumes() && target!=source){"다른 저장 위치를 선택하세요"}
    check(jobs().none{it.active}){"생성 대기열이 끝난 뒤 이동하세요"}
    synchronized(transferLock){
        check(target.isDirectory||target.mkdirs())
        val files=libraryFiles(source)
        check(target.usableSpace>files.sumOf{it.length()}+64L*1024*1024){"저장 공간이 부족해요"}
        for(file in files){
            val dest=File(target,file.relativeTo(source).path)
            val digest=file.inputStream().fileDigest()
            if(dest.exists()){
                check(dest.isFile && dest.inputStream().fileDigest()==digest){"대상에 내용이 다른 파일이 있어 이동하지 않았어요"}
                continue
            }
            val temp=File(dest.parentFile,uid()+".moving")
            try{
                dest.parentFile?.mkdirs()
                FileOutputStream(temp).use{out->file.inputStream().use{it.copyTo(out,65536)};out.fd.sync()}
                check(temp.inputStream().fileDigest()==digest && temp.renameTo(dest)){"파일 검증 실패"}
            }finally{temp.delete()}
        }
        check(prefs.edit().putString("storageRoot",target.absolutePath).commit())
        for(file in files)file.delete()
        files.size
    }
}

/** Only hide expired temporary rows after a confirmed upload. Unsynced originals are never culled. */
fun Library.expireLocal(now:Instant=Instant.now()){
    transaction{
        for(e in expirableImages()){
            if(e.data.optBoolean("favorite"))continue
            val limit=runCatching{Instant.parse(e.data.text("expires"))}.getOrNull()?:continue
            if(!limit.isAfter(now))put(e.copy(state="expired"))
        }
    }
}

/** A user-selected folder gets copies only. Its files are never read during normal synchronization. */
fun Library.copyOriginals(tree:Uri,images:List<Entry>):Int{
    require(images.isNotEmpty())
    val resolver=ctx.contentResolver
    val parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
    val dest=checkNotNull(DocumentsContract.createDocument(resolver,parent,DocumentsContract.Document.MIME_TYPE_DIR,
        "LAN-Studio-"+LocalDate.now()+"-"+uid().take(6))){"선택한 폴더에 쓸 수 없어요"}
    var n=0
    for(e in images){
        require(e.live && e.kind=="image")
        val f=file(e.id)
        if(!f.isFile)continue
        val uri=checkNotNull(DocumentsContract.createDocument(resolver,dest,e.mime(),e.id+e.suffix()))
        checkNotNull(resolver.openOutputStream(uri,"wt")).use{out->f.inputStream().use{it.copyTo(out,65536)}}
        val hash=checkNotNull(resolver.openInputStream(uri)).fileDigest()
        check(hash==f.inputStream().fileDigest()){"내보낸 사본이 원본과 일치하지 않아요"}
        n++
    }
    return n
}

fun Library.mobileStats(today:LocalDate=LocalDate.now(),zone:ZoneId=ZoneId.systemDefault()):JSONObject {
    val days=(6 downTo 0).associate{today.minusDays(it.toLong()) to 0}.toMutableMap()
    var lifetime=0
    readableDatabase.rawQuery("SELECT v FROM checkpoints WHERE k LIKE 'generated/%'",null).use{c->
        while(c.moveToNext()){
            val date=Instant.parse(JSONObject(c.getString(0)).getString("created")).atZone(zone).toLocalDate()
            lifetime++
            if(date in days)days[date]=days.getValue(date)+1
        }
    }
    val local=list().filter{it.kind=="image" && it.live && file(it.id).isFile}
    return JSONObject().put("daily",JSONArray(days.map{(date,n)->JSONObject().put("date",date.toString()).put("count",n)}))
        .put("lifetime",lifetime).put("today",days[today]).put("last_7_days",days.values.sum())
        .put("temporary",local.count{!it.data.optBoolean("favorite")}).put("favorites",local.count{it.data.optBoolean("favorite")})
}

