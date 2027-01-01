package studio.nativeapp
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class MergeTest {
    val local=Entry("style/a",JSONObject().put("prompt","phone"),"old","op")
    val row=JSONObject().put("data",JSONObject().put("prompt","pc")).put("rev","new")
    @Test fun conflictPreservesBoth(){
        val both=mergeEntry(local.key,local,row,"changed",emptySet(),emptySet())!!
        assertEquals("phone",both.data.getString("prompt"))
        assertEquals("pc",JSONObject(both.remote).getJSONObject("data").getString("prompt"))
    }
    @Test fun onlyAckClearsDirty(){
        assertEquals(local,mergeEntry(local.key,local,row,"",setOf("other"),emptySet()))
        val accepted=mergeEntry(local.key,local,row,"",setOf("op"),emptySet())!!
        assertEquals("",accepted.op)
        assertEquals("new",accepted.rev)
    }
    @Test fun pcRemovalIsRecoverable(){
        val entry=mergeEntry(local.key,local.copy(op=""),null,"",emptySet(),emptySet())!!
        assertTrue(entry.conflict.isNotBlank())
        assertEquals("phone",entry.data.getString("prompt"))
    }
}