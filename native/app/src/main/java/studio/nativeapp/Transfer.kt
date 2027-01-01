package studio.nativeapp

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Publish only a complete file. If the PC's validator changes, replace the partial file. */
fun fetchOriginal(url:URL, cookie:String, dest:File, verify:Boolean=false, maxBytes:Long=128L*1024*1024) {
    val part=File(dest.path+".part")
    val marker=File(dest.path+".etag")
    val prior=if(marker.exists())marker.readText() else ""
    val offset=if(prior.isNotBlank())part.length() else 0L
    val c=url.openConnection() as HttpURLConnection
    try {
        c.instanceFollowRedirects=false
        c.connectTimeout=5000
        c.readTimeout=30000
        c.setRequestProperty("Cookie",cookie)
        c.setRequestProperty("Accept-Encoding","identity")
        if(offset>0){
            c.setRequestProperty("Range","bytes="+offset+"-")
            c.setRequestProperty("If-Range",prior)
        }
        val code=c.responseCode
        if(code==416)marker.delete()
        if(code!=200 && code!=206){
            runCatching{c.errorStream?.limited(16*1024)}
            throw PeerError(code)
        }
        val validator=c.getHeaderField("ETag").orEmpty()
        val size=c.contentLengthLong
        val resume=code==206
        val total=size+if(resume)offset else 0L
        check(size>0 && total in 1..maxBytes)
        if(resume){
            val expected="bytes "+offset+"-"+(total-1)+"/"+total
            if(offset==0L || prior!=validator || c.getHeaderField("Content-Range")!=expected){
                marker.delete()
                error("원본이 달라 다음 동기화에서 다시 받아요")
            }
        }
        check(dest.parentFile!!.usableSpace>size+64L*1024*1024){"저장 공간 부족"}
        FileOutputStream(part,resume).use{out->
            marker.writeText(validator)
            c.inputStream.use{input->check(input.copyTo(out,65536)==size)}
            out.fd.sync()
        }
        val expectedDigest=c.getHeaderField("X-Studio-SHA256")
        if(verify || expectedDigest!=null){
            if(expectedDigest==null || part.inputStream().fileDigest()!=expectedDigest){
                marker.delete()
                part.delete()
                error("원본과 내용이 달라 다음 동기화에서 다시 받아요")
            }
        }
        check(part.length()==total && part.renameTo(dest))
        marker.delete()
    } finally {c.disconnect()}
}
