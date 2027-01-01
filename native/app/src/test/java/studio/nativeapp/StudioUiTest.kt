package studio.nativeapp

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import org.json.JSONObject
import org.json.JSONArray

class IsolatedStudioApp:StudioApplication(){
    var subscriptionFailure:Exception?=null
    @Volatile var workerScope:String?=null
    val generated=java.util.concurrent.atomic.AtomicInteger()
    override fun openLibrary():Library{
        val vault=Vault(this){javax.crypto.spec.SecretKeySpec(ByteArray(32){2},"AES")}
        return Library(this,workerScope?:"ui-"+uid(),vault){token->
            NovelTransport{path,body,_->
                if(path=="/ai/generate-image" && body!=null){
                    check(token=="sample-settings-token")
                    generated.incrementAndGet()
                    val image=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
                    image.eraseColor(android.graphics.Color.BLUE)
                    val response=JSONObject().put("images",JSONArray().put(JSONObject().put("image",image.png().b64())
                        .put("seed",123))).toString().toByteArray()
                    image.recycle()
                    return@NovelTransport response
                }
                check(path=="/user/subscription" && body==null)
                subscriptionFailure?.let{throw it}
                check(token=="sample-settings-token")
                JSONObject().put("tier",3).put("active",true).put("trainingStepsLeft",150)
                    .put("usage",JSONObject().put("percent",82).put("isNegative",false)).toString().toByteArray()
            }
        }
    }
}

// Set up the previous app's storage before the first production ViewModel is built.
// The upgrade and fresh-install fixtures must never share a static selector.
class UpgradeStudioApp:StudioApplication(){
    override fun openLibrary():Library{
        Library(this,"").use{test->
            test.bind("192.168.0.7:8788",uid())
            test.prefs.edit().putBoolean("auto",true).putString("theme","밝게").commit()
            test.put(Entry("style/"+uid(),JSONObject().put("name","수채화").put("prompt","soft watercolor"),op=uid()))
            test.drafts.edit(emptyDraft().put("description_prompt","a lake"))
        }
        return if(packageName==PROMOTED_ID)super.openLibrary() else Library(this,PRIMARY_SCOPE)
    }
}

