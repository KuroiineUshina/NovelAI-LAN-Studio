package studio.nativeapp

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Limited to data transfer. Generation is always a separate explicitly started operation. */
class SyncWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result=withContext(Dispatchers.IO) {
        val db=Library(applicationContext)
        try{
            val host=db.prefs.getString("host",null)
            if(host==null || !db.prefs.getBoolean("auto",false))return@withContext Result.success()
            db.connect(host,automatic=true)
            Result.success()
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){
            db.prefs.edit().putString("lastResult","PC 연결 대기 중").apply()
            Result.success()
        }finally{db.close()}
    }

    companion object {
        fun configure(context:Context,enabled:Boolean){
            val manager=WorkManager.getInstance(context)
            if(!enabled){
                manager.cancelUniqueWork("library-sync")
                return
            }
            val task=PeriodicWorkRequestBuilder<SyncWorker>(15,TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            manager.enqueueUniquePeriodicWork("library-sync",ExistingPeriodicWorkPolicy.KEEP,task)
        }
    }
}

