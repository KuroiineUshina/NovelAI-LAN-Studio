package studio.nativeapp

import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
import org.json.JSONArray

class AnlasTest{
    private val draft=emptyDraft().put("model","nai-diffusion-5-full")
    private val edit=initialEditor()
    private val opus=JSONObject().put("active",true).put("tier",3).put("usage_is_negative",false)
    private val p=draft.obj("parameters").put("width",832).put("height",1216).put("steps",28).put("count",1)

    @Test fun onlyReadyAccountsCanStartGeneration(){
        fun action(pc:Boolean=false,unknown:Boolean=false,token:Boolean=true,pending:Boolean=false,account:Boolean=true,
                   amount:Int?=0,vibe:Boolean=false)=generationAction(pc,unknown,token,pending,account,Estimate(amount),vibe)
        assertEquals(GenerationAction.FREE,action())
        assertEquals(GenerationAction.PAID,action(amount=30))
        assertEquals(GenerationAction.EXTRA,action(vibe=true))
        assertEquals(GenerationAction.UNPRICED,action(amount=null))
        assertEquals(GenerationAction.REFRESH,action(account=false))
        assertEquals(GenerationAction.REFRESH,action(account=false,amount=30))
        assertEquals(GenerationAction.CHECKING,action(pending=true))
        assertEquals(GenerationAction.TOKEN,action(token=false))
        assertEquals(GenerationAction.RECEIPT,action(pc=true,unknown=true))
        assertEquals(GenerationAction.FREE,action(pc=true,token=false))
        assertEquals(GenerationAction.FREE,action(unknown=true))
    }
    @Test fun regularV5Settings(){
        assertNull(estimate(draft,edit,null).cost)
        assertNull(estimate(draft,edit,JSONObject()).cost)
        assertNull(estimate(draft,edit,opus.copyJson().put("usage_is_negative",JSONObject.NULL)).cost)
        val normal=estimate(draft,edit,opus)
        assertEquals(0,normal.cost)
        assertEquals("무료",normal.label(1))
        assertEquals(0,normal.total(10))
        assertEquals(30,estimate(draft,edit,opus.copyJson().put("usage_is_negative",true)).cost)
        assertEquals(30,estimate(draft,edit,opus.copyJson().put("tier",2)).cost)
        assertEquals(30,estimate(draft,edit,opus.copyJson().put("active",false)).cost)
        p.put("count",2)
        assertEquals(30,estimate(draft,edit,opus).cost)
        assertEquals(90,estimate(draft,edit,opus).total(3))
    }

    @Test fun thresholdAndExtras(){
        p.put("width",1024).put("height",1024)
        assertEquals(0,estimate(draft,edit,opus).cost)
        p.put("steps",29)
        assertTrue(estimate(draft,edit,opus).cost!!>0)
        p.put("steps",28).put("height",1088)
        assertTrue(estimate(draft,edit,opus).cost!!>0)
        p.put("height",1024)
        edit.put("reference","precise").put("references",JSONArray().put(JSONObject()))
        assertEquals(5,estimate(draft,edit,opus).cost)
        draft.put("model","nai-diffusion-4-5-full")
        edit.put("reference","vibe").put("vibes",JSONArray(List(5){JSONObject()}))
        assertEquals(2,estimate(draft,edit,opus).cost)
        edit.put("reference","none").put("mode","img2img")
        assertTrue(estimate(draft,edit,opus).cost!!>0)
    }

    @Test fun oldAccountIsNotAQuote(){
        opus.put("refreshed",180000L)
        assertNull(opus.freshQuoteAccount(179999L))
        assertNull(opus.freshQuoteAccount(241000L))
        assertEquals(0,estimate(draft,edit,opus.freshQuoteAccount(182000L)).cost)
    }
}
