package studio.nativeapp

import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exercise real HTTP, UTF-8 payloads exceeding the page cap, a restart and a second desktop writer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class BulkSyncTest {
    @Test fun resumeInterruptedInitialSyncAndRestore(){
        val pc=File(System.getProperty("studio.pcPath")!!)
        val proc=ProcessBuilder("python","-u","-m","backend.tests.fixture_http","--bulk").directory(pc)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val db=Library(ApplicationProvider.getApplicationContext(),"bulk")
        try{
            val port=proc.inputStream.bufferedReader().readLine().trim().toInt()
            val client=Peer("10.0.0.1:8787",db){URL("http://127.0.0.1:"+port+it)}
            val server=client.json("/api/native/identity").getString("server")
            db.bind(client.address,server)
            var pages=0
            var received=0
            val tracking=object:RemoteLibrary by client{
                override fun json(path:String,obj:JSONObject?,method:String):JSONObject{
                    val data=client.json(path,obj,method)
                    if(path.startsWith("/api/native/pull?")){
                        pages++
                        if(pages==4)throw IOException("disconnected after three complete pages")
                        received+=data.getJSONArray("items").length()
                    }
                    return data
                }
            }
            val failure=runCatching{db.replicate(tracking,server,0)}.exceptionOrNull()
            assertTrue(failure?.toString(),failure is IOException)
            db.close()
            assertEquals("1",db.setting("scanning"))
            assertTrue(received in 100..299)
            assertEquals(received,db.list().size)
            val phone=db.list().first()
            val desktop=db.list().last()
            val edit=desktop.data.copyJson().put("prompt","PC changed an already delivered page")
            client.json("/api/quality-presets/"+desktop.id,edit,"PUT")
            db.savePreset(phone,phone.data.copyJson().put("prompt","typed offline"))
            db.replicate(tracking,server,0)
            val complete=db.list()
            assertEquals(5003,complete.size)
            assertTrue(complete.all{it.live && !it.pending && it.conflict.isBlank()})
            assertEquals(5003,complete.map{it.name}.toSet().size)
            assertEquals("typed offline",db.find(phone.key)!!.data.text("prompt"))
            assertEquals(edit.text("prompt"),db.find(desktop.key)!!.data.text("prompt"))
            assertEquals(5005,received)
            assertEquals("",db.setting("scanning"))
            assertFalse(db.needsSync(client,server))
            val checkpoint=db.setting("cursor")
            db.replicate(tracking,server,0)
            assertEquals(checkpoint,db.setting("cursor"))
            assertEquals(5005,received)
            db.store("proof","0".repeat(32))
            assertTrue(db.needsSync(client,server))
            db.replicate(client,server,0)
            assertEquals(5003,db.list().size)
            assertFalse(db.needsSync(client,server))
        }finally{
            db.close()
            proc.outputStream.close()
            if(!proc.waitFor(5,TimeUnit.SECONDS))proc.destroyForcibly()
        }
    }
}

