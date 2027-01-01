package studio.nativeapp

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

const val STUDIO_PORT="8787"
internal const val PROMOTED_ID="com.novelai.lanstudio.nativeapp.preview"
internal const val PRIMARY_SCOPE="main-"
private const val OLD_DB="native-v1.db"
private val profileLock=Any()

// This decision must be identical for an Activity, an old scheduled worker
// awakened after an APK update, and the foreground transfer worker.
internal fun primaryScope(ctx:Context):String=if(ctx.packageName==PROMOTED_ID)PRIMARY_SCOPE else ""

internal fun mainAddress(value:String):String?{
    val source=value.trim().removePrefix("http://").trimEnd('/')
    if(source.substringAfter(':',"")!="8788")return null
    val host=source.substringBefore(':')
    val parts=host.split('.').map{it.toIntOrNull()?:return null}
    if(parts.size!=4 || parts.any{it !in 0..255} || parts.joinToString(".")!=host)return null
    if(!privateAddress(parts))return null
    return host+":"+STUDIO_PORT
}

internal fun privateAddress(ip:List<Int>)=ip.size==4 && (ip[0]==10 ||
    ip[0]==192 && ip[1]==168 || ip[0]==172 && ip[1] in 16..31 ||
    ip[0]==100 && ip[1] in 64..127 || ip[0]==169 && ip[1]==254 && ip[2] in 1..254)

/** The old preview is an archive. No cursor, paid job receipt, draft operation,
 * image, webhook selection or PC approval is copied into the live replica. */
internal fun openStudioPreferences(ctx:Context,scope:String):SharedPreferences{
    val live=ctx.getSharedPreferences(scope+"studio",Context.MODE_PRIVATE)
    if(scope!=PRIMARY_SCOPE)return live
    synchronized(profileLock){
        if(live.getBoolean("primaryReady",false))return live
        val old=ctx.getSharedPreferences("studio",Context.MODE_PRIVATE)
        val upgraded=ctx.getDatabasePath(OLD_DB).isFile || old.contains("draftLocal") || old.contains("host")
        val copy=live.edit()
        // The vault and signing identity stay on this device. Transfer only
        // app preferences, never the whole preferences file.
        for(k in listOf("font","theme","provider","localHooks","storageRoot")+Provider.entries.map{"model_"+it.name}){
            val value=old.all[k] as? String ?: continue
            if(k=="provider" && Provider.entries.none{it.name==value})continue
            if(k=="storageRoot" && value!=ctx.filesDir.path &&
                ctx.getExternalFilesDirs(null).none{it!=null && it.path==value})continue
            if(!live.contains(k))copy.putString(k,value)
        }
        val suggested=listOf("host","pairingHost","address").firstNotNullOfOrNull{key->
            (old.all[key] as? String)?.let(::mainAddress)
        }
        if(suggested!=null && !live.contains("address"))copy.putString("address",suggested)
        if(!live.contains("downloads"))copy.putString("downloads","preview")
        if(!live.contains("syncDraft"))copy.putBoolean("syncDraft",old.getBoolean("syncDraft",true))
        check(copy.putBoolean("auto",false).putBoolean("hasPreviewArchive",upgraded)
            .putBoolean("primaryReady",true).commit()){"정식 보관함을 준비하지 못했어요"}
        return live
    }
}

val Library.hasPreviewArchive get()=scope==PRIMARY_SCOPE && prefs.getBoolean("hasPreviewArchive",false)
val Library.showConnectionOnUpgrade get()=hasPreviewArchive && !prefs.contains("server") && !prefs.contains("boundServer")

data class FormerLibrary(val draft:JSONObject?,val entries:List<Entry>,val originals:List<Entry>,val pendingJob:Boolean)

fun Library.readFormerLibrary():FormerLibrary{
    check(hasPreviewArchive)
    val old=ctx.getSharedPreferences("studio",Context.MODE_PRIVATE)
    val draft=old.getString("draftLocal",null)?.let{runCatching{JSONObject(it)}.getOrNull()}
    val records=mutableListOf<Entry>()
    val path=ctx.getDatabasePath(OLD_DB)
    var uncertain=old.contains("unconfirmedPcJob")
    if(path.isFile){
        SQLiteDatabase.openDatabase(path.path,null,SQLiteDatabase.OPEN_READONLY).use{raw->
            val active=if(raw.version>=3)" WHERE state='live'" else ""
            raw.rawQuery("SELECT k,payload FROM entries"+active+" ORDER BY rowid DESC",null).use{cursor->
                while(cursor.moveToNext()){
                    val key=cursor.getString(0)
                    val data=runCatching{JSONObject(cursor.getString(1))}.getOrNull()?:continue
                    records.add(Entry(key,data))
                }
            }
            if(raw.version>=4)raw.rawQuery("SELECT 1 FROM queue WHERE status IN ('waiting','rendering','uncertain') LIMIT 1",null).use{
                if(it.moveToFirst())uncertain=true
            }
        }
    }
    val originals=Library(ctx,"").use{archive->
        records.filter{it.kind=="image" && runCatching{archive.file(it.id).isFile}.getOrDefault(false)}
    }
    return FormerLibrary(draft,records,originals,uncertain)
}

