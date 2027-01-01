package studio.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class GalleryTest{
    private val a=Entry("person/"+uid(),JSONObject().put("name","A").put("tag_name","A"))
    private val b=Entry("person/"+uid(),JSONObject().put("name","B").put("tag_name","B"))
    private val outfit=Entry("outfit/"+uid(),JSONObject().put("name","coat").put("preset_id",a.id))
    private val image=Entry("image/"+uid(),JSONObject()
        .put("prompt","nsfw, uncensored, sky").put("negative","blur").put("seed",168L)
        .put("model","nai-diffusion-4-5-curated-inpainting").put("quality_prompt","ink")
        .put("quality_negative_prompt","grain")
        .put("settings",JSONObject().put("steps",31).put("guidance",3.2).put("noise_schedule","exponential")
            .put("nsfw_prompt","additional").put("quality",false))
        .put("tags",JSONArray(listOf("A","Blue","Sea","B"))).put("favorite",true)
        .put("characters",JSONArray().put(JSONObject().put("preset_id",b.id))
            .put(JSONObject().put("preset_id",a.id).put("outfit",JSONObject().put("id",outfit.id)))))
    @Test fun importOnlySelected(){
        val original=emptyDraft().put("description_prompt","before").put("quality_negative_prompt","original")
        val result=reuseImage(original,image,listOf(a,b,outfit),setOf("seed","description_prompt"))
        assertEquals("nsfw, uncensored, sky",result.text("description_prompt"))
        assertEquals("original",result.text("quality_negative_prompt"))
        assertTrue(result.isV5())
        assertEquals(168L,result.obj("parameters").getLong("seed"))
        assertTrue(original.obj("parameters").isNull("seed"))
        val all=reuseImage(original,image,listOf(a,b,outfit),reuseLabels.keys)
        assertEquals("sky",all.text("description_prompt"))
        assertEquals("additional",all.text("nsfw_prompt"))
        assertEquals("grain",all.text("quality_negative_prompt"))
        assertEquals("blur",all.text("description_negative_prompt"))
        assertEquals("nai-diffusion-4-5-curated",all.text("model"))
        assertTrue(all.getBoolean("nsfw_enabled"))
        assertEquals("exponential",all.obj("parameters").text("noise_schedule"))
        assertEquals(listOf(b.id,a.id),all.people())
        assertEquals(outfit.id,all.obj("character_outfit_ids").text(a.id))
        assertTrue(reuseImage(original,image,listOf(a,b),reuseLabels.keys).obj("character_outfit_ids").length()==0)
    }
    @Test fun filtersAndGrace(){
        assertTrue(image.matches("즐겨찾기","일반","168",setOf("blue","sea")))
        assertFalse(image.matches("임시","모두","",setOf("sea")))
        assertFalse(image.matches("전체","모두","",setOf("blue","red")))
        val fresh=galleryEdit(image,listOf("test"),false)
        assertTrue(Instant.parse(fresh.data.text("expires")).isAfter(Instant.now().plusSeconds(604780)))
        assertTrue(galleryEdit(fresh,listOf("a"),true).data.isNull("expires"))
    }
    @Test fun onlySelectedDiscordData(){
        val id="123456789012345678"
        val fake="a".repeat(48)
        val target="https://discord.com/api/webhooks/"+id+"/"+fake
        assertEquals(target,hookUrl(target))
        for(url in listOf(target+"?x=1",target.replace("discord.com","other.invalid"),target.replace("https:","http:"))){
            assertTrue(runCatching{hookUrl(url)}.isFailure)
        }
        val small=String(discordBody(image,byteArrayOf(1,2,3),false,false,"test"))
        assertFalse(small.contains("#Blue"))
        assertFalse(small.contains("metadata.json"))
        assertTrue(small.contains("allowed_mentions"))
        image.data.put("request",JSONObject().put("unrelated","private field"))
        val full=String(discordBody(image,byteArrayOf(1,2,3),true,true,"test"))
        assertTrue(full.contains("#Blue"))
        assertTrue(full.contains("metadata.json"))
        assertFalse(full.contains("private field"))
    }
}
