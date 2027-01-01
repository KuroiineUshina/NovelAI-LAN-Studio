package studio.nativeapp

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

// Run the real URL, method, headers and request writer. Only the last hop is fake.
class NovelHttpTest{
    private class Capture(url:URL,val status:Int=200):HttpsURLConnection(url){
        val sink=ByteArrayOutputStream()
        var closed=false
        override fun disconnect(){closed=true}
        override fun usingProxy()=false
        override fun connect(){error("Connection not permitted in this test")}
        override fun getCipherSuite()="offline"
        override fun getServerCertificates():Array<Certificate> = emptyArray()
        override fun getLocalCertificates():Array<Certificate> = emptyArray()
        override fun getInputStream()="""{"active":true,"tier":3,"trainingStepsLeft":100,"usage":{"isNegative":false}}""".byteInputStream()
        override fun getOutputStream()=sink
        override fun getResponseCode()=status
        override fun getErrorStream()="private body".byteInputStream()
    }
    @Test fun subscriptionDoesNotUseImageHeaders(){
        lateinit var captured:Capture
        val net=NovelHttp("Bearer test-only-123"){u->Capture(u).also{captured=it}}
        val status=accountStatus(JSONObject(String(net.call("/user/subscription",null,false))))
        assertEquals("https://image.novelai.net/user/subscription",captured.url.toString())
        assertEquals("GET",captured.requestMethod)
        assertEquals("Bearer test-only-123",captured.getRequestProperty("Authorization"))
        assertNull(captured.getRequestProperty("X-Correlation-ID"))
        assertNull(captured.getRequestProperty("X-Initiated-At"))
        assertEquals(0,captured.sink.size())
        assertFalse(captured.doOutput)
        assertFalse(captured.instanceFollowRedirects)
        assertTrue(captured.closed)
        assertEquals(100,status.optInt("remaining_anlas"))
        assertEquals(0,estimate(emptyDraft(),initialEditor(),status).cost)
    }
    @Test fun eachImageRequestUsesSixAsciiCharacters(){
        val sent=mutableListOf<Capture>()
        val net=NovelHttp("test-only-123"){u->Capture(u).also{sent.add(it)}}
        for(path in listOf("/ai/generate-image","/ai/upscale","/ai/encode-vibe","/ai/augment-image")){
            val body=JSONObject().put("input","watercolor")
            net.call(path,body,path.contains("vibe") || path.contains("augment"))
            val req=sent.last()
            assertEquals("POST",req.requestMethod)
            assertEquals("https://image.novelai.net"+path,req.url.toString())
            assertTrue(req.getRequestProperty("X-Correlation-ID").matches(Regex("[a-zA-Z0-9]{6}")))
            assertNotNull(java.time.Instant.parse(req.getRequestProperty("X-Initiated-At")))
            assertEquals("Bearer test-only-123",req.getRequestProperty("Authorization"))
            assertEquals(body.toString(),req.sink.toString("UTF-8"))
            assertTrue(req.closed)
        }
        repeat(1000){assertTrue(novelJobId().matches(Regex("[a-zA-Z0-9]{6}")))}
        assertEquals(4,sent.size)
    }
    @Test fun rejectedBalanceHasAccountSpecificMessage(){
        val net=NovelHttp("test-only-123"){u->Capture(u,400)}
        val problem=runCatching{net.call("/user/subscription",null,false)}.exceptionOrNull() as ServiceError
        val text=accountIssue(problem)
        assertTrue(text.contains("400"))
        assertTrue(text.contains("구독 조회"))
        assertFalse(text.contains("모델"))
        assertFalse(text.contains("크기"))
        assertFalse(text.contains("private body"))
        assertFalse(text.contains("test-only"))
        assertTrue(runCatching{net.call("/user/subscription",JSONObject(),false)}.isFailure)
        assertTrue(runCatching{net.call("/ai/generate-image",null,false)}.isFailure)
    }
}
