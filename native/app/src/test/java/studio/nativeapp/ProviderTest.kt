package studio.nativeapp
import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
import org.json.JSONArray

class ProviderTest {
    @Test fun providerFormats(){
        val answer=JSONObject().put("positive","rain").put("negative","blur").toString()
        for(p in Provider.entries){
            val body=p.request(if(p==Provider.OpenRouter)"vendor/model-1" else "model-1","비 오는 거리")
            assertTrue(body.toString().contains("비 오는 거리"))
            val text=JSONArray().put(JSONObject().put("text",answer))
            val row=JSONObject()
            when(p){
                Provider.Gemini->row.put("candidates",JSONArray().put(JSONObject().put("content",JSONObject().put("parts",text))))
                Provider.Claude->row.put("content",text)
                else->row.put("choices",JSONArray().put(JSONObject().put("message",JSONObject().put("content",answer))))
            }
            assertEquals("rain" to "blur",p.decode(row))
            assertTrue(runCatching{p.decode(JSONObject())}.isFailure)
        }
    }
    @Test fun readOnlyFinalTextInMultipleBlocks(){
        val answer=JSONObject().put("positive","sun").put("negative","rain").toString()
        val text=JSONArray().put(JSONObject().put("type","thinking").put("text","{}"))
            .put(JSONObject().put("thought",true).put("text","{}"))
            .put(JSONObject().put("text",answer.take(5))).put(JSONObject().put("text",answer.drop(5)))
        val message=JSONObject().put("content",text)
        val gemini=JSONObject().put("candidates",JSONArray().put(JSONObject().put("content",JSONObject().put("parts",text))))
        val openAi=JSONObject().put("choices",JSONArray().put(JSONObject().put("message",message)))
        assertEquals("sun" to "rain",Provider.Claude.decode(message))
        assertEquals("sun" to "rain",Provider.Gemini.decode(gemini))
        assertEquals("sun" to "rain",Provider.GPT.decode(openAi))
        assertTrue(runCatching{Provider.GPT.request("model","x".repeat(4001))}.isFailure)
    }
    @Test fun rejectInvalidInput(){
        assertTrue(runCatching{Provider.Gemini.request("x/y","x")}.isFailure)
        assertTrue(runCatching{Provider.Claude.request("abc"," ")}.isFailure)
    }
}
