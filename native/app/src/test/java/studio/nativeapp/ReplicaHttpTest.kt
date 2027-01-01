package studio.nativeapp

import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.net.URL
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ReplicaHttpTest {
    @Test fun twoPhonesAndDesktop() {
        val root=File(System.getProperty("studio.pcPath")!!)
        val process=ProcessBuilder("python","-u","-m","backend.tests.fixture_http").directory(root)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val a=Library(ApplicationProvider.getApplicationContext(),"phoneA")
        val b=Library(ApplicationProvider.getApplicationContext(),"phoneB")
        try{
            val port=process.inputStream.bufferedReader().readLine().trim().toInt()
            val client=Peer("10.0.0.1:8787",a){URL("http://127.0.0.1:"+port+it)}
            val server=client.json("/api/native/identity").getString("server")
            a.replicate(client,server)
            b.replicate(client,server)
            assertFalse(a.needsSync(client,server))
            val key="style/"+uid()
            val e=Entry(key,JSONObject().put("name","한국어 이름").put("prompt","original"),op=uid())
            a.put(e)
            val broken=object:RemoteLibrary by client{
                override fun json(path:String,obj:JSONObject?,method:String):JSONObject {
                    val result=client.json(path,obj,method)
                    if(path=="/api/native/change")throw IOException("dropped response")
                    return result
                }
            }
            assertTrue(runCatching{a.replicate(broken,server)}.isFailure)
            a.close()
            assertEquals(e.op,a.find(key)!!.op)
            a.replicate(client,server)
            assertEquals("",a.find(key)!!.op)
            b.replicate(client,server)
            assertEquals("한국어 이름",b.find(key)!!.name)
            assertEquals(1,client.json("/api/quality-presets").getJSONArray("items").length())
            val old=a.find(key)!!
            a.put(old.copy(data=old.data.copyJson().put("prompt","a"),op=uid()))
            b.put(old.copy(data=old.data.copyJson().put("prompt","b"),op=uid()))
            a.replicate(client,server)
            b.replicate(client,server)
            val conflict=b.find(key)!!
            assertTrue(conflict.conflict.isNotBlank())
            assertEquals("b",conflict.data.text("prompt"))
            b.resolve(conflict,true)
            b.replicate(client,server)
            a.replicate(client,server)
            assertEquals(2,a.list().size)
            assertEquals("a",b.find(key)!!.data.text("prompt"))
            a.requestDelete(a.find(key)!!)
            a.replicate(client,server)
            b.replicate(client,server)
            assertEquals("trash",b.find(key)!!.state)
            b.recover(b.find(key)!!)
            b.replicate(client,server)
            a.replicate(client,server)
            assertTrue(a.find(key)!!.live)
            val imageKey="image/"+uid()
            val req=emptyDraft().put("description_prompt","ocean").put("mode","img2img")
            val image=Entry(imageKey,JSONObject().put("request",req).put("prompt","ocean"),op=uid())
            val bytes=File(root,"assets/app-icon.png").readBytes()
            a.file(image.id).writeBytes(bytes)
            a.put(image)
            a.replicate(client,server)
            b.replicate(client,server)
            assertArrayEquals(bytes,b.file(image.id).readBytes())
            assertEquals("img2img",b.find(imageKey)!!.data.getString("mode"))
            Library(a.ctx,"cache-only").use{cache->
                cache.prefs.edit().putString("downloads","preview").commit()
                assertEquals(PREVIEW_ONLY,cache.downloadLimit())
                var full=0
                var previews=0
                val observe=object:RemoteLibrary by client{
                    override fun preview(server:String,id:String,dest:File){
                        previews++
                        client.preview(server,id,dest)
                    }
                    override fun download(id:String,dest:File){
                        full++
                        client.download(id,dest)
                    }
                }
                cache.replicate(observe,server,0)
                assertFalse(cache.file(image.id).isFile)
                assertFalse(cache.previewFile(image.id).isFile)
                cache.replicate(observe,server,cache.downloadLimit())
                assertFalse(cache.file(image.id).isFile)
                val small=cache.previewFile(image.id)
                assertTrue(small.isFile)
                assertEquals(640 to 640,imageSize(small.readBytes()))
                cache.replicate(observe,server,PREVIEW_ONLY)
                assertEquals(1,previews)
                assertEquals(0,full)
                cache.replicate(observe,server,1)
                assertEquals(1,full)
                assertFalse(small.exists())
                assertArrayEquals(bytes,cache.file(image.id).readBytes())
            }
            b.put(galleryEdit(b.find(imageKey)!!,listOf("바다","여름"),true))
            a.put(galleryEdit(a.find(imageKey)!!,listOf("blue"),false))
            b.replicate(client,server)
            a.replicate(client,server)
            val annotated=a.find(imageKey)!!
            assertEquals(setOf("바다","여름","blue"),annotated.tags())
            assertTrue(annotated.data.getBoolean("favorite"))
            b.replicate(client,server)
            a.drafts.edit(a.drafts.current.put("description_prompt","a"))
            b.drafts.edit(b.drafts.current.put("quality_prompt","b").put("nsfw_enabled",true))
            a.replicate(client,server)
            b.replicate(client,server)
            a.replicate(client,server)
            assertEquals("a",b.drafts.current.text("description_prompt"))
            assertEquals("b",a.drafts.current.text("quality_prompt"))
            assertTrue(a.drafts.current.getBoolean("nsfw_enabled"))
            a.drafts.edit(a.drafts.current.put("description_prompt","phone A"))
            b.drafts.edit(b.drafts.current.put("description_prompt","phone B"))
            a.replicate(client,server)
            b.replicate(client,server)
            assertNotNull(b.drafts.conflict)
            b.drafts.choose(false)
            assertEquals("phone B",b.drafts.backup!!.text("description_prompt"))
            assertEquals("phone A",b.drafts.current.text("description_prompt"))
            assertFalse(b.needsSync(client,server))
            // Type a second change while the first request is in flight.
            val typing=object:RemoteLibrary by client{
                override fun json(path:String,obj:JSONObject?,method:String):JSONObject{
                    val reply=client.json(path,obj,method)
                    if(path=="/api/native/draft"){
                        b.drafts.edit(b.drafts.current.put("description_prompt","continued"))
                    }
                    return reply
                }
            }
            b.drafts.edit(b.drafts.current.put("description_prompt","typing"))
            b.replicate(typing,server)
            assertEquals("continued",b.drafts.current.text("description_prompt"))
            assertTrue(b.drafts.pending)
            b.replicate(client,server)
            a.replicate(client,server)
            assertEquals("continued",a.drafts.current.text("description_prompt"))
            // Reconnect after a lost draft response and a second edit to that same field.
            val lostDraft=object:RemoteLibrary by client{
                override fun json(path:String,obj:JSONObject?,method:String):JSONObject{
                    val reply=client.json(path,obj,method)
                    if(path=="/api/native/draft")throw IOException("reply lost")
                    return reply
                }
            }
            b.drafts.edit(b.drafts.current.put("description_prompt","one"))
            assertTrue(runCatching{b.replicate(lostDraft,server)}.isFailure)
            assertTrue(b.prefs.contains("draftAttempt"))
            b.close()
            a.replicate(client,server)
            assertEquals("one",a.drafts.current.text("description_prompt"))
            a.drafts.edit(a.drafts.current.put("description_negative_prompt","PC revision"))
            a.replicate(client,server)
            b.drafts.edit(b.drafts.current.put("description_prompt","one more"))
            b.replicate(client,server)
            assertNull(b.drafts.conflict)
            assertFalse(b.prefs.contains("draftAttempt"))
            assertFalse(b.drafts.pending)
            assertEquals("PC revision",b.drafts.current.text("description_negative_prompt"))
            a.replicate(client,server)
            assertEquals("one more",a.drafts.current.text("description_prompt"))
            // A failed connection BEFORE acceptance must not overwrite another writer.
            val notSent=object:RemoteLibrary by client{
                override fun json(path:String,obj:JSONObject?,method:String):JSONObject{
                    if(path=="/api/native/draft")throw IOException("offline before sending")
                    return client.json(path,obj,method)
                }
            }
            b.drafts.edit(b.drafts.current.put("description_prompt","never sent"))
            assertTrue(runCatching{b.replicate(notSent,server)}.isFailure)
            a.drafts.edit(a.drafts.current.put("description_prompt","other PC edit"))
            a.replicate(client,server)
            b.drafts.edit(b.drafts.current.put("description_prompt","actual pending draft"))
            b.replicate(client,server)
            assertNotNull(b.drafts.conflict)
            assertEquals("other PC edit",b.drafts.conflict!!.obj("draft").text("description_prompt"))
            b.drafts.choose(false)
            b.replicate(client,server)
            // Resolve one shared field but keep the two independent changes.
            a.drafts.edit(a.drafts.current.put("description_prompt","from desktop").put("description_negative_prompt","keep"))
            b.drafts.edit(b.drafts.current.put("description_prompt","from mobile").put("quality_prompt","tone"))
            a.replicate(client,server)
            b.replicate(client,server)
            val shown=b.drafts.conflict!!
            b.drafts.chooseFields(setOf("description_prompt"),shown)
            b.replicate(client,server)
            a.replicate(client,server)
            assertEquals("tone",a.drafts.current.text("quality_prompt"))
            assertEquals("from mobile",a.drafts.current.text("description_prompt"))
            assertEquals("keep",a.drafts.current.text("description_negative_prompt"))
            // Simulate a restored or replaced cursor with an unacknowledged local change.
            val absent=Entry("style/"+uid(),JSONObject().put("name","gone"),rev="old")
            a.put(absent)
            val local=Entry("style/"+uid(),JSONObject().put("name","keep").put("prompt","red"),op=uid())
            a.put(local)
            a.store("proof","c".repeat(32))
            a.replicate(client,server)
            assertEquals("expired",a.find(absent.key)!!.state)
            assertTrue(a.find(local.key)!!.live)
            assertNotEquals("c".repeat(32),a.setting("proof"))
            assertFalse(a.needsSync(client,server))
            assertEquals(1,JSONObject(a.setting("stats")!!).getInt("lifetime"))
            // Confirm an interrupted write, then submit the additional edit on top of it.
            val first=a.find(local.key)!!
            a.savePreset(first,first.data.copyJson().put("prompt","after 1"))
            assertTrue(runCatching{a.replicate(broken,server)}.isFailure)
            a.close()
            val unsent=a.find(local.key)!!
            assertNotNull(a.inFlight(unsent.key))
            a.savePreset(unsent,unsent.data.copyJson().put("prompt","after 2"))
            a.replicate(client,server)
            assertNull(a.inFlight(unsent.key))
            b.replicate(client,server)
            assertEquals("after 2",b.find(local.key)!!.data.text("prompt"))
            val im=a.find(imageKey)!!
            a.annotate(im,im.tags().toList()+"pending",true)
            assertTrue(runCatching{a.replicate(broken,server)}.isFailure)
            val im2=a.find(imageKey)!!
            a.annotate(im2,im.tags().toList(),false)
            b.replicate(client,server)
            val im3=b.find(imageKey)!!
            b.annotate(im3,im3.tags().toList()+"external",true)
            b.replicate(client,server)
            a.replicate(client,server)
            assertEquals(im.tags()+"external",a.find(imageKey)!!.tags())
            assertFalse(a.find(imageKey)!!.data.optBoolean("favorite"))
            val base=a.find(local.key)!!
            a.savePreset(base,base.data.copyJson().put("prompt","before disconnect"))
            assertTrue(runCatching{a.replicate(broken,server)}.isFailure)
            b.replicate(client,server)
            val theirs=b.find(local.key)!!
            b.savePreset(theirs,theirs.data.copyJson().put("prompt","different phone"))
            b.replicate(client,server)
            val mine=a.find(local.key)!!
            a.savePreset(mine,mine.data.copyJson().put("prompt","keep this"))
            a.replicate(client,server)
            assertTrue(a.find(local.key)!!.conflict.isNotBlank())
            assertEquals("keep this",a.find(local.key)!!.data.text("prompt"))
            assertEquals("different phone",JSONObject(a.find(local.key)!!.remote).obj("data").text("prompt"))
            // The person made a choice, then the PC changed once more. Never overwrite blindly.
            val contested=a.find(local.key)!!
            a.chooseVersion(contested,true)
            assertTrue(a.list().any{it.state=="saved"&&it.data.text("prompt")=="different phone"})
            assertTrue(runCatching{a.chooseVersion(contested,true)}.isFailure)
            val nextB=b.find(local.key)!!
            b.savePreset(nextB,nextB.data.copyJson().put("prompt","even newer"))
            b.replicate(client,server)
            a.replicate(client,server)
            assertTrue(a.find(local.key)!!.conflict.isNotBlank())
            a.chooseVersion(a.find(local.key)!!,false)
            assertEquals("even newer",a.find(local.key)!!.data.text("prompt"))
            val saved=a.list().single{it.state=="saved"&&it.data.text("prompt")=="keep this"}
            a.recover(saved)
            val copy=a.list().single{it.pending&&it.data.text("prompt")=="keep this"}
            assertNotEquals(local.key,copy.key)
            a.replicate(client,server)
            b.replicate(client,server)
            assertEquals("even newer",b.find(local.key)!!.data.text("prompt"))
            assertEquals("keep this",b.find(copy.key)!!.data.text("prompt"))
            a.prefs.edit().putString("server",server).commit()
            val sourceId=a.newAsset(File(root,"assets/app-icon.png").readBytes())
            val dims=imageSize(a.asset(sourceId).readBytes())
            val maskId=a.newAsset(android.graphics.Bitmap.createBitmap(832,1216,
                android.graphics.Bitmap.Config.ARGB_8888).also{it.eraseColor(android.graphics.Color.WHITE)}.png())
            val request=prepareJob(emptyDraft().put("description_prompt","open sky"),a.list(),
                initialEditor().put("mode","inpaint").put("source",sourceId)
                .put("mask",maskId).put("maskSource",sourceId),3)
            val stale=runCatching{desktopSelection(request.copyJson().put("quality_preset_id",uid()),a.list())}
            assertTrue(stale.isFailure)
            val lost=object:RemoteLibrary by client{
                override fun json(path:String,obj:JSONObject?,method:String):JSONObject{
                    val result=client.json(path,obj,method)
                    if(path=="/api/native/jobs")throw IOException("lost job receipt")
                    return result
                }
            }
            val result=runCatching{a.submitDesktop(request,desktopSelection(request,a.list()),lost)}
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message,a.prefs.contains("unconfirmedPcJob"))
            assertTrue(runCatching{a.submitDesktop(request,JSONObject(),client)}.isFailure)
            assertTrue(a.lookupDesktopReceipt(client))
            val job=a.desktopJobs(client).single{it.active}
            assertEquals(job.id,a.prefs.getString("lastPcJob",null))
            assertEquals(3,job.planned)
            val created=client.json("/api/jobs/"+job.id).obj("request")
            assertNotEquals(sourceId,created.text("source_asset_id"))
            val remoteSource=created.text("source_asset_id")
            assertEquals(remoteSource,client.uploadAsset(a.asset(sourceId)))
            assertEquals(1,client.json("/api/uploads").getJSONArray("items").length())
            assertTrue(client.inputThumbnail(remoteSource).isNotEmpty())
            val imported=b.receiveInput(client,remoteSource)
            assertEquals(imported,b.receiveInput(client,remoteSource))
            assertEquals(dims,imageSize(b.asset(imported).readBytes()))
            assertEquals(1,b.recentInputs().size)
            val later=java.time.Instant.now().plusSeconds(8*86400)
            b.prefs.edit().putString("editor",JSONObject().put("source",imported).toString()).commit()
            b.expireInputs(later)
            assertTrue(b.asset(imported).isFile)
            b.prefs.edit().remove("editor").commit()
            b.expireInputs(later)
            assertTrue(b.recentInputs().isEmpty())
            assertTrue(a.asset(sourceId).isFile)
            assertNotEquals(maskId,created.text("mask_asset_id"))
            assertEquals("inpaint",created.text("mode"))
            a.cancelDesktop(job.id,client)
            assertTrue(a.desktopJobs(client).none{it.active})
            assertEquals("cancelled",a.desktopJobs(client).first{it.id==job.id}.status)
            a.prefs.edit().putString("unconfirmedPcJob",uid()).commit()
            assertFalse(a.lookupDesktopReceipt(client))
            a.acknowledgeMissingReceipt(uid())
            assertTrue(a.prefs.contains("unconfirmedPcJob"))
            a.acknowledgeMissingReceipt(a.prefs.getString("unconfirmedPcJob","")!!)
            assertFalse(a.prefs.contains("unconfirmedPcJob"))

            Library(a.ctx,"rejected").use{phone->
                val large=image.copy(key="image/"+uid(),op=uid())
                val declined=image.copy(key="image/"+uid(),op=uid())
                val ok=image.copy(key="image/"+uid(),op=uid())
                for(row in listOf(large,declined,ok))phone.put(row)
                java.io.RandomAccessFile(phone.file(large.id),"rw").use{it.setLength(20L*1024*1024+1)}
                phone.file(declined.id).writeBytes(bytes)
                phone.file(ok.id).writeBytes(bytes)
                var attempts=0
                val limited=object:RemoteLibrary by client{
                    override fun upload(server:String,e:Entry,file:File){
                        attempts++
                        if(e.key==declined.key)throw PeerError(422)
                        client.upload(server,e,file)
                    }
                }
                phone.replicate(limited,server,0)
                assertEquals(2,attempts)
                assertTrue(phone.find(large.key)!!.uploadHold.contains("20MB"))
                assertTrue(phone.find(declined.key)!!.uploadHold.isNotBlank())
                assertNull(phone.inFlight(declined.key))
                assertTrue(phone.find(ok.key)!!.rev.isNotEmpty())
                assertFalse(phone.hasPending())
                phone.close()
                phone.replicate(limited,server,0)
                assertEquals(2,attempts)
                phone.resumeUpload(phone.find(declined.key)!!)
                assertTrue(phone.hasPending())
                phone.replicate(client,server,0)
                assertTrue(phone.find(declined.key)!!.rev.isNotEmpty())
                phone.requestDelete(phone.find(large.key)!!)
                phone.discardLocal(phone.find(large.key)!!)
                assertTrue(phone.file(ok.id).isFile)
                assertFalse(phone.hasPending())
            }
        }finally{
            a.close()
            b.close()
            process.outputStream.close()
            if(!process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS))process.destroyForcibly()
        }
    }
}

