package studio.nativeapp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TagsTest {
    private val item=Entry("image/"+uid(), JSONObject().put("tags",JSONArray(listOf("beach","snow"))),"v1")
    @Test fun keepOriginalBaseThroughOfflineEdits(){
        val first=galleryEdit(item,listOf("snow","blue"),false)
        val second=galleryEdit(first,listOf("snow","pink"),true)
        val patch=tagChange(second,"pc")!!
        assertEquals(setOf("pink"),patch.getJSONArray("add").strings())
        assertEquals(setOf("beach"),patch.getJSONArray("remove").strings())
        assertTrue(second.data.getBoolean("favoriteEdited"))
        assertEquals(setOf("beach","snow"),item.tags())
    }
    @Test fun keyboardEditKeepsConcurrentAdditionsAndRemovals(){
        val draft=TagDraft(setOf("night","blue","sky"),"blue, SKY, stars,Stars")
        assertEquals(setOf("blue","stars","ink"),draft.merged(setOf("blue","night","ink")).toSet())
    }
    @Test fun caseAndSpace(){
        val cleaned=tagNames(" BeAch , SNOW,  snow, ")
        assertEquals(listOf("BeAch","SNOW"),cleaned)
        assertNull(tagChange(galleryEdit(item,cleaned,true),"pc"))
    }
    @Test fun tagOnlyDoesNotOverrideFavorite(){
        val modified=galleryEdit(item,listOf("pink"),false)
        assertFalse(modified.data.optBoolean("favoriteEdited"))
        assertEquals(modified.op,tagChange(modified,"pc")!!.getString("op"))
    }
}
