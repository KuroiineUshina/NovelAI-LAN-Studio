package studio.nativeapp

import java.io.File
import java.util.UUID

const val PREVIEW_ONLY=-1
private const val PREVIEW_BUDGET=64L*1024*1024
private const val PREVIEW_COUNT=500
private const val PREVIEWS_PER_SYNC=100

fun Library.downloadLimit():Int=when(prefs.getString("downloads","30")){
    "0"->0
    "preview"->PREVIEW_ONLY
    "200"->200
    "all"->Int.MAX_VALUE
    else->30
}

private val Library.previewDir get()=File(ctx.cacheDir,scope+"previews")
fun Library.previewFile(id:String)=File(previewDir,UUID.fromString(id).toString()+".webp")
fun Library.clearPreview(id:String){
    val file=previewFile(id)
    for(ext in listOf("",".etag",".part"))File(file.path+ext).delete()
}

data class PreviewResult(val copied:Int,val failed:Int)

/** Preview data is disposable and never participates in original image exports or uploads. */
fun Library.syncPreviews(peer:RemoteLibrary,server:String,missing:List<Entry>):PreviewResult{
    val dir=previewDir
    if(!dir.isDirectory && !dir.mkdirs())return PreviewResult(0,1)
    val recent=missing.take(PREVIEW_COUNT)
    val wanted=recent.mapTo(mutableSetOf()){it.id}
    fun prune(){
        for(f in dir.listFiles().orEmpty()){
            if(f.isFile && f.name.substringBefore('.') !in wanted)f.delete()
        }
    }
    prune()
    var copied=0
    var failed=0
    var bytes=0L
    for(e in recent){
        val file=previewFile(e.id)
        if(bytes>=PREVIEW_BUDGET){
            clearPreview(e.id)
            continue
        }
        var fetched=false
        if(!file.isFile && bytes+2L*1024*1024<=PREVIEW_BUDGET && copied<PREVIEWS_PER_SYNC && failed<10){
            try{
                synchronized(transferLock){
                    if(!this.file(e.id).isFile){
                        peer.preview(server,e.id,file)
                        try{
                            check(file.length() in 1..2L*1024*1024)
                            val size=imageSize(file.readBytes())
                            check(maxOf(size.first,size.second)<=640)
                        }catch(ex:Exception){
                            clearPreview(e.id)
                            throw ex
                        }
                        fetched=true
                        copied++
                    }
                }
            }catch(ex:Exception){
                if(ex is PeerError && ex.status in setOf(401,403))throw ex
                failed++
            }
        }
        bytes+=file.length()
        if(bytes>PREVIEW_BUDGET){
            if(fetched)copied--
            clearPreview(e.id)
        }
    }
    return PreviewResult(copied,failed)
}

