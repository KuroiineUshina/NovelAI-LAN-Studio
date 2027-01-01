package studio.nativeapp

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderTest {
    private val db by lazy{Library(ApplicationProvider.getApplicationContext())}
    @org.junit.After fun close(){db.close()}
    private fun bitmap(color:Int)=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply{eraseColor(color)}
    private fun image(color:Int)=bitmap(color).png()
    private fun request():JSONObject {
        val d=emptyDraft().put("description_prompt","ocean").put("quality_prompt","ink")
            .put("nsfw_prompt","extra").put("nsfw_enabled",true)
        d.obj("parameters").put("width",64).put("height",64)
        return prepareJob(d,emptyList(),initialEditor(),1)
    }
    @Test fun binaryDirectorResultsSkipMetadataAndKeepPcOrder(){
        val first=image(Color.RED)
        val second=image(Color.GREEN)
        fun response(vararg files:Pair<String,ByteArray>):ByteArray{
            val memory=java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(memory).use{out->
                for((name,bytes) in files){
                    out.putNextEntry(java.util.zip.ZipEntry(name))
                    out.write(bytes)
                    out.closeEntry()
                }
            }
            return memory.toByteArray()
        }
        val rows=decodeOutput(response("dir/" to byteArrayOf(),"result-2.png" to second,
            "description.json" to "{}".toByteArray(),"result-1" to first))
        assertEquals(2,rows.size)
        assertArrayEquals(first,rows.first().data)
        assertArrayEquals(second,rows.last().data)
        assertTrue(runCatching{decodeOutput(response("no-image" to byteArrayOf(7)))}.isFailure)
        assertTrue(runCatching{decodeOutput(response(*Array(17){it.toString() to first}))}.isFailure)
    }
    @Test fun maskingAndSourcePreservation(){
        val mask=bitmap(Color.TRANSPARENT).apply{setPixel(11,12,Color.WHITE)}.png()
        val snapped=decoded(snapMask(mask,64,64))
        assertEquals(Color.WHITE,snapped.getPixel(8,8))
        assertEquals(Color.WHITE,snapped.getPixel(15,15))
        assertEquals(0,snapped.getPixel(16,15))
        assertEquals(0,snapped.getPixel(7,12))
        val original=image(Color.RED)
        val generated=image(Color.BLUE)
        val output=decoded(pasteUnmasked(original,generated,mask))
        assertEquals(Color.BLUE,output.getPixel(10,10))
        assertEquals(Color.RED,output.getPixel(40,40))
        // Pillow MaxFilter(9) and GaussianBlur(4), red original and blue generated.
        val expected=listOf(195,177,156,133,111,88,67,49,33,22,13,7,3,1,0)
        for((i,v) in expected.withIndex()){
            val pixel=output.getPixel(16+i,12)
            assertTrue(kotlin.math.abs(Color.blue(pixel)-v)<=1)
            assertEquals(255,Color.red(pixel)+Color.blue(pixel))
        }
        assertTrue(runCatching{snapMask(image(Color.TRANSPARENT),64,64)}.isFailure)
    }
    @Test fun payloadModes(){
        val svc=NovelService(db,NovelTransport{_,_,_->error("unexpected call")})
        val req=request()
        val src=image(Color.RED)
        val normal=svc.payload(req,null,null)
        assertEquals("ink, nsfw, uncensored, ocean, extra",normal.second.getString("input"))
        val img=svc.payload(req.put("mode","img2img"),src,null)
        assertEquals("img2img",img.second.getString("action"))
        assertEquals(src.b64(),img.second.obj("parameters").text("image"))
        val paint=svc.payload(req.put("mode","inpaint"),src,image(Color.WHITE)).second
        assertEquals("infill",paint.text("action"))
        assertTrue(paint.text("model").endsWith("-inpainting"))
        assertTrue(paint.obj("parameters").obj("img2img").getBoolean("color_correct"))
        assertEquals("/ai/upscale",svc.payload(req.put("mode","upscale"),src,null).first)
        for(tool in directorTools.keys){
            val d=JSONObject().put("tool",tool).put("level",4).put("emotion","happy").put("prompt","blue")
            val pair=svc.payload(req.put("mode","director").put("director",d),src,null)
            assertEquals("/ai/augment-image",pair.first)
            assertEquals(tool,pair.second.text("req_type"))
            if(tool=="emotion")assertEquals("happy;;blue",pair.second.text("prompt"))
        }
    }
    @Test fun referencesAndCaching(){
        val src=image(Color.RED)
        val ref=JSONObject().put("asset_id",db.newAsset(src)).put("kind","character").put("strength",0.3).put("fidelity",0.8)
        var calls=0
        val svc=NovelService(db,NovelTransport{path,_,_->
            assertEquals("/ai/encode-vibe",path);calls++;byteArrayOf(1,2,3)
        })
        val req=request().put("character_references",JSONArray().put(ref))
        val v5=svc.payload(req,null,null).second.obj("parameters")
        assertEquals(0.0,v5.array("director_reference_secondary_strength_values").getDouble(0),0.001)
        req.put("model","nai-diffusion-4-5-full")
        val v4=svc.payload(req,null,null).second.obj("parameters")
        assertEquals(0.2,v4.array("director_reference_secondary_strength_values").getDouble(0),0.001)
        req.remove("character_references")
        req.put("vibe_references",JSONArray().put(ref))
        repeat(2){svc.payload(req,null,null)}
        assertEquals(1,calls)
        ref.put("information_extracted",0.3)
        svc.payload(req,null,null)
        assertEquals(2,calls)
    }
    @Test fun generationOnceAndRecovery(){
        val request=request().put("repeat_count",3)
        val result=image(Color.GREEN)
        var count=0
        val network=NovelTransport{path,body,_->
            assertEquals("/ai/generate-image",path)
            assertTrue(body!!.obj("parameters").has("seed"))
            count++
            JSONObject().put("images",JSONArray().put(JSONObject().put("image",result.b64()).put("seed",7))).toString().toByteArray()
        }
        val service=NovelService(db,network)
        val id=db.reserve(request)
        db.runJob(id,service)
        db.runJob(id,service)
        assertEquals(3,count)
        assertEquals(3,db.list().size)
        assertEquals(3,db.jobs(id).single().completed)
        assertTrue(db.list().all{it.data.getLong("seed")==7L})
        val cancelled=db.reserve(request)
        db.stopJob(cancelled)
        db.runJob(cancelled,service)
        assertEquals(3,count)
        val lost=db.reserve(request)
        db.runJob(lost,NovelService(db,NovelTransport{_,_,_->count++;throw IOException("lost")}))
        db.close()
        db.runJob(lost,service)
        assertEquals("uncertain",db.jobs(lost).single().status)
        assertEquals(4,count)
    }
    @Test fun freeJobsCheckEachRoundWithoutSubmittingWhenQuotaRunsOut(){
        val ctx=androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vault=Vault(ctx){javax.crypto.spec.SecretKeySpec(ByteArray(32){7},"AES")}
        vault.put("NAI","sample-token-only")
        val calls=mutableListOf<String>()
        val png=image(Color.BLUE)
        var reads=0
        val transport=NovelTransport{path,body,_->
            calls.add(path)
            when(path){
                "/user/subscription"->{
                    assertNull(body)
                    JSONObject().put("active",true).put("tier",3).put("usage",JSONObject()
                        .put("isNegative",++reads>1)).toString().toByteArray()
                }
                "/ai/generate-image"->{
                    assertNotNull(body)
                    png
                }
                else->error(path)
            }
        }
        Library(ctx,"test-free-",vault){transport}.use{local->
            val req=request().put("repeat_count",3)
            req.obj("parameters").put("width",832).put("height",1216).put("steps",28)
            val id=local.reserve(req)
            local.runJob(id,NovelService(local,transport),freeOnly=true)
            assertEquals(listOf("/user/subscription","/ai/generate-image","/user/subscription"),calls)
            val job=local.jobs(id).single()
            assertEquals(1,job.completed)
            assertEquals(1,job.images)
            assertEquals("cancelled",job.status)
            assertTrue(job.detail.contains("전송하지 않았어요"))
            assertEquals(1,local.list().size)
            assertFalse(local.list().toString().contains("sample-token-only"))
        }
    }

    @Test fun freeJobsStopBeforePostingIfBalanceIsUnavailable(){
        val ctx=androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vault=Vault(ctx){javax.crypto.spec.SecretKeySpec(ByteArray(32){4},"AES")}
        vault.put("NAI","sample-offline")
        var attempts=0
        val transport=NovelTransport{path,_,_->
            attempts++
            assertEquals("/user/subscription",path)
            throw java.net.UnknownHostException()
        }
        Library(ctx,"check-failure-",vault){transport}.use{local->
            val id=local.reserve(request())
            local.runJob(id,NovelService(local,transport),freeOnly=true)
            val job=local.jobs(id).single()
            assertEquals(0,job.completed)
            assertEquals(1,attempts)
            assertEquals("failed",job.status)
            assertTrue(job.detail.contains("DNS"))
        }
    }

    @Test fun stopAtNextRequest(){
        val req=request().put("repeat_count",5)
        val id=db.reserve(req)
        db.runJob(id,NovelService(db,NovelTransport{_,_,_->db.stopJob(id);image(Color.BLUE)}))
        val j=db.jobs(id).single()
        assertEquals(1,j.images)
        assertEquals("cancelled",j.status)
    }
}

