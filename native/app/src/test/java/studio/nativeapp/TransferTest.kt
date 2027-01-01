package studio.nativeapp
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URL
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class TransferTest {
    @get:Rule val temp=TemporaryFolder()
    @Test fun reconnectAndReplace(){
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val dest=File(temp.root,"example.png")
        val part=File(dest.path+".part")
        val marker=File(dest.path+".etag")
        var range=""
        var changed=false
        var corrupt=false
        server.createContext("/file"){r->
            range=r.requestHeaders.getFirst("Range")?:""
            val resume=!changed && range=="bytes=4-" && r.requestHeaders.getFirst("If-Range")=="first"
            val body=if(resume)"56789" else "abcdefghi"
            if(corrupt)r.responseHeaders.add("X-Studio-SHA256","e".repeat(64))
            r.responseHeaders.add("ETag",if(changed)"next" else "first")
            if(resume)r.responseHeaders.add("Content-Range","bytes 4-8/9")
            r.sendResponseHeaders(if(resume)206 else 200,body.length.toLong())
            r.responseBody.use{it.write(body.toByteArray())}
        }
        server.start()
        try{
            val url=URL("http://127.0.0.1:"+server.address.port+"/file")
            part.writeText("1234")
            marker.writeText("first")
            fetchOriginal(url,"test",dest)
            assertEquals("bytes=4-",range)
            assertEquals("123456789",dest.readText())
            assertFalse(marker.exists())
            assertFalse(part.exists())
            dest.delete()
            changed=true
            part.writeText("1234")
            marker.writeText("first")
            fetchOriginal(url,"test",dest)
            assertEquals("abcdefghi",dest.readText())
            corrupt=true
            assertTrue(runCatching{fetchOriginal(url,"test",dest,true)}.isFailure)
            assertEquals("abcdefghi",dest.readText())
            assertFalse(part.exists())
            assertFalse(marker.exists())
        }finally{server.stop(0)}
    }
}