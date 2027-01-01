package studio.nativeapp

import android.content.*
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

class TestAlbumProvider:ContentProvider(){
    var last=ContentValues()
    var pending=false
    var failPublish=false
    var removed=0
    var next=0
    val files=mutableMapOf<Uri,File>()
    override fun onCreate()=true
    override fun insert(uri:Uri,values:ContentValues?):Uri{
        check(uri==MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
        last=ContentValues(requireNotNull(values))
        check(last.getAsInteger(MediaStore.MediaColumns.IS_PENDING)==1)
        pending=true
        val target=ContentUris.withAppendedId(uri,(++next).toLong())
        files[target]=File(requireNotNull(context).cacheDir,"album-"+uid())
        return target
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        check(pending && mode.startsWith("w"))
        return ParcelFileDescriptor.open(files.getValue(uri),ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
    }
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int{
        check(pending && files.getValue(uri).length()>0 && values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING)==0)
        if(failPublish)return 0
        pending=false
        return 1
    }
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int{
        check(pending)
        files.remove(uri)?.delete()
        removed++
        pending=false
        return 1
    }
    override fun getType(uri:Uri):String?=null
    override fun query(uri:Uri, projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoSaveTest{
    private fun library()=Library(ApplicationProvider.getApplicationContext(),"album-"+uid())
    private fun sample():ByteArray{
        val bitmap=Bitmap.createBitmap(64,80,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        val raw=bitmap.png()
        bitmap.recycle()
        fun size(n:Int)=java.nio.ByteBuffer.allocate(4).putInt(n).array()
        val data="tEXtComment\u0000{\"prompt\":\"blue ocean\",\"seed\":18}".toByteArray()
        val crc=java.util.zip.CRC32().apply{update(data)}.value.toInt()
        return raw.copyOfRange(0,33)+size(data.size-4)+data+size(crc)+raw.copyOfRange(33,raw.size)
    }
    @Test fun photosArePublishedOnlyAfterWritingOriginalAndClean(){
        val media=Robolectric.setupContentProvider(TestAlbumProvider::class.java,"media")
        library().use{db->
            val e=Entry("image/"+uid(),JSONObject().put("mime","image/png"))
            val original=sample()
            db.file(e.id).atomicWrite(original)
            db.put(e)
            val full=db.saveToAlbum(e,false)
            assertFalse(media.pending)
            assertEquals("Pictures/LAN Studio/",media.last.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
            assertEquals("image/png",media.last.getAsString(MediaStore.MediaColumns.MIME_TYPE))
            assertArrayEquals(original,media.files.getValue(full).readBytes())
            assertTrue(pngText(original).has("Comment"))
            val clean=db.saveToAlbum(e,true)
            assertFalse(media.pending)
            assertTrue(media.last.getAsString(MediaStore.MediaColumns.DISPLAY_NAME).endsWith("_clean.png"))
            val out=media.files.getValue(clean).readBytes()
            assertEquals(0,pngText(out).length())
            assertEquals(64 to 80,imageSize(out))
            assertArrayEquals(original,db.file(e.id).readBytes())
            assertEquals(2,media.files.size)
            val document=File(db.ctx.cacheDir,uid()+".png")
            db.writeImage(Uri.fromFile(document),e,true)
            assertArrayEquals(out,document.readBytes())
            db.writeImage(Uri.fromFile(document),e,false)
            assertArrayEquals(original,document.readBytes())
        }
    }
    @Test fun pendingFailureDoesNotTouchOriginalOrPublishedFile(){
        val media=Robolectric.setupContentProvider(TestAlbumProvider::class.java,"media")
        library().use{db->
            val e=Entry("image/"+uid(),JSONObject().put("mime","image/png"))
            val original=sample()
            db.file(e.id).atomicWrite(original)
            val first=db.saveToAlbum(e,false)
            media.failPublish=true
            assertTrue(runCatching{db.saveToAlbum(e,true)}.isFailure)
            assertEquals(1,media.removed)
            assertEquals(setOf(first),media.files.keys)
            assertArrayEquals(original,media.files.getValue(first).readBytes())
            assertArrayEquals(original,db.file(e.id).readBytes())
        }
    }
    @Test fun previewsNeverBecomeExportsAndOtherFormatsKeepTheirSuffix(){
        val media=Robolectric.setupContentProvider(TestAlbumProvider::class.java,"media")
        library().use{db->
            for(type in listOf("image/jpeg","image/webp")){
                val e=Entry("image/"+uid(),JSONObject().put("mime",type),rev="rev")
                db.previewFile(e.id).atomicWrite(sample())
                assertTrue(runCatching{db.saveToAlbum(e,false)}.isFailure)
                assertTrue(media.files.isEmpty())
                assertEquals(type,e.exportType(false))
                assertEquals("image/png",e.exportType(true))
                assertTrue(e.exportName(false).endsWith(if(type=="image/jpeg")".jpg" else ".webp"))
                assertTrue(e.exportName(true).endsWith(".png"))
            }
        }
    }
}
