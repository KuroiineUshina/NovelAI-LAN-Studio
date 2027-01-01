package studio.nativeapp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class PromotionTest{
    private val ctx:Context=ApplicationProvider.getApplicationContext()
    @Test fun addressesAreSuggestionsOnly(){
        assertEquals("192.168.0.6:8787",mainAddress("http://192.168.0.6:8788/"))
        assertEquals("100.65.12.15:8787",mainAddress("100.65.12.15:8788"))
        for(a in listOf("example.org:8788","203.0.113.6:8788","127.0.0.1:8788","10.0.0.1:8787","10.0.0.2:8788/api","10.1.2.300:8788")){
            assertNull(a,mainAddress(a))
        }
    }
    @Test fun oldReplicaIsArchivedAndNeverReplayed(){
        val oldId=uid()
        val newId=uid()
        val host="192.168.0.7:8788"
        val main="192.168.0.7:8787"
        val row=Entry("style/"+uid(),JSONObject().put("name","old").put("prompt","sketch"),op=uid())
        val image=Entry("image/"+uid(),JSONObject().put("name","old picture"),op=uid())
        val vault=ctx.getSharedPreferences("vault",0)
        vault.edit().putString("NAI","opaque").putString("device_"+host,"test token").commit()
        Library(ctx,"").use{old->
            old.bind(host,oldId)
            old.prefs.edit().putString("font","나눔고딕").putString("provider","Claude")
                .putString("model_Claude","test-model").putBoolean("auto",true)
                .putString("unconfirmedPcJob","old").putString("downloads","all").commit()
            old.put(row)
            old.put(image)
            old.file(image.id).atomicWrite(byteArrayOf(8,5,1))
            old.startSend(row)
            old.store("cursor","708")
            old.drafts.edit(emptyDraft().put("description_prompt","private test"))
            old.reserve(emptyDraft().put("mode","txt2img").put("repeat_count",1))
        }
        val bytes=ctx.getDatabasePath("native-v1.db").readBytes()
        Library(ctx,PRIMARY_SCOPE).use{db->
            assertTrue(db.showConnectionOnUpgrade)
            assertEquals("나눔고딕",db.prefs.getString("font",null))
            assertEquals("test-model",db.prefs.getString("model_Claude",null))
            assertEquals(main,db.prefs.getString("address",null))
            assertFalse(db.prefs.getBoolean("auto",true))
            assertEquals(PREVIEW_ONLY,db.downloadLimit())
            assertEquals("opaque",vault.getString("NAI",null))
            assertFalse(vault.contains("device_"+main))
            assertTrue(db.jobs().isEmpty())
            assertNull(db.inFlight(row.key))
            assertFalse(db.hasPending())
            assertFalse(db.file(image.id).exists())
            assertNull(db.setting("cursor"))
            for(field in listOf("unconfirmedPcJob","host","server","boundServer","draftOp","pairingHost","draftConflict","draftAttempt"))
                assertFalse(field,db.prefs.contains(field))
            db.drafts.migrate()
            assertEquals("",db.drafts.current.text("description_prompt"))
            assertFalse(db.drafts.pending)
            assertEquals("자동 동기화를 멈췄어요",db.connect(host,automatic=true))
            assertTrue(runCatching{Peer(host,db).identify(true)}.exceptionOrNull() is IllegalArgumentException)
            val old=db.readFormerLibrary()
            assertTrue(old.pendingJob)
            assertEquals("private test",old.draft!!.text("description_prompt"))
            assertEquals(image.id,old.originals.single().id)
            assertEquals(2,old.entries.size)
            assertArrayEquals(bytes,ctx.getDatabasePath("native-v1.db").readBytes())
            db.bind(main,newId)
            assertFalse(db.showConnectionOnUpgrade)
            db.prefs.edit().putString("downloads","30").putBoolean("auto",true).commit()
            db.store("cursor","7")
            db.file(image.id).atomicWrite(byteArrayOf(7,2,1))
        }
        Library(ctx,PRIMARY_SCOPE).use{db->
            assertTrue(db.prefs.getBoolean("auto",false))
            assertEquals(30,db.downloadLimit())
            assertEquals("7",db.setting("cursor"))
            assertEquals(newId,db.prefs.getString("boundServer",null))
            assertTrue(runCatching{db.bind(main,oldId)}.isFailure)
            assertArrayEquals(byteArrayOf(7,2,1),db.file(image.id).readBytes())
        }
        Library(ctx,"").use{old->
            assertEquals(oldId,old.prefs.getString("server",null))
            assertEquals("708",old.setting("cursor"))
            assertEquals(row.op,old.inFlight(row.key)!!.op)
            assertArrayEquals(byteArrayOf(8,5,1),old.file(image.id).readBytes())
        }
    }
    @Test fun everyDefaultLibraryUsesTheCorrectStorage(){
        Library(ctx).use{db->
            if(ctx.packageName==PROMOTED_ID){
                assertEquals(PRIMARY_SCOPE,db.scope)
                assertEquals(PREVIEW_ONLY,db.downloadLimit())
            }else{
                assertEquals("com.novelai.lanstudio.nativeapp",ctx.packageName)
                assertEquals("",db.scope)
            }
            assertFalse(db.hasPreviewArchive)
            assertFalse(db.showConnectionOnUpgrade)
            assertFalse(db.prefs.contains("address"))
        }
    }
}
