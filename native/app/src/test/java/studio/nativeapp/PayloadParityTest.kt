package studio.nativeapp

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PayloadParityTest{
    @Test fun compareWithDesktop(){
        val db=Library(ApplicationProvider.getApplicationContext(),uid())
        val api=NovelService(db){_,_,_->error("no network allowed")}
        val sample=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
        sample.eraseColor(Color.RED)
        val source=sample.png()
        sample.eraseColor(Color.TRANSPARENT)
        sample.setPixel(11,12,Color.WHITE)
        sample.setPixel(59,17,Color.WHITE)
        val mask=sample.png()
        sample.recycle()
        val people=listOf(
            Entry("person/"+uid(),JSONObject().put("name","A").put("subject_type","girl")
                .put("prompt","red hair").put("negative_prompt","braid").put("tag_name","red")),
            Entry("person/"+uid(),JSONObject().put("name","B").put("subject_type","boy")
                .put("prompt","blue eyes").put("tag_name","blue").put("negative_prompt",""))
        )
        val cases=JSONArray()
        for(model in models.keys)for(mode in listOf("txt2img","img2img","inpaint"))for(withPeople in listOf(true,false)){
            val d=emptyDraft().put("model",model).put("quality_prompt","watercolor, ").put("quality_negative_prompt","faded,")
                .put("description_prompt","two hikers at dawn").put("description_negative_prompt","fog")
            if(withPeople)d.selectPeople(people.map{it.id})
            d.obj("parameters").put("width",64).put("height",64).put("seed",if(withPeople)0L else 4294967295L)
                .put("count",if(withPeople)2 else 1).put("quality",!withPeople).put("guidance_rescale",.15)
            val editor=initialEditor().put("mode",mode).put("source","input").put("mask","area").put("maskSource","input")
            val job=prepareJob(d,people,editor,1)
            val actual=api.payload(job,source,mask).second
            cases.put(JSONObject().put("job",job).put("actual",actual).put("source",source.b64()).put("mask",mask.b64()))
        }
        db.close()
        val process=ProcessBuilder("python","-X","utf8","-m","backend.tests.fixture_payloads")
            .directory(File(System.getProperty("studio.pcPath")!!)).redirectErrorStream(true).start()
        try{
            process.outputStream.bufferedWriter().use{it.write(cases.toString())}
            val report=process.inputStream.bufferedReader().use{it.readText().trim()}
            assertEquals(report,0,process.waitFor())
            assertEquals("24",report)
        }finally{if(process.isAlive)process.destroyForcibly()}
    }
}

