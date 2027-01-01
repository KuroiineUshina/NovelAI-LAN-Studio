package studio.nativeapp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import org.json.JSONArray
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LibraryUpgradeTest{
    private val ctx:Context=ApplicationProvider.getApplicationContext()
    @Test fun disconnectStopsWorkersButKeepsIdentityAndPendingEdits(){
        val host="192.168.1.2:8787"
        val id=uid()
        val scope="paired"
        val vault=ctx.getSharedPreferences("vault",0)
        val row=Entry("style/"+uid(),JSONObject().put("name","unsubmitted"),op=uid())
        Library(ctx,scope).use{db->
            db.bind(host,id)
            vault.edit().putString("device_"+host,"fake").putString("device_10.0.0.2:8787","old")
                .putString("NAI","unchanged").putString("hook_demo","unchanged").commit()
            db.prefs.edit().putBoolean("auto",true).putString("pairingHost",host)
                .putString("unconfirmedPcJob","uncertain").commit()
            db.put(row)
            db.store("cursor","112")
            db.disconnect()
            // An already scheduled worker cannot reconnect on its own.
            db.connect(host,automatic=true)
        }
        Library(ctx,scope).use{db->
            assertFalse(vault.contains("device_"+host))
            assertFalse(vault.contains("device_10.0.0.2:8787"))
            for(name in listOf("NAI","hook_demo"))assertEquals("unchanged",vault.getString(name,null))
            for(name in listOf("server","host","pairingHost"))assertFalse(db.prefs.contains(name))
            assertFalse(db.prefs.getBoolean("auto",true))
            assertEquals("uncertain",db.prefs.getString("unconfirmedPcJob",null))
            assertEquals(row.op,db.find(row.key)!!.op)
            assertEquals("112",db.setting("cursor"))
            assertTrue(runCatching{db.bind(host,uid())}.isFailure)
            assertFalse(db.prefs.contains("server"))
            db.bind("10.0.1.5:8787",id)
            assertEquals(id,db.prefs.getString("server",null))
        }
    }
    @Test fun oldDraftAndPendingRowsSurviveUpgrade(){
        val scope="v1"
        val key="style/"+uid()
        val op=uid()
        ctx.openOrCreateDatabase(scope+"native-v1.db",0,null).use{old->
            old.execSQL("CREATE TABLE entries(k TEXT PRIMARY KEY, payload TEXT, rev TEXT, op TEXT, conflict TEXT, remote TEXT)")
            old.execSQL("INSERT INTO entries VALUES(?,?,?,?,?,?)",arrayOf(key,"""{"name":"test","prompt":"charcoal"}""","",op,"",""))
            old.version=1
        }
        ctx.getSharedPreferences(scope+"studio",0).edit().putString("style",key)
            .putString("size","1216x832").putString("pos","rain").putString("seed","0").commit()
        Library(ctx,scope).use{db->
            db.drafts.migrate()
            assertEquals("charcoal",db.drafts.current.text("quality_prompt"))
            assertEquals("rain",db.drafts.current.text("description_prompt"))
            assertEquals(0L,db.drafts.current.obj("parameters").getLong("seed"))
            assertEquals(1216,db.drafts.current.obj("parameters").getInt("width"))
            assertTrue(db.drafts.pending)
            assertEquals(op,db.find(key)!!.op)
            assertTrue(db.jobs().isEmpty())
            assertNull(db.inFlight(key))
            val changed=db.drafts.current.put("description_prompt","edited")
            db.drafts.edit(changed)
            db.drafts.migrate()
            assertEquals("edited",db.drafts.current.text("description_prompt"))
        }
    }
    @Test fun migrationVerifiedAndSafeOnConflict(){
        Library(ctx,"move").use{db->
            val src=db.root
            val dest=db.volumes().keys.first{it!=src}
            val id=uid()
            val orig=byteArrayOf(7,6,5)
            db.file(id).atomicWrite(orig)
            val mask=db.newAsset(byteArrayOf(3,2,1))
            val vibeFile="movevibe/"+"a".repeat(64)
            File(src,vibeFile).atomicWrite(byteArrayOf(1,1,2))
            val existing=File(dest,db.file(id).name)
            existing.atomicWrite(byteArrayOf(1))
            assertTrue(runCatching{db.moveLibrary(dest)}.isFailure)
            assertEquals(src,db.root)
            assertArrayEquals(orig,db.file(id).readBytes())
            assertArrayEquals(byteArrayOf(1),existing.readBytes())
            existing.delete()
            assertEquals(3,db.moveLibrary(dest))
            assertEquals(dest,db.root)
            assertArrayEquals(orig,db.file(id).readBytes())
            assertArrayEquals(byteArrayOf(3,2,1),db.asset(mask).readBytes())
            assertArrayEquals(byteArrayOf(1,1,2),File(dest,vibeFile).readBytes())
            assertEquals(3,db.moveLibrary(src))
            assertArrayEquals(orig,db.file(id).readBytes())
        }
    }
    @Test fun expirationAndStatistics(){
        Library(ctx,"expire").use{db->
            val now=Instant.parse("2026-12-26T12:00:00Z")
            val old=JSONObject().put("model","nai-diffusion-5-full").put("expires",now.minusSeconds(100).toString()).put("created",now.minusSeconds(604900).toString())
            val fresh=old.copyJson().put("expires",now.plusSeconds(1).toString())
            val data=listOf(Entry("image/"+uid(),old.copyJson(),"1"),Entry("image/"+uid(),old.copyJson(),op=uid()),
                Entry("image/"+uid(),old.copyJson().put("favorite",true),"3"),Entry("image/"+uid(),fresh,"4"))
            for((index,e) in data.withIndex()){
                db.put(e)
                db.file(e.id).atomicWrite(byteArrayOf(1))
                db.store("generated/"+e.id,JSONObject().put("created",now.minusSeconds(index*3L*86400).toString()).toString())
            }
            db.expireLocal(now)
            assertEquals("expired",db.find(data[0].key)!!.state)
            assertTrue(db.file(data[0].id).exists())
            for(e in data.drop(1))assertTrue(db.find(e.key)!!.live)
            val stats=db.mobileStats(LocalDate.of(2026,12,26),ZoneId.of("UTC"))
            assertEquals(4,stats.getInt("lifetime"))
            assertEquals(1,stats.getInt("today"))
            assertEquals(3,stats.getInt("last_7_days"))
            assertEquals(2,stats.getInt("temporary"))
            assertEquals(1,stats.getInt("favorites"))
            db.recover(db.find(data[0].key)!!)
            val retained=db.find(data[0].key)!!
            assertFalse(retained.live)
            assertEquals(4,db.list().count{it.live})
            val copy=db.list().single{v->data.none{it.key==v.key}}
            assertArrayEquals(db.file(retained.id).readBytes(),db.file(copy.id).readBytes())
            db.prefs.edit().putString("editor",JSONObject().put("source_asset_id",retained.id).toString()).commit()
            assertTrue(runCatching{db.discardLocal(retained)}.isFailure)
            assertTrue(db.file(retained.id).isFile)
            db.prefs.edit().remove("editor").commit()
            db.discardLocal(retained)
            assertNull(db.find(retained.key))
            assertFalse(db.file(retained.id).isFile)
            assertTrue(db.file(copy.id).isFile)
        }
    }
    @Test fun aPurgedTrashTitleCannotBecomeAnEmptyPreset(){
        Library(ctx,"purged").use{db->
            val key="style/"+uid()
            val e=Entry(key,JSONObject().put("name","title only"),op=uid(),state="restoring",
                conflict="이미 삭제됨",remote=JSONObject().put("key",key).put("removed",true).toString(),
                control=JSONObject().put("root",key).put("token",uid()).toString())
            db.put(e)
            assertFalse(db.canMakeCopy(e))
            assertTrue(runCatching{db.resolve(e,true)}.isFailure)
            db.resolve(e,false)
            val result=db.find(key)!!
            assertEquals("expired",result.state)
            assertFalse(result.pending)
            assertFalse(db.hasPending())
            assertTrue(runCatching{db.recover(result)}.isFailure)
            db.discardLocal(result)
            assertNull(db.find(key))
        }
    }
    @Test fun staleEditorsAndDanglingRelationshipsAreRejected(){
        Library(ctx,"presets").use{db->
            val person=Entry("person/"+uid(),JSONObject())
            val draft=JSONObject().put("name","S").put("prompt","hat").put("subject_type","other")
            db.savePreset(person,draft)
            assertEquals("S",db.find(person.key)!!.data.text("tag_name"))
            assertTrue(runCatching{db.savePreset(person,draft)}.isFailure)
            val outfit=Entry("outfit/"+uid(),JSONObject())
            assertTrue(runCatching{db.savePreset(outfit,draft.copyJson().put("preset_id",uid()))}.isFailure)
            db.savePreset(outfit,draft.copyJson().put("preset_id",person.id))
            assertTrue(runCatching{db.requestDelete(db.find(person.key)!!)}.isFailure)
            val set=Entry("set/"+uid(),JSONObject())
            assertTrue(runCatching{db.savePreset(set,draft.copyJson().put("preset_ids",JSONArray().put(person.id).put(person.id)))}.isFailure)
            val e=Entry("style/"+uid(),draft.copyJson(),rev="previous",op=uid())
            db.put(e)
            db.requestDelete(e)
            db.recover(db.find(e.key)!!)
            assertEquals(e.op,db.find(e.key)!!.op)
        }
    }
}
