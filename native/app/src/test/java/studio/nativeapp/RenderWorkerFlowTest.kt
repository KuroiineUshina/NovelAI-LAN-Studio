package studio.nativeapp

import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList

class LocalWorkerApp:StudioApplication(){
    val calls=CopyOnWriteArrayList<String>()
    val example="example-worker-credential"
    override fun openLibrary():Library{
        val key=javax.crypto.spec.SecretKeySpec(ByteArray(32){11},"AES")
        return Library(this,primaryScope(this),Vault(this){key}){value->
            check(value==example)
            NovelTransport{path,body,_->
                calls.add(path)
                if(path=="/user/subscription"){
                    check(body==null)
                    JSONObject().put("active",true).put("tier",3).put("trainingStepsLeft",150)
                        .put("usage",JSONObject().put("percent",70).put("isNegative",false)).toString().toByteArray()
                }else{
                    check(path=="/ai/generate-image" && body!=null)
                    check(body.getString("model")=="nai-diffusion-5-full")
                    val image=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
                    image.eraseColor(Color.BLUE)
                    JSONObject().put("images",JSONArray().put(JSONObject().put("image",image.png().b64())
                        .put("seed",321))).toString().toByteArray()
                }
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=LocalWorkerApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderWorkerFlowTest{
    @Test fun scheduledWorkerReadsSameTokenAndSavesOneResult(){
        val app=ApplicationProvider.getApplicationContext<LocalWorkerApp>()
        val looper=shadowOf(Looper.getMainLooper())
        app.openLibrary().use{lib->
            lib.vault.put("NAI",app.example)
            try{
                val draft=emptyDraft().put("description_prompt","watercolor flowers")
                val request=prepareJob(draft,emptyList(),initialEditor(),1)
                val executor=java.util.concurrent.Executors.newSingleThreadExecutor()
                try{
                    val scheduled=executor.submit{lib.schedule(request,true)}
                    val deadline=System.currentTimeMillis()+12000L
                    while(!scheduled.isDone && System.currentTimeMillis()<deadline){looper.idle();Thread.sleep(15)}
                    scheduled.get(3,TimeUnit.SECONDS)
                    val job=lib.jobs().single()
                    val wm=WorkManager.getInstance(app)
                    val id=java.util.UUID.fromString(job.id)
                    while(lib.jobs(job.id).single().active && System.currentTimeMillis()<deadline){
                        looper.idle()
                        Thread.sleep(25)
                    }
                    val end=lib.jobs(job.id).single()
                    val info=wm.getWorkInfoById(id).get(2,TimeUnit.SECONDS)
                    assertEquals("WorkManager "+info?.state+" "+end.detail,"done",end.status)
                    assertEquals(1,end.completed)
                    assertEquals(1,end.images)
                    assertEquals(listOf("/user/subscription","/ai/generate-image"),app.calls.toList())
                    val file=lib.list().single{it.kind=="image"}
                    assertTrue(lib.file(file.id).isFile)
                    assertTrue(file.pending)
                    assertFalse(file.data.toString().contains(app.example))
                    assertEquals(321,file.data.getInt("seed"))
                }finally{executor.shutdownNow()}
            }finally{lib.vault.put("NAI","")}
        }
    }
}