abstract class StudioScreenTest {
    abstract val ui:androidx.compose.ui.test.junit4.ComposeTestRule
    protected abstract val activity:MainActivity
    protected fun model()=ViewModelProvider(activity)[Studio::class.java]
    protected fun waitReady(){
        ui.waitUntil(20000){!model().busy}
        ui.waitForIdle()
        ui.runOnIdle{assertTrue(model().message,model().db.prefs.contains("draftLocal"))}
    }
    protected fun capture(tag:String){
        val dir=System.getProperty("studio.screens")?:return
        ui.runOnIdle{
            val view=activity.window.decorView
            val bmp=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            File(dir).mkdirs()
            File(dir,tag+".png").writeBytes(bmp.png())
            bmp.recycle()
        }
    }
    protected fun dialogCapture(tag:String){
        val dir=System.getProperty("studio.screens")?:return
        ui.onAllNodes(isDialog()).onLast().assertExists()
        ui.runOnIdle{
            val dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog()
            check(dialog.isShowing)
            val view=dialog.window!!.decorView
            val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(dir).mkdirs()
            File(dir,tag+".png").writeBytes(bitmap.png())
            bitmap.recycle()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
// A dedicated API 35 sandbox keeps the upgrade process separate from the API 34 gallery fixtures.
@Config(sdk=[35],application=UpgradeStudioApp::class,qualifiers="ko-rKR-w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpgradeUiTest:StudioScreenTest(){
    @get:Rule override val ui=createAndroidComposeRule<MainActivity>()
    override val activity:MainActivity get()=ui.activity
    @Test fun upgradeStartsAtMainApprovalAndPreservesPreview(){
        waitReady()
        capture("upgrade")
        ui.runOnIdle{
            assertEquals(PRIMARY_SCOPE,model().db.scope)
            assertEquals(3,model().tab)
            assertEquals("192.168.0.7:8787",model().db.prefs.getString("address",null))
        }
        ui.onNodeWithText("192.168.0.7:8787").assertIsDisplayed()
        ui.onNodeWithText("승인 요청").assertIsEnabled()
        ui.onNodeWithText("지금 동기화").assertIsNotEnabled()
        ui.onNodeWithText("본서버",substring=true).assertIsDisplayed()
        ui.onNodeWithText("수채화").assertDoesNotExist()
        ui.runOnIdle{
            val db=model().db
            assertEquals(3,model().tab)
            assertFalse(db.drafts.pending)
            assertEquals("",model().draft.text("description_prompt"))
            assertFalse(model().link.auto)
            assertEquals(PREVIEW_ONLY,db.downloadLimit())
            assertFalse(model().link.linked)
        }
        ui.onNodeWithText("시험판 자료 보기").assertIsDisplayed().performClick()
        waitReady()
        ui.onNodeWithText("soft watercolor").assertIsDisplayed()
        ui.onNodeWithText("a lake").assertIsDisplayed()
        dialogCapture("archive")
        ui.onNodeWithText("닫기").performClick()
        ui.onNodeWithTag("nav-5").performClick()
        ui.onNodeWithText("저장소").performClick()
        ui.onNodeWithText("시험판 자료 보기").performScrollTo().performClick()
        waitReady()
        ui.onNodeWithText("a lake").assertIsDisplayed()
        ui.onNodeWithText("닫기").performClick()
        ui.runOnIdle{
            assertTrue(model().db.list().isEmpty())
            assertFalse(model().db.drafts.pending)
            assertFalse(model().db.prefs.contains("host"))
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=IsolatedStudioApp::class,qualifiers="ko-rKR-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioUiTest:StudioScreenTest() {
    @get:Rule override val ui=createAndroidComposeRule<MainActivity>()
    override val activity:MainActivity get()=ui.activity

    private fun waitThumbnails(){
        ui.waitUntil(15000){
            ui.onAllNodesWithContentDescription("사진 불러오는 중",useUnmergedTree=true).fetchSemanticsNodes().isEmpty()
        }
        ui.waitForIdle()
        ui.onNodeWithText("사진을 열 수 없어요").assertDoesNotExist()
    }
    @Test fun typingWhileDesktopDraftArrives(){
        waitReady()
        val studio=model()
        val db=studio.db
        val server=uid()
        val client=Peer("10.0.0.5:8787",db)
        val desktop=emptyDraft()
        val inTransit=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        var calls=0
        val service=object:RemoteLibrary by client {
            override fun json(path:String,obj:JSONObject?,method:String):JSONObject{
                check(path=="/api/native/draft")
                calls++
                if(calls==2){
                    inTransit.countDown()
                    check(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
                }
                if(calls==3){
                    val next=obj!!.getJSONObject("draft")
                    // The phone only changed the scene. Its update must not look
                    // like an intentional reversion of the PC's new style.
                    assertEquals(obj.getJSONObject("base").text("quality_prompt"),next.text("quality_prompt"))
                    desktop.put("description_prompt",next.getString("description_prompt"))
                }
                return JSONObject().put("draft",desktop.copyJson()).put("revision",calls).put("conflicts",JSONArray())
            }
        }
        db.drafts.exchange(service,server)
        desktop.put("quality_prompt","moonlit landscape")
        val executor=java.util.concurrent.Executors.newSingleThreadExecutor()
        try{
            val worker=executor.submit{db.drafts.exchange(service,server)}
            assertTrue(inTransit.await(5,java.util.concurrent.TimeUnit.SECONDS))
            ui.runOnIdle{
                studio.modify{draft->
                    release.countDown()
                    try{worker.get(300,java.util.concurrent.TimeUnit.MILLISECONDS)}
                    catch(_:java.util.concurrent.TimeoutException){ /* Mutations hold the local draft lock. */ }
                    draft.put("description_prompt","paper boat")
                }
            }
            worker.get(5,java.util.concurrent.TimeUnit.SECONDS)
            db.drafts.exchange(service,server)
            assertEquals(3,calls)
            assertFalse(db.drafts.pending)
            assertEquals("paper boat",db.drafts.current.text("description_prompt"))
            assertEquals("moonlit landscape",db.drafts.current.text("quality_prompt"))
        }finally{
            release.countDown()
            executor.shutdownNow()
        }
    }
    @Test fun retryHeldTransfer(){
        waitReady()
        val row=Entry("image/"+uid(),JSONObject().put("prompt","test scene"),op=uid(),
            control=JSONObject().put("uploadHold","PC가 원본 또는 생성 정보를 확인하지 못했어요.").toString())
        ui.runOnIdle{
            model().db.put(row)
            model().all=model().db.list()
        }
        ui.onNodeWithContentDescription("동기화").performClick()
        ui.onNodeWithText("전송 대기").performClick()
        ui.onNodeWithText("전송 보류").assertIsDisplayed()
        capture("held-transfer")
        ui.onNodeWithText("다시 전송 대기").performClick()
        waitReady()
        ui.onNodeWithText("전송 보류").assertDoesNotExist()
        ui.runOnIdle{assertTrue(model().db.hasPending())}
    }
    @Test fun disconnectPreservesLocalWork(){
        waitReady()
        val id=uid()
        val phone=model().db
        val host="192.168.0.7:8787"
        ui.runOnIdle{
            phone.bind(host,id)
            phone.prefs.edit().putString("address",host).commit()
            model().modify{it.put("description_prompt","기기에 남은 초안")}
        }
        ui.onNodeWithContentDescription("동기화").performClick()
        ui.onNodeWithText("연결 끊기").performScrollTo().assertIsDisplayed()
        capture("paired")
        ui.onNodeWithText("연결 끊기").performClick()
        ui.onNodeWithText("이 기기에서 PC 연결을 끊을까요?").assertIsDisplayed()
        dialogCapture("disconnect")
        ui.onNodeWithText("취소").performClick()
        ui.runOnIdle{assertEquals(id,phone.prefs.getString("server",null))}
        ui.onNodeWithText("연결 끊기").performClick()
        ui.onNode(hasText("연결 끊기") and hasAnyAncestor(isDialog())).performClick()
        waitReady()
        ui.runOnIdle{
            assertNull(phone.prefs.getString("server",null))
            assertEquals(id,phone.prefs.getString("boundServer",null))
            assertTrue(phone.drafts.pending)
            assertEquals("기기에 남은 초안",model().draft.text("description_prompt"))
        }
        ui.onNodeWithText("연결 끊기").assertDoesNotExist()
        ui.onNodeWithText("수동 동기화").assertDoesNotExist()
    }
    @Test fun phoneNavigationAndCancel(){
        waitReady()
        capture("phone")
        ui.runOnIdle{
            assertTrue("isolated app",model().db.scope.startsWith("ui-"))
            assertEquals("disk","",model().db.drafts.current.text("description_prompt"))
            assertEquals("screen","",model().draft.text("description_prompt"))
        }
        ui.onNodeWithTag("prompt-body").performScrollTo().performTextInput("ink over water")
        ui.onNodeWithText("토큰 설정").assertIsDisplayed()
        ui.onNodeWithTag("create-image").performClick()
        ui.onAllNodes(isDialog()).assertCountEquals(0)
        ui.onNodeWithTag("nai-credential").assertExists()
        ui.onNodeWithTag("nav-0").performClick()
        ui.runOnIdle{
            model().db.prefs.edit().putString("server",uid()).commit()
            model().pcAccount=JSONObject().put("tier",3).put("active",true).put("usage_is_negative",false).put("usage_percent",82)
                .put("remaining_anlas",150).put("refreshed",System.currentTimeMillis())
        }
        ui.onNodeWithText("PC").performClick()
        ui.onNodeWithText("PC 생성").assertIsEnabled()
        ui.onNodeWithText("무료").assertIsDisplayed()
        ui.onAllNodes(isDialog()).assertCountEquals(0)
        capture("pc-confirm")
        ui.onNodeWithTag("open-queue").performClick()
        ui.onNode(hasText("이 기기") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithText("닫기").performClick()
        ui.onNodeWithText("PC 생성").assertIsEnabled()
        ui.runOnIdle{
            assertTrue(model().pcTarget)
            assertEquals(model().link.serverId,model().db.prefs.getString("generationServer",null))
            model().db.prefs.edit().remove("server").commit()
        }
        ui.onNodeWithText("토큰 설정").assertIsDisplayed()
        ui.onNodeWithTag("nav-2").performClick()
        ui.onNodeWithText("이름 검색").assertExists()
        ui.onNodeWithText("갤러리").performClick()
        ui.onNodeWithText("즐겨찾기").performClick()
        ui.onNodeWithContentDescription("동기화").performClick()
        ui.onNodeWithText("휴지통").performClick()
        ui.onNodeWithText("휴지통 0건").assertExists()
        ui.onNodeWithTag("nav-5").performClick()
        capture("settings")
        ui.onNodeWithTag("nav-3").performClick()
        ui.onNodeWithText("이미지 선택").assertExists()
        ui.onNodeWithText("눌러서 이미지를 선택해요").assertHasClickAction()
        capture("inspect")
        ui.runOnIdle{
            val db=model().db
            val zone=java.time.ZoneId.systemDefault()
            for((days,n) in listOf(4,9,5,12,8,3,6).withIndex()){
                val date=java.time.LocalDate.now().minusDays(days.toLong()).atStartOfDay(zone).toInstant()
                repeat(n){db.store("generated/"+uid(),JSONObject().put("created",date.toString()).toString())}
            }
        }
        ui.onNodeWithText("통계").performClick()
        ui.onNodeWithText("생성 통계").assertExists()
        ui.waitUntil(8000){ui.onAllNodesWithText("47장").fetchSemanticsNodes().isNotEmpty()}
        capture("stats")
        ui.onNodeWithTag("nav-5").performClick()
        ui.onNodeWithText("저장소").performClick()
        ui.onNodeWithText("이미지 저장 위치").assertExists()
        ui.onNodeWithText("연동").performClick()
        ui.onNodeWithText("Discord").assertExists()
        capture("connections")
        ui.runOnIdle{
            assertEquals("ink over water",model().db.drafts.current.text("description_prompt"))
            assertTrue(model().jobs.isEmpty())
        }
    }
    @Test @Config(qualifiers="ko-rKR-w920dp-h800dp-xhdpi") fun wideLayoutAndTheme(){
        waitReady()
        ui.onNodeWithText("이미지").assertIsDisplayed()
        ui.onNodeWithTag("prompt-body").assertIsDisplayed()
        ui.onNodeWithContentDescription("밝게 전환").performClick()
        ui.onNodeWithContentDescription("어둡게 전환").assertExists()
        capture("wide-light")
        ui.onNodeWithContentDescription("어둡게 전환").performClick()
        capture("wide")
        ui.onNodeWithContentDescription("동기화").performClick()
        ui.onNodeWithText("지금 동기화").assertExists()
        capture("sync")
    }
    @Test @Config(qualifiers="ko-rKR-w344dp-h780dp-xhdpi") fun smallPhoneDimensionsAndAssistant(){
        waitReady()
        ui.onNodeWithText("크기 프리셋").performScrollTo().performClick()
        ui.onNodeWithText("이미지").performScrollTo()
        ui.waitForIdle()
        capture("dimensions")
        ui.onNodeWithTag("dimension-가로").performScrollTo().performTextClearance()
        ui.onNodeWithText("크기 적용").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithTag("create-image").performClick()
        ui.onNodeWithText("변경 중인 크기",substring=true).assertExists()
        ui.runOnIdle{assertEquals(832,model().db.drafts.current.obj("parameters").getInt("width"))}
        ui.onNodeWithTag("dimension-가로").performScrollTo().performTextInput("896")
        ui.onNodeWithText("크기 적용").performScrollTo().performClick()
        ui.onNodeWithText("크기 적용").assertDoesNotExist()
        ui.runOnIdle{assertEquals(896,model().db.drafts.current.obj("parameters").getInt("width"))}
        ui.onNodeWithText("새 이미지").performScrollTo()
        ui.onNodeWithText("AI").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("AI 제공사").performScrollTo().performClick()
        ui.onNodeWithText("Gemini").performClick()
        ui.onNodeWithText("Gemini에 장면 전송",substring=true).performScrollTo().assertIsNotEnabled()
        capture("assistant")
        ui.onNodeWithTag("nav-5").performClick()
        ui.onNodeWithText("저장소").performClick()
        ui.onNodeWithText("이미지 저장 위치").assertExists()
        ui.onNodeWithText("LAN Studio").assertIsDisplayed()
        capture("storage")
    }
    @Test @Config(qualifiers="ko-rKR-w780dp-h360dp-land-xhdpi") fun landscapeMaskFitsAndRotates(){
        waitReady()
        ui.onNodeWithContentDescription("동기화").assertExists()
        capture("landscape")
        val bytes=File(System.getProperty("studio.pcPath")!!,"assets/app-icon.png").readBytes()
        ui.runOnIdle{
            val studio=model()
            studio.chooseSource(studio.db.importAsset(bytes),imageSize(bytes),"inpaint")
        }
        ui.onNodeWithText("마스크 그리기").performScrollTo().performClick()
        ui.waitUntil(8000){ui.onAllNodesWithContentDescription("원본").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithContentDescription("마스크").assertIsDisplayed().performTouchInput{click(center)}
        ui.onNodeWithText("실행 취소").performScrollTo().assertIsEnabled()
        dialogCapture("landscape-mask")
        val old=model().brushSession
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        ui.runOnIdle{
            assertSame(old,model().brushSession)
            assertEquals(1,model().brushSession!!.strokes.size)
        }
        ui.onNodeWithText("실행 취소").performScrollTo().assertIsEnabled().performClick()
        ui.onNodeWithText("다시 실행").performScrollTo().assertIsEnabled().performClick()
        ui.onNodeWithText("닫기").performClick()
        ui.onNodeWithText("저장 없이 나가기").performClick()
        ui.runOnIdle{assertNull(model().brushSession)}
    }
    @Test fun chooseInputDrawAndUndo(){
        waitReady()
        val source=File(System.getProperty("studio.pcPath")!!,"assets/app-icon.png")
        ui.runOnIdle{
            val studio=model()
            val input=studio.db.importAsset(source.readBytes())
            studio.chooseSource(input,imageSize(source.readBytes()),"inpaint")
            studio.modify{it.obj("parameters").put("width",832).put("height",1216)}
        }
        ui.onNodeWithText("마스크 그리기").performScrollTo().assertIsDisplayed()
        ui.waitUntil(8000){ui.onAllNodesWithContentDescription("편집 원본").fetchSemanticsNodes().isNotEmpty()}
        capture("edit-source")
        ui.onNodeWithText("최근 원본").performScrollTo().performClick()
        ui.waitUntil(8000){ui.onAllNodesWithContentDescription("기기 편집 원본").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithContentDescription("기기 편집 원본").performClick()
        waitReady()
        ui.onNodeWithText("닫기").performClick()
        ui.runOnIdle{model().modify{it.obj("parameters").put("width",832).put("height",1216)}}
        ui.onNodeWithText("마스크 그리기").performScrollTo().performClick()
        ui.waitUntil(8000){ui.onAllNodesWithContentDescription("원본").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithContentDescription("마스크").performTouchInput{swipe(center,center+androidx.compose.ui.geometry.Offset(58f,42f))}
        ui.onNodeWithText("실행 취소").assertIsEnabled().performClick()
        ui.onNodeWithText("다시 실행").assertIsEnabled().performClick()
        dialogCapture("mask")
        ui.onNodeWithText("닫기").performClick()
        ui.onNodeWithText("계속 그리기").performClick()
        ui.onNodeWithText("저장").performClick()
        waitReady()
        ui.onNodeWithText("닫기").performClick()
        ui.onNodeWithText("마스크 수정").performScrollTo().performClick()
        ui.onNodeWithText("저장본으로").assertExists()
        ui.onNodeWithText("닫기").performClick()
        ui.runOnIdle{
            val id=model().editor.text("mask")
            val image=model().db.asset(id).readBytes()
            assertEquals(832 to 1216,imageSize(image))
            assertEquals(android.graphics.Color.WHITE,decoded(image).getPixel(416,608))
            assertTrue(model().jobs.isEmpty())
        }
    }
    @Test fun selectAndRecoverAConflict(){
        waitReady()
        val key="style/"+uid()
        ui.runOnIdle{
            val db=model().db
            db.prefs.edit().putString("server",uid()).putString("host","192.168.0.5:8787").apply()
            val remote=JSONObject().put("key",key).put("rev","rev2").put("data",
                JSONObject().put("name","연필 스케치").put("prompt","pencil, thick strokes"))
            db.put(Entry(key,JSONObject().put("name","연필 스케치").put("prompt","pencil, cross hatching"),
                "rev1",uid(),"다른 기기에서 변경됨",remote.toString()))
            model().all=db.list()
            model().tab=3
        }
        ui.onNodeWithText("충돌").performClick()
        ui.onNodeWithText("pencil, thick strokes").assertIsDisplayed()
        ui.onNodeWithText("폰 버전 사용").assertIsDisplayed()
        capture("conflict")
        ui.onNodeWithText("폰 버전 사용").performClick()
        waitReady()
        ui.runOnIdle{
            val current=model().db.find(key)!!
            assertEquals("pencil, cross hatching",current.data.text("prompt"))
            assertTrue(current.pending)
        }
        ui.onNodeWithText("닫기").performClick()
        ui.onNodeWithText("휴지통").performClick()
        ui.onNodeWithText("PC 버전 보관본",substring=true).assertExists()
        capture("recovery")
        ui.onNodeWithText("기기에서 삭제").performClick()
        ui.onNodeWithText("이 기기에서 영구 삭제할까요?").assertExists()
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithText("사본 만들기").performClick()
        waitReady()
        ui.runOnIdle{assertEquals(2,model().entries.size)}
    }
    @Test fun saveAndCheckInSettingsThenOpenPhoneGeneration(){
        waitReady()
        val studio=model()
        ui.runOnIdle{
            val app=studio.db.ctx as IsolatedStudioApp
            app.subscriptionFailure=ServiceError(401,"DO NOT DISPLAY")
        }
        try{
            ui.onNodeWithTag("nav-5").performClick()
            val field=ui.onNodeWithTag("nai-credential")
            field.performTextReplacement("Bearer sample-settings-token")
            ui.onNodeWithText("토큰 저장").performClick()
            ui.waitUntil(12000){!model().nai.busy}
            ui.waitForIdle()
            ui.onNodeWithText("저장됨 / 인증 거절").assertIsDisplayed()
            ui.onNodeWithText("HTTP 401",substring=true).assertIsDisplayed()
            ui.onNodeWithText("DO NOT DISPLAY",substring=true).assertDoesNotExist()
            assertEquals("sample-settings-token",studio.db.phoneToken())
            capture("rejected")
            ui.runOnIdle{(studio.db.ctx as IsolatedStudioApp).subscriptionFailure=null}
            ui.onNodeWithText("잔액 조회").performScrollTo().performClick()
            ui.waitUntil(12000){!model().nai.busy}
            ui.waitForIdle()
            ui.onNodeWithText("저장됨 / 계정 확인 완료").assertIsDisplayed()
            capture("verified")
            ui.onNodeWithTag("nav-0").performClick()
            ui.onNodeWithText("무료").assertIsDisplayed()
            ui.onNodeWithText("30 ANLAS").assertDoesNotExist()
            ui.onNodeWithTag("prompt-body").performTextInput("blue skies and green fields")
            capture("phone-ready")
            ui.onNodeWithTag("create-image").assertIsEnabled()
            ui.onAllNodes(isDialog()).assertCountEquals(0)
            ui.onNodeWithTag("nav-5").performClick()
            ui.onNodeWithText("토큰 삭제").performClick()
            ui.onNodeWithText("삭제").performClick()
            ui.waitUntil(12000){!model().nai.busy}
            ui.waitForIdle()
            ui.onNodeWithText("토큰 없음").assertIsDisplayed()
            assertNull(studio.account)
            assertFalse(studio.db.vault.contains("NAI"))
        }finally{
            (studio.db.ctx as IsolatedStudioApp).subscriptionFailure=null
            studio.db.vault.put("NAI","")
        }
    }
    @Test fun oneTapPhoneNeverShowsQueueOrConfirmation(){
        waitReady()
        val studio=model()
        val app=studio.db.ctx as IsolatedStudioApp
        val phone=studio.db
        val sample="sample-settings-token"
        ui.runOnIdle{
            app.generated.set(0)
            app.workerScope=phone.scope
            phone.vault.put("NAI",sample)
            studio.nai.restore()
            studio.nai.refresh()
            studio.modify{it.put("description_prompt","watercolor flowers")}
        }
        try{
            ui.waitForIdle()
            ui.waitUntil(12000){org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();!studio.nai.busy}
            ui.onNodeWithText("무료").assertIsDisplayed()
            repeat(2){i->
                ui.onNodeWithTag("create-image").assertIsEnabled().performClick()
                ui.onAllNodes(isDialog()).assertCountEquals(0)
                ui.waitUntil(16000){
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    !studio.busy && phone.jobs().size==i+1 && phone.jobs().all{!it.active}
                }
                ui.runOnIdle{
                    assertFalse(studio.queueOpen)
                    assertEquals(0,studio.tab)
                    assertTrue(phone.jobs().map{it.detail}.toString(),phone.jobs().all{it.status=="done"})
                    assertEquals(i+1,app.generated.get())
                    studio.jobs=phone.jobs()
                    assertEquals(i+1,phone.list().count{it.kind=="image"})
                }
                ui.onAllNodes(isDialog()).assertCountEquals(0)
                if(i==0)capture("phone-confirm")
            }
            ui.onNodeWithTag("open-queue").performClick()
            ui.onNodeWithText("생성 대기열").assertExists()
            ui.onNodeWithText("닫기").performClick()
            ui.onAllNodes(isDialog()).assertCountEquals(0)
        }finally{app.workerScope=null;phone.vault.put("NAI","")}
    }
    @Test fun noUnpricedJobOnAccountFailureOrPaidShortcut(){
        waitReady()
        val studio=model()
        val app=studio.db.ctx as IsolatedStudioApp
        ui.runOnIdle{
            app.generated.set(0)
            app.subscriptionFailure=ServiceError(400,"fake")
            studio.db.vault.put("NAI","sample-settings-token")
            studio.nai.restore()
            studio.nai.refresh()
            studio.modify{it.put("description_prompt","watercolor flowers")}
        }
        try{
            ui.waitForIdle()
            ui.waitUntil(12000){org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();!studio.nai.busy}
            ui.onNodeWithText("잔액 다시 조회").assertIsDisplayed().performClick()
            ui.waitForIdle()
            ui.waitUntil(12000){org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();!studio.nai.busy}
            ui.onAllNodes(isDialog()).assertCountEquals(0)
            assertTrue(studio.db.jobs().isEmpty())
            ui.runOnIdle{app.subscriptionFailure=null}
            ui.onNodeWithTag("create-image").performClick()
            ui.waitForIdle()
            ui.waitUntil(12000){org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();!studio.nai.busy}
            ui.onNodeWithText("무료").assertIsDisplayed()
            ui.runOnIdle{
                assertTrue(studio.db.jobs().isEmpty())
                studio.modify{it.obj("parameters").put("count",2)}
            }
            ui.onNodeWithText("생성  30 Anlas").assertIsDisplayed()
            ui.runOnIdle{studio.submitIntent++}
            ui.onNodeWithText("비용이 발생할 수 있어요.",substring=true).assertExists()
            ui.onAllNodes(isDialog()).assertCountEquals(0)
            assertTrue(studio.db.jobs().isEmpty())
            assertEquals(0,app.generated.get())
        }finally{studio.db.vault.put("NAI","");app.subscriptionFailure=null}
    }
    @Test fun inspectSimulatedQueue(){
        waitReady()
        ui.runOnIdle{
            val req=emptyDraft().put("description_prompt","clouds over a lake").put("mode","txt2img")
            model().jobs=listOf(Job(uid(),req,"rendering",5,2,2,false,0,""),
                Job(uid(),req.copyJson().put("description_prompt","late afternoon street"),"waiting",1,0,0,false,1,""))
        }
        ui.onNodeWithTag("open-queue").performClick()
        ui.onNodeWithText("생성 대기열").assertExists()
        dialogCapture("queue")
        ui.onNodeWithText("닫기").performClick()
        ui.runOnIdle{assertTrue(model().db.jobs().isEmpty())}
    }
    @Test fun galleryDistinguishesCachedPreviewFromOriginal(){
        waitReady()
        val db=model().db
        val host="192.168.0.7:8787"
        db.bind(host,uid())
        db.prefs.edit().putString("address",host).commit()
        val image=Entry("image/"+uid(),JSONObject().put("prompt","paper birds").put("created","2026-12-01T12:05:00Z")
            .put("model","nai-diffusion-5-full").put("mode","txt2img").put("width",1024).put("height",1024),rev="preview")
        val path=File(System.getProperty("studio.pcPath")!!,"assets/app-icon.png")
        val source=decoded(path.readBytes())
        val sample=Bitmap.createScaledBitmap(source,320,320,true)
        db.previewFile(image.id).atomicWrite(sample.png())
        source.recycle()
        sample.recycle()
        db.put(image)
        ui.runOnIdle{
            model().all=db.list()
            model().tab=2
        }
        ui.onNodeWithText("미리보기").assertIsDisplayed()
        ui.onNodeWithText("필터").performClick()
        ui.onNodeWithText("접기").performClick()
        ui.onNodeWithText("미리보기").performClick()
        ui.onNodeWithText("PC에서 원본 받기").assertIsDisplayed()
        ui.onNodeWithText("정보와 편집").assertExists()
        assertFalse(db.file(image.id).exists())
        dialogCapture("preview-only")
        ui.onNodeWithText("닫기").performClick()
        assertFalse(db.file(image.id).exists())
        ui.onNodeWithContentDescription("동기화").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("최근 30장씩"))
        ui.onNodeWithText("최근 30장씩").performScrollTo().performClick()
        ui.onNodeWithText("미리보기만 받기").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("최근 500장의",substring=true))
        ui.onNodeWithText("최근 500장의",substring=true).performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("수동 동기화").onFirst().assertIsDisplayed()
        ui.onNodeWithText("PC 미연결").assertDoesNotExist()
        capture("sync-preview")
        ui.runOnIdle{assertEquals(PREVIEW_ONLY,db.downloadLimit())}
    }
    @Test @Config(qualifiers="ko-rKR-w780dp-h360dp-land-xhdpi") fun landscapeGalleryFiltersAndResults(){
        waitReady()
        val src=File(System.getProperty("studio.pcPath")!!,"assets/app-icon.png")
        ui.runOnIdle{
            val studio=model()
            for(i in 1..9){
                val row=Entry("image/"+uid(),JSONObject().put("tags",JSONArray().put("여행").put(if(i%2==0)"바다" else "도시"))
                    .put("favorite",true).put("created","2026-12-02T14:0"+i+":00Z")
                    .put("model","nai-diffusion-5-full").put("prompt","evening").put("mode","txt2img"),rev="ok")
                src.copyTo(studio.db.file(row.id))
                studio.db.put(row)
            }
            studio.all=studio.db.list()
            studio.tab=2
        }
        ui.onNodeWithText("즐겨찾기").performClick()
        ui.onNodeWithText("필터").performClick()
        waitThumbnails()
        capture("landscape-filters")
        ui.onNodeWithText("#바다").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("4장").assertIsDisplayed()
        ui.onNodeWithText("표시한 항목 ZIP 내보내기").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("접기").performClick()
        ui.onAllNodesWithText("여행",substring=true).onFirst().performScrollTo().assertIsDisplayed()
        ui.waitForIdle()
        waitThumbnails()
        capture("landscape-gallery")
        ui.onAllNodesWithText("여행",substring=true).onFirst().performClick()
        ui.onNodeWithText("닫기").assertIsDisplayed().performClick()
        ui.onNodeWithText("초기화").performClick()
        ui.onNodeWithText("9장").assertIsDisplayed()
    }
    @Test fun galleryCardSavesTwoVariantsWithoutOpeningTheDetail(){
        waitReady()
        val studio=model()
        val media=org.robolectric.Robolectric.setupContentProvider(TestAlbumProvider::class.java,"media")
        val input=File(System.getProperty("studio.pcPath")!!,"assets/app-icon.png").readBytes()
        val photo=Entry("image/"+uid(),JSONObject().put("tags",JSONArray().put("저장 검사"))
            .put("mime","image/png").put("created","2026-12-10T12:01:02Z").put("favorite",false),rev="r")
        ui.runOnIdle{
            studio.db.file(photo.id).atomicWrite(input)
            studio.db.put(photo)
            studio.all=studio.db.list()
            studio.tab=2
        }
        waitThumbnails()
        ui.onNodeWithTag("photo-저장-original-"+photo.id).assertIsDisplayed().performClick()
        waitReady()
        ui.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(1,media.files.size)
        assertArrayEquals(input,media.files.values.single().readBytes())
        ui.onNodeWithTag("photo-저장-clean-"+photo.id).assertIsDisplayed().performClick()
        waitReady()
        ui.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(2,media.files.size)
        assertTrue(media.last.getAsString(android.provider.MediaStore.MediaColumns.DISPLAY_NAME).endsWith("_clean.png"))
        assertArrayEquals(input,studio.db.file(photo.id).readBytes())
        ui.onNodeWithContentDescription("즐겨찾기에 추가").performClick()
        waitReady()
        ui.onNodeWithContentDescription("즐겨찾기 해제").assertExists()
        ui.onAllNodes(isDialog()).assertCountEquals(0)
        assertTrue(studio.db.find(photo.key)!!.data.optBoolean("favorite"))
        assertEquals(2,media.files.size)
    }
    @Test fun populatedPhoneWorkflow(){
        waitReady()
        val source=File(System.getProperty("studio.pcPath")!!,"assets/app-icon.png")
        ui.runOnIdle{
            val studio=model()
            val db=studio.db
            for((i,name) in listOf("수채화","연필 스케치","야경","빈티지 필름").withIndex()){
                val e=Entry("style/"+uid(),JSONObject().put("name",name).put("sort_order",i)
                    .put("prompt",listOf("watercolor, paper texture","soft pencil","moonlight, cityscape","film grain")[i]),rev="a")
                db.put(e)
            }
            for(i in 0..5){
                val entry=Entry("image/"+uid(),JSONObject().put("tags",JSONArray().put("바다").put("장면 "+i))
                    .put("favorite",i%2==1).put("created","2026-12-01T12:0"+i+":00Z")
                    .put("model","nai-diffusion-5-full").put("mode","txt2img").put("prompt","night sky "+i)
                    .put("settings",defaultParameters()).put("width",1024).put("height",1024),rev="r")
                source.copyTo(db.file(entry.id))
                db.put(entry)
            }
            studio.all=db.list()
            studio.tab=1
        }
        ui.onNodeWithText("수채화").assertIsDisplayed()
        capture("presets")
        ui.onNodeWithText("수채화").performClick()
        ui.onNodeWithText("그림체 편집").assertExists()
        capture("style-form")
        ui.onNodeWithText("이름").performTextReplacement("파란 수채화")
        ui.onNodeWithText("갤러리").assertDoesNotExist()
        ui.onNodeWithContentDescription("목록으로 돌아가기").performClick()
        ui.onNodeWithText("계속 편집").performClick()
        ui.onNodeWithText("파란 수채화").assertExists()
        ui.onNodeWithText("저장").performClick()
        waitReady()
        ui.onNodeWithText("파란 수채화").assertExists()
        ui.onNodeWithText("닫기").performClick()
        ui.onNodeWithText("갤러리").performClick()
        ui.onNodeWithText("6장").assertExists()
        ui.onNodeWithText("즐겨찾기").performClick()
        ui.onNodeWithText("3장").assertExists()
        ui.onNodeWithText("전체").performClick()
        ui.onNodeWithText("필터").performClick()
        ui.onNodeWithText("#바다").performClick()
        ui.onNodeWithText("접기").performClick()
        ui.waitForIdle()
        waitThumbnails()
        capture("gallery")
        ui.onNodeWithContentDescription("#바다 필터 해제").performClick()
        ui.onNodeWithText("초기화").assertDoesNotExist()
        ui.onNodeWithText("#장면 5",substring=true).performClick()
        ui.onNode(hasText("원본 저장") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("정보 제거 저장") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNodeWithText("원본 복사").assertIsDisplayed()
        ui.onNodeWithText("정보 제거 복사").assertIsDisplayed()
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(550)
        if(System.getProperty("studio.screens")!=null){
            // Wait for Coil's background decode, not only a frame on the Compose test clock.
            ui.waitUntil(10000){
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                ui.mainClock.advanceTimeByFrame()
                val root=org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
                val bmp=Bitmap.createBitmap(80,100,Bitmap.Config.ARGB_8888)
                val canvas=Canvas(bmp)
                canvas.scale(80f/root.width,100f/root.height)
                root.draw(canvas)
                val loaded=(20..70 step 3).any{y->(12..68 step 4).any{x->
                    val pixel=bmp.getPixel(x,y)
                    android.graphics.Color.blue(pixel)>180 && android.graphics.Color.red(pixel)<100
                }}
                bmp.recycle()
                loaded
            }
        }
        dialogCapture("gallery-quick")
        ui.onNodeWithText("정보와 편집").performClick()
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(450)
        dialogCapture("gallery-detail")
        ui.onNodeWithText("설정 골라서 가져오기").performClick()
        dialogCapture("selective")
        ui.onNodeWithText("모두 해제").performClick()
        ui.onNode(hasText("묘사 프롬프트") and hasClickAction()).performClick()
        ui.onNodeWithText("가져오기").performClick()
        ui.runOnIdle{assertEquals("night sky 5",model().draft.text("description_prompt"));assertTrue(model().jobs.isEmpty())}
        ui.onNodeWithTag("nav-5").performClick()
        ui.onNodeWithText("밝게").performScrollTo().performClick()
        ui.onNodeWithContentDescription("동기화").performClick()
        ui.onNodeWithText("승인 요청").assertIsNotEnabled()
        ui.onNodeWithText("닫기").performClick()
        capture("sync-phone")
    }
}
