package studio.nativeapp

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoreTest {
    @Test fun localPersistence() {
        val db=Library(ApplicationProvider.getApplicationContext())
        val e=Entry("style/"+uid(),JSONObject().put("name","Rain"),op=uid())
        db.put(e)
        db.close()
        assertEquals(e.op, db.list().first().op)
        db.close()
    }
}