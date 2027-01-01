package studio.nativeapp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.net.URL
import java.net.HttpURLConnection
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class PairingTest{
    @Test fun requestApproveSyncRevoke(){
        val pc=File(System.getProperty("studio.pcPath")!!)
        val proc=ProcessBuilder("python","-u","-m","backend.tests.fixture_http","--pair","--web").directory(pc)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val ctx:Context=ApplicationProvider.getApplicationContext()
        val db=Library(ctx,"approval")
        try{
            val reader=proc.inputStream.bufferedReader()
            val local=reader.readLine().trim().toInt()
            val lan=reader.readLine().trim().toInt()
            val port="8787"
            val address="192.168.1.4:"+port
            for(host in listOf("10.0.1.4","172.31.1.2","100.69.27.1","169.254.36.27")){
                Peer(host+":"+port,db)
            }
            for(host in listOf("1.2.3.4","172.32.0.1","192.168.0.2000","127.0.0.1","100.128.0.1","10.2.3.4/")){
                assertTrue(runCatching{Peer(host+":"+port,db)}.isFailure)
            }
            val vault=object:DeviceSecrets{
                val values=mutableMapOf<String,String>()
                override fun get(id:String)=values[id].orEmpty()
                override fun put(id:String,value:String){values[id]=value}
            }
            val admin=Peer(address,db,vault){URL("http://127.0.0.1:"+local+it)}
            fun phone()=Peer(address,db,vault){URL("http://127.0.0.1:"+lan+it)}
            fun status(run:()->Unit)= (runCatching(run).exceptionOrNull() as? PeerError)?.status
            val mobile=phone()
            assertEquals(401,status{mobile.json("/api/native/identity")})
            assertTrue(runCatching{mobile.identify(false)}.isFailure)
            assertTrue(vault.values.isEmpty())
            assertNull(mobile.identify(true))
            assertNull(mobile.identify(false))
            val waiting=admin.json("/api/admin/devices").array("items").getJSONObject(0)
            assertEquals("pending",waiting.text("status"))
            assertEquals(if(ctx.packageName==PROMOTED_ID)"랜스튜디오 1.1" else "랜스튜디오 Native",waiting.text("display_name"))
            val id=waiting.getString("device_id")
            assertFalse(waiting.has("pairing_secret"))
            val path="/api/admin/devices/"+id
            assertEquals("approved",admin.json(path+"/approve",JSONObject()).text("status"))
            val server=admin.json("/api/native/identity").getString("server")
            val later=phone()
            assertEquals(server,later.identify(false))
            db.bind(address,server)
            assertEquals(403,status{later.json("/api/admin/devices")})
            val entry=Entry("style/"+uid(),JSONObject().put("name","phone").put("prompt","archive"),op=uid())
            db.put(entry)
            db.replicate(later,server)
            assertFalse(db.hasPending())
            assertEquals("phone",admin.json("/api/quality-presets").array("items").getJSONObject(0).text("name"))
            val revoke=URL("http://127.0.0.1:"+local+path).openConnection() as HttpURLConnection
            try{
                revoke.requestMethod="DELETE"
                revoke.readTimeout=5000
                assertEquals(204,revoke.responseCode)
            }finally{revoke.disconnect()}
            assertEquals(401,status{later.json("/api/native/identity")})
            assertTrue(runCatching{phone().identify(false)}.exceptionOrNull() is ApprovalRequired)
            val keep=Entry("style/"+uid(),JSONObject().put("name","offline").put("prompt","saved"),op=uid())
            db.put(keep)
            assertEquals(401,status{db.replicate(later,server)})
            assertEquals(keep.op,db.find(keep.key)!!.op)
            assertEquals(1,admin.json("/api/quality-presets").array("items").length())
        }finally{
            db.close()
            proc.outputStream.close()
            if(!proc.waitFor(5,TimeUnit.SECONDS))proc.destroyForcibly()
        }
    }
}

