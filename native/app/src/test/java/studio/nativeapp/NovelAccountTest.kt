package studio.nativeapp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import javax.crypto.spec.SecretKeySpec
import java.net.UnknownHostException
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class NovelAccountTest{
    private val ctx:Context=ApplicationProvider.getApplicationContext()
    private val local=uid()+"-"
    private val key=SecretKeySpec(ByteArray(32){(it+1).toByte()},"AES")
    private val apiKey="sample-Novel-credential"
    private val calls=mutableListOf<String>()
    private var expected=apiKey
    private var failure:Exception?=null
    private val db=Library(ctx,local,Vault(ctx){key}){raw->
        assertEquals(expected,raw)
        NovelTransport{path,body,binary->
            calls.add(path)
            assertNull(body)
            assertFalse(binary)
            assertEquals("/user/subscription",path)
            failure?.let{throw it}
            JSONObject().put("active",true).put("tier",3).put("trainingStepsLeft",JSONObject()
                .put("fixedTrainingStepsLeft",125).put("purchasedTrainingSteps",25))
                .put("usage",JSONObject().put("percent",80).put("isNegative",false)).toString().toByteArray()
        }
    }
    @After fun close(){db.close()}

    private suspend fun await(c:NovelAccount){
        withTimeout(5000L){while(c.busy)delay(10)}
    }

    @Test fun saveRereadRestartAndAccountCheck()=runBlocking{
        val c=NovelAccount(db,this)
        var committed=false
        c.save("  Authorization: Bearer \""+apiKey+"\"  "){committed=true}
        await(c)
        assertTrue(c.notice,committed)
        assertEquals(TokenState.VERIFIED,c.status.state)
        assertEquals(150,c.status.balance!!.getInt("remaining_anlas"))
        assertEquals(0,estimate(emptyDraft(),initialEditor(),c.status.balance).cost)
        assertEquals(listOf("/user/subscription"),calls)
        val encoded=ctx.getSharedPreferences("vault",0).getString("NAI","")!!
        assertNotEquals("",encoded)
        assertFalse(encoded.contains(apiKey))
        assertFalse(db.prefs.all.toString().contains(apiKey))
        Library(ctx,local,Vault(ctx){key}).use{restored->
            assertEquals(apiKey,restored.phoneToken())
            assertEquals(TokenState.VERIFIED,restored.savedStatus().state)
            assertFalse(restored.hasPending())
        }
        c.remove()
        await(c)
        assertFalse(db.vault.contains("NAI"))
        assertNull(c.status.balance)
        assertNull(db.prefs.getString("account",null))
    }

    @Test fun failedReplacementKeepsWorkingToken()=runBlocking{
        val account=NovelAccount(db,this)
        account.save(apiKey){}
        await(account)
        expected="wrong-but-a-valid-shape"
        failure=ServiceError(401,"hidden "+expected)
        var replaced=false
        account.save(expected){replaced=true}
        await(account)
        assertFalse(replaced)
        assertTrue(account.notice.contains("401"))
        assertFalse(account.notice.contains(expected))
        assertEquals(apiKey,db.phoneToken())
        assertTrue(account.status.usable)
        assertEquals(150,account.status.balance!!.optInt("remaining_anlas"))
        expected=apiKey
        account.refresh()
        await(account)
        assertEquals(TokenState.REJECTED,account.status.state)
        assertFalse(account.status.usable)
        assertNull(account.status.balance)
        assertNull(db.savedStatus().balance)
    }

    @Test fun offlineTokenCanBeReadAndVerifiedLater()=runBlocking{
        val account=NovelAccount(db,this)
        failure=UnknownHostException("private-contact")
        var cleared=false
        account.save(apiKey){cleared=true}
        await(account)
        assertTrue(cleared)
        assertTrue(account.status.stored)
        assertTrue(account.status.reason.contains("DNS"))
        assertFalse(account.status.reason.contains("private-contact"))
        assertNull(estimate(emptyDraft(),initialEditor(),account.status.balance).cost)
        assertEquals(apiKey,db.phoneToken())
        failure=null
        account.refresh()
        await(account)
        assertEquals(TokenState.VERIFIED,account.status.state)
        assertEquals(0,estimate(emptyDraft(),initialEditor(),account.status.balance).cost)
    }

    @Test fun v100BearerValueCanBeUsedAndInvalidInputIsNotSaved()=runBlocking{
        db.vault.put("NAI","Bearer "+apiKey)
        val account=NovelAccount(db,this)
        account.restore()
        assertTrue(account.status.usable)
        account.refresh()
        await(account)
        assertEquals(TokenState.VERIFIED,account.status.state)
        var cleared=false
        for(v in listOf("","Bearer ","two invalid values","short","token\r\nextra-header","Bearer Bearer "+apiKey)){
            account.save(v){cleared=true}
            await(account)
            assertFalse(cleared)
            assertTrue(account.notice.isNotBlank())
        }
        assertEquals(apiKey,db.phoneToken())
        assertEquals(1,calls.size)
    }

    @Test fun unreadableCredentialIsNotShownAsSaved(){
        db.vault.put("NAI",apiKey)
        val broken=Vault(ctx){throw java.security.KeyStoreException("failure")}
        Library(ctx,local,broken).use{
            assertEquals(TokenState.UNREADABLE,it.savedStatus().state)
            assertFalse(it.savedStatus().usable)
        }
        var count=0
        val flaky=Vault(ctx){if(++count==2)throw java.security.KeyStoreException("second read") else key}
        assertTrue(runCatching{flaky.put("NAI","replacement")}.isFailure)
        assertEquals(apiKey,db.phoneToken())
    }
}

