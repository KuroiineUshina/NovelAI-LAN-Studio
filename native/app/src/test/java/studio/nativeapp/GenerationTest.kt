package studio.nativeapp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GenerationTest {
    @Test fun billingAndModelLimits(){
        val d=emptyDraft().put("description_prompt","sun")
        val edit=initialEditor()
        val opus=JSONObject().put("active",true).put("tier",3).put("usage_is_negative",false)
        assertEquals(0,estimate(d,edit,opus).cost)
        opus.put("usage_is_negative",true)
        assertTrue(estimate(d,edit,opus).cost!!>0)
        edit.put("mode","director").put("sourceW",512).put("sourceH",768)
        assertEquals(0,estimate(d,edit,opus).cost)
        edit.obj("director").put("tool","bg-removal")
        assertTrue(estimate(d,edit,opus).cost!!>0)
        assertTrue(runCatching{prepareJob(d,emptyList(),edit,1)}.isFailure)
        assertEquals(1024 to 1024,referenceSize(200,200,true))
        assertEquals(1024 to 1536,referenceSize(512,768,false))
        assertEquals(1472 to 1472,referenceSize(512,512,false))
        assertEquals(1536 to 1024,referenceSize(768,512,false))
    }
    @Test fun selectionSnapshot(){
        val people=(1..7).map{Entry("person/"+uid(),JSONObject().put("prompt","person, ").put("name","c"+it))}
        val d=emptyDraft().put("description_prompt","scene")
        d.selectPeople(people.map{it.id}.reversed())
        val outfit=Entry("outfit/"+uid(),JSONObject().put("preset_id",people.last().id).put("prompt","coat"))
        d.obj("character_outfit_ids").put(people.last().id,outfit.id)
        val req=prepareJob(d,people+outfit,initialEditor(),100)
        assertEquals("person, coat",req.array("characters").getJSONObject(0).getString("prompt"))
        d.put("model","nai-diffusion-4-5-full")
        assertTrue(runCatching{prepareJob(d,people,initialEditor(),1)}.isFailure)
        d.selectPeople(emptyList())
        assertEquals(0,d.obj("character_outfit_ids").length())
        assertTrue(runCatching{prepareJob(d,people,initialEditor(),101)}.isFailure)
    }
}

