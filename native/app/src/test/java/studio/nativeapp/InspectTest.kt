package studio.nativeapp

import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InspectTest{
    private fun bitmap()=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.BLUE)}
    private fun pack(data:ByteArray,gzip:Boolean):ByteArray{
        val out=ByteArrayOutputStream()
        (if(gzip)GZIPOutputStream(out) else DeflaterOutputStream(out)).use{it.write(data)}
        return out.toByteArray()
    }
    private fun int(v:Int)=ByteArrayOutputStream().also{out->DataOutputStream(out).writeInt(v)}.toByteArray()
    private fun chunk(k:String,v:ByteArray):ByteArray{
        val content=k.toByteArray()+v
        val crc=CRC32().apply{update(content)}.value.toInt()
        return int(v.size)+content+int(crc)
    }
    @Test fun multiplePngFormats(){
        val raw=bitmap().png()
        val v="""{"prompt":"달빛","scale":4.0,"uc":"blur","seed":4294967295,"steps":28}"""
        val meta=chunk("tEXt","Source\u0000NovelAI V5 Full".toByteArray())+
            chunk("zTXt","Comment\u0000\u0000".toByteArray()+pack(v.toByteArray(),false))+
            chunk("iTXt","Custom\u0000\u0001\u0000\u0000\u0000".toByteArray()+pack("비".toByteArray(),false))
        val data=raw.copyOfRange(0,33)+meta+raw.copyOfRange(33,raw.size)
        assertEquals("비",pngText(data).getString("Custom"))
        val info=inspectImage(data)
        assertEquals("달빛",info.metadata!!.text("prompt"))
        assertEquals(4294967295L,infoDraft(info.metadata).obj("parameters").getLong("seed"))
        val stripped=cleanPng(data)
        assertEquals(0,pngText(stripped).length())
        assertNull(inspectImage(stripped).metadata)
        assertEquals("달빛",inspectImage(data).metadata!!.text("prompt"))
    }
    @Test fun compressedStealthReadAndClear(){
        val bmp=bitmap()
        val data=pack(JSONObject().put("Comment","""{"prompt":"sea"}""").toString().toByteArray(),true)
        val blob="stealth_pngcomp".toByteArray()+int(data.size*8)+data
        repeat(blob.size*8){i->
            val bit=(blob[i/8].toInt() shr (7-i%8)) and 1
            bmp.setPixel(i/128,i%128,Color.argb(254+bit,0,0,255))
        }
        val raw=bmp.png()
        assertEquals("sea",inspectImage(raw).metadata!!.text("prompt"))
        assertNull(inspectImage(cleanPng(raw)).metadata)
        assertNull(hiddenMetadata(decoded(referenceImage(raw,true))))
    }
    @Test fun webUiAndInvalidLimits(){
        val meta=parseWebUI("night\nNegative prompt: clouds\nSteps: 24, Seed: 12, CFG scale: 5.5, Size: 768x1024, Model: abc")
        assertEquals("clouds",meta.text("negative_prompt"))
        assertEquals(768,infoDraft(meta).obj("parameters").getInt("width"))
        assertEquals(5.5,infoDraft(meta).obj("parameters").getDouble("guidance"),.001)
        meta.obj("parameters").put("steps",2000).put("guidance",-17)
        assertEquals(28,infoDraft(meta).obj("parameters").getInt("steps"))
        assertTrue(runCatching{inspectImage(byteArrayOf(0x01))}.isFailure)
    }
}
