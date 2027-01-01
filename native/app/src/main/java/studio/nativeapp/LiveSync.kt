package studio.nativeapp

import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import kotlinx.coroutines.*
import androidx.lifecycle.viewModelScope
import java.util.concurrent.atomic.AtomicBoolean

/** Foreground checks use a tiny authenticated change counter, never the whole gallery. */
class LiveSync(private val studio:Studio){
    private val db=studio.db
    private val prefs=db.prefs
    private val manager=db.ctx.getSystemService(ConnectivityManager::class.java)
    private var foreground=false
    private var watch:JobHandle?=null
    private val dirty=AtomicBoolean(false)
    private val immediate=AtomicBoolean(false)
    private var lastEdit=0L
    private val callback=object:ConnectivityManager.NetworkCallback(){
        override fun onAvailable(network:Network){immediate.set(true)}
    }
    fun changed(){
        lastEdit=SystemClock.elapsedRealtime()
        dirty.set(true)
    }
    fun reconnect(){immediate.set(true)}
    fun start(){
        if(foreground)return
        foreground=true
        runCatching{manager.registerDefaultNetworkCallback(callback)}
        immediate.set(true)
        if(watch?.isActive!=true)watch=studio.viewModelScope.launch{observe()}
    }
    fun stop(){
        if(foreground)runCatching{manager.unregisterNetworkCallback(callback)}
        foreground=false
    }
    private suspend fun observe(){
        var session:Peer?=null
        var next=0L
        var backoff=5000L
        var lastFull=0L
        while(foreground && currentCoroutineContext().isActive){
            delay(350)
            if(!foreground || studio.busy)continue
            if(studio.tab==0 && studio.nai.status.reason.isEmpty() && !studio.jobs.any{it.active})studio.nai.whenVisible()
            if(!prefs.getBoolean("auto",false)){
                session=null
                studio.connection=""
                continue
            }
            val address=prefs.getString("host",null)?:continue
            val server=prefs.getString("server",null)?:continue
            val now=SystemClock.elapsedRealtime()
            val force=immediate.getAndSet(false) || now-lastFull>60_000
            val changed=dirty.get()
            if(!force && (if(changed)now-lastEdit<1100 else now<next))continue
            dirty.set(false)
            try{
                studio.syncing=true
                val before=prefs.getLong("lastSync",0)
                val cached=session?.takeIf{it.address==address}
                val result=withContext(Dispatchers.IO){
                    val peer=cached?:db.currentPeer()
                    session=peer
                    if(!prefs.getBoolean("auto",false)||prefs.getString("host",null)!=address)return@withContext false
                    val required=force || db.needsSync(peer,server)
                    if(required && prefs.getBoolean("auto",false)){
                        db.replicate(peer,server,db.downloadLimit())
                    }
                    required
                }
                if(result || before!=prefs.getLong("lastSync",0)){
                    lastFull=SystemClock.elapsedRealtime()
                    studio.all=withContext(Dispatchers.IO){db.list()}
                    studio.reloadDraft()
                }
                studio.connection="PC 연결됨"
                backoff=5000L
                next=SystemClock.elapsedRealtime()+if(studio.tab==0)2500 else 7000
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                session=null
                studio.connection=if(e is ApprovalRequired || (e is PeerError && e.status==401))"재승인 필요" else "PC 연결 대기"
                lastFull=SystemClock.elapsedRealtime()
                next=lastFull+backoff
                backoff=(backoff*2).coerceAtMost(60000L)
            }finally{studio.syncing=false}
        }
    }
}
private typealias JobHandle=kotlinx.coroutines.Job
