package studio.nativeapp

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

fun uid()=UUID.randomUUID().toString()
interface DeviceSecrets {
    fun get(id:String):String
    fun put(id:String,value:String)
}

class Vault(context:Context,private val keySource:(()->SecretKey)?=null):DeviceSecrets {
    private val prefs=context.getSharedPreferences("vault",0)
    private fun cipher()=Cipher.getInstance("AES/GCM/NoPadding")
    private fun key():SecretKey=keySource?.invoke()?:synchronized(Vault::class.java){
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        store.getKey("studio",null) as? SecretKey ?: KeyGenerator.getInstance("AES","AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder("studio",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    fun contains(id:String)=prefs.contains(id)
    override fun put(id:String,value:String) {
        synchronized(Vault::class.java){
            val before=prefs.getString(id,null)
            try{
                if(value.isBlank()){
                    check(prefs.edit().remove(id).commit() && !contains(id))
                }else{
                    val c=cipher()
                    c.init(Cipher.ENCRYPT_MODE,key())
                    c.updateAAD(id.toByteArray())
                    val encoded=Base64.encodeToString(c.iv+c.doFinal(value.toByteArray()),Base64.NO_WRAP)
                    check(prefs.edit().putString(id,encoded).commit())
                    check(get(id)==value){"저장한 값을 다시 읽을 수 없어요"}
                }
            }catch(e:Exception){
                // A failed replacement must not silently discard a working credential.
                if(prefs.getString(id,null)!=before)prefs.edit().putString(id,before).commit()
                throw e
            }
        }
    }
    fun forgetConnections() {
        val edit=prefs.edit()
        for(name in prefs.all.keys)if(name.startsWith("device_"))edit.remove(name)
        check(edit.commit()){"PC 승인 정보를 지우지 못했어요"}
    }
    override fun get(id:String):String {
        val encoded=prefs.getString(id,null)?:return ""
        val b=Base64.decode(encoded,Base64.NO_WRAP)
        val c=cipher()
        c.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,b,0,12))
        c.updateAAD(id.toByteArray())
        return String(c.doFinal(b,12,b.size-12))
    }
}

data class Entry(val key:String,val data:JSONObject,val rev:String="",val op:String="",val conflict:String="",val remote:String="",
    val state:String="live",val control:String="") {
    val live get()=state=="live"
    val meta get()=if(control.isEmpty())JSONObject() else JSONObject(control)
    val uploadHold get()=if(live && control.isNotEmpty())meta.text("uploadHold") else ""
    val pending get()=op.isNotEmpty() && conflict.isEmpty() && state!="localTrash"
    val id get()=key.substringAfter('/')
    val kind get()=key.substringBefore('/')
    val name get()=data.optString("name",data.optString("prompt"))
}

class Library(val ctx:Context,val scope:String=primaryScope(ctx),val vault:Vault=Vault(ctx),
              val novelApi:(String)->NovelTransport=::NovelHttp):SQLiteOpenHelper(ctx,scope+"native-v1.db",null,5) {
    val prefs=openStudioPreferences(ctx,scope)
    val drafts by lazy {DraftStore(this)}
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE entries(k TEXT PRIMARY KEY, payload TEXT, rev TEXT, op TEXT, conflict TEXT, remote TEXT)")
        onUpgrade(db,1,5)
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
        if(old<4){
            db.execSQL("""CREATE TABLE queue(id TEXT PRIMARY KEY, payload TEXT NOT NULL, status TEXT NOT NULL,
                planned INTEGER NOT NULL, completed INTEGER NOT NULL DEFAULT 0, images INTEGER NOT NULL DEFAULT 0,
                cancelled INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL, detail TEXT NOT NULL DEFAULT '')""")
        }
        if(old<3){
            db.execSQL("ALTER TABLE entries ADD COLUMN state TEXT NOT NULL DEFAULT 'live'")
            db.execSQL("ALTER TABLE entries ADD COLUMN control TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE TABLE checkpoints(k TEXT PRIMARY KEY,v TEXT NOT NULL)")
            db.execSQL("CREATE INDEX entry_ops ON entries(op,state)")
            db.execSQL("UPDATE entries SET state='expired', conflict='' WHERE conflict='PC에서 삭제됨' AND op=''")
        }
        if(old<5){
            db.execSQL("CREATE TABLE inflight AS SELECT * FROM entries WHERE 0")
            db.execSQL("CREATE UNIQUE INDEX inflight_key ON inflight(k)")
        }
    }
    fun inFlight(key:String):Entry?=readableDatabase.rawQuery("SELECT * FROM inflight WHERE k=?",arrayOf(key))
        .use{if(it.moveToFirst())read(it) else null}
    fun startSend(e:Entry){
        writableDatabase.execSQL("INSERT INTO inflight SELECT * FROM entries WHERE k=? AND op=?",arrayOf(e.key,e.op))
    }
    fun completeSend(e:Entry){
        writableDatabase.delete("inflight","k=? AND op=?",arrayOf(e.key,e.op))
    }
    fun setting(key:String):String?=readableDatabase.rawQuery("SELECT v FROM checkpoints WHERE k=?",arrayOf(key))
        .use{if(it.moveToFirst())it.getString(0) else null}
    fun store(key:String,value:String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO checkpoints VALUES(?,?)",arrayOf(key,value))
    }
    private fun read(c:android.database.Cursor)=Entry(c.getString(0),JSONObject(c.getString(1)),
        c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7))
    fun find(key:String)=readableDatabase.rawQuery("SELECT * FROM entries WHERE k=?",arrayOf(key))
        .use{if(it.moveToFirst())read(it) else null}
    fun forget(key:String){writableDatabase.delete("entries","k=?",arrayOf(key))}
    fun compare(e:Entry){
        val cur=find(e.key)
        check((cur==null && e.live && e.rev=="" && e.op=="") || (cur!=null && cur.rev==e.rev && cur.op==e.op &&
            cur.state==e.state && cur.control==e.control && cur.conflict==e.conflict && cur.remote==e.remote)){"항목이 바뀌었습니다. 다시 열어 주세요"}
    }
    private fun rows(where:String)=readableDatabase.rawQuery("SELECT * FROM entries "+where+" ORDER BY rowid DESC",null).use { c ->
        buildList{while(c.moveToNext())add(read(c))}
    }
    fun list()=rows("")
    fun localChanges()=rows("WHERE op<>'' AND conflict='' AND state<>'localTrash' AND (state<>'live' OR control='')")
    fun expirableImages()=rows("WHERE k GLOB 'image/*' AND op='' AND rev<>'' AND conflict='' AND state='live'")
    fun put(e:Entry) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO entries VALUES(?,?,?,?,?,?,?,?)",
            arrayOf(e.key,e.data.toString(),e.rev,e.op,e.conflict,e.remote,e.state,e.control))
    }
    fun transaction(block:()->Unit) {
        val db=writableDatabase
        db.beginTransaction()
        try {block();db.setTransactionSuccessful()} finally {db.endTransaction()}
    }
    fun file(id:String):File {
        UUID.fromString(id)
        return File(root,scope+id+".png")
    }
    fun currentPeer():Peer {
        val host=checkNotNull(prefs.getString("host",null)){"동기화에서 먼저 PC를 연결해 주세요"}
        val peer=Peer(host,this)
        val id=peer.identify(false)
        check(id!=null && id==prefs.getString("server",null)){"연결된 PC 확인 필요"}
        return peer
    }
    /** Library identity outlives credentials. Never replay pending writes into a different collection. */
    internal fun bind(address:String,identity:String)=synchronized(syncLock){
        val bound=prefs.getString("boundServer",null)?:prefs.getString("server",null)
        check(bound==null || bound==identity){"다른 보관함이에요. 전에 연결한 PC 보관함을 선택하세요"}
        check(prefs.edit().remove("pairingHost").putString("boundServer",identity)
            .putString("server",identity).putString("host",address).commit())
    }
    fun disconnect()=synchronized(syncLock){
        val edit=prefs.edit().putBoolean("auto",false)
        prefs.getString("server",null)?.let{edit.putString("boundServer",it)}
        // Keep the local drafts, journal, unsent edits, and any unresolved job receipt.
        for(k in listOf("host","address","server","pairingHost","lastSync","lastResult","missing"))edit.remove(k)
        check(edit.commit())
        vault.forgetConnections()
    }
    fun connect(address:String,request:Boolean=false,automatic:Boolean=false):String=synchronized(syncLock){
        if(automatic && (!prefs.getBoolean("auto",false) || prefs.getString("host",null)!=address))
            return@synchronized "자동 동기화를 멈췄어요"
        val peer=Peer(address,this)
        val identity=peer.identify(request)
        if(identity==null){
            prefs.edit().putString("pairingHost",address).apply()
            return@synchronized "PC 설정에서 기기 승인을 기다리고 있어요"
        }
        bind(address,identity)
        if(request)return@synchronized "이미 승인된 기기예요. 지금 동기화를 눌러 주세요"
        replicate(peer,identity,downloadLimit())
    }
}
fun JSONArray.strings()=(0 until length()).map{getString(it)}.toSet()

class PeerError(val status:Int):IllegalStateException(when(status){
    401->"PC에서 이 기기를 다시 승인해 주세요"
    403->"PC에서 사용할 수 있는 기능인지 확인하세요"
    429->"PC 요청이 너무 빨라요. 잠시 후 다시 시도해 주세요"
    else->"PC 응답 HTTP "+status
})
class ApprovalRequired(detail:String):IllegalStateException(detail)

private fun HttpURLConnection.requirePeerResponse(){
    val status=responseCode
    if(status in 200..299)return
    // Consume small error bodies. Do not show HTML, credentials or remote diagnostics in the UI.
    runCatching{errorStream?.limited(16*1024)}
    throw PeerError(status)
}

interface RemoteLibrary {
    fun uploadAsset(file:File,source:String?=null):String=error("파일 전송을 지원하지 않는 연결이에요")
    fun json(path:String,obj:JSONObject?=null,method:String=if(obj==null)"GET" else "POST"):JSONObject
    fun upload(server:String,e:Entry,file:File)
    fun download(id:String,dest:File)
    fun preview(server:String,id:String,dest:File):Unit=error("PC에서 미리보기를 지원하지 않아요")
}

class Peer(val address:String,val lib:Library,
    private val device:DeviceSecrets=lib.vault,
    private val endpoint:(String)->URL={path->URL("http://"+address+path)}):RemoteLibrary {
    private var cookie=""
    init {
        val ip=address.substringBefore(':').split('.').map{it.toIntOrNull()?:-1}
        require(address.matches(Regex("[0-9.]+:[0-9]{1,5}")) && address.substringAfter(':').toInt() in 1..65535 &&
            ip.size==4 && ip.all{it in 0..255} && address.substringBefore(':')==ip.joinToString(".") &&
            privateAddress(ip))
            {"사설 IP와 포트를 입력하세요"}
    }
    private fun call(path:String,body:ByteArray?,type:String,method:String):ByteArray{
        val c=endpoint(path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout=5000
            c.readTimeout=30000
            c.instanceFollowRedirects=false
            c.requestMethod=method
            if(cookie.isNotEmpty())c.setRequestProperty("Cookie",cookie)
            if(body!=null){
                c.doOutput=true
                c.setRequestProperty("Content-Type",type)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use{it.write(body)}
            }
            c.requirePeerResponse()
            c.getHeaderField("Set-Cookie")?.let{cookie=it.substringBefore(';')}
            return c.inputStream.limited(12*1024*1024)
        } finally {c.disconnect()}
    }
    override fun json(path:String,obj:JSONObject?,method:String)=
        JSONObject(String(call(path,obj?.toString()?.toByteArray(),"application/json",method)))
    fun identify(request:Boolean):String? {
        require(address.substringAfter(':')==STUDIO_PORT){"본서버 주소의 포트는 8787이에요"}
        val tag="device_"+address
        var credentials=device.get(tag)
        if(credentials.isEmpty()){
            require(request){"먼저 PC에 승인을 요청하세요"}
            credentials=JSONObject().put("device_id",uid()).put("pairing_secret",(uid()+uid()).replace("-","")).toString()
            device.put(tag,credentials)
        }
        val body=JSONObject(credentials)
        if(request){
            val displayName=if(lib.ctx.packageName==PROMOTED_ID)"랜스튜디오 1.1" else "랜스튜디오 Native"
            val reply=json("/api/device-auth/request",body.copyJson().put("display_name",displayName))
            if(reply.text("status")!="approved")return null
        }
        val poll=try{json("/api/device-auth/poll",body)}catch(e:PeerError){
            if(e.status==404)throw ApprovalRequired("PC에 승인 기록이 없어요. 다시 승인을 요청하세요")
            throw e
        }
        when(poll.optString("status")){
            "pending"->return null
            "approved"->Unit
            "expired"->throw ApprovalRequired("승인 시간이 지났어요. PC에 다시 승인을 요청하세요")
            else->throw ApprovalRequired("PC 승인이 취소됐어요. 다시 승인을 요청하세요")
        }
        val info=json("/api/native/identity")
        check(info.optInt("version")>=3){"PC에서 동기화를 지원하는 랜스튜디오 서버를 실행하세요"}
        return info.getString("server")
    }
    override fun upload(server:String,e:Entry,file:File){
        val checksum=file.inputStream().fileDigest()
        val ack=postFile("/api/native/image",file,mapOf("server_id" to server,"checksum" to checksum,
            "image_id" to e.id,"metadata" to e.data.getJSONObject("request").toString()))
        check(ack.getString("id")==e.id && ack.text("checksum")==checksum){"PC에 저장된 원본을 대조하지 못했어요"}
    }
    override fun uploadAsset(file:File,source:String?):String{
        val checksum=file.inputStream().fileDigest()
        val server=lib.prefs.getString("server",null)?:error("연결된 PC가 없어요")
        val fields=mutableMapOf("server_id" to server,"checksum" to checksum)
        if(source!=null)fields["source_asset_id"]=source
        val res=postFile(if(source==null)"/api/native/inputs" else "/api/native/masks",file,fields)
        check(res.text("checksum")==checksum){"PC에 저장된 편집 원본을 대조하지 못했어요"}
        return java.util.UUID.fromString(res.getString("id")).toString()
    }
    private fun postFile(path:String,file:File,fields:Map<String,String>):JSONObject{
        val boundary=uid()
        val head=buildString{
            for((k,v) in fields){
                append("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+k+"\"\r\n\r\n"+v+"\r\n")
            }
            append("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"image.png\"\r\nContent-Type: image/png\r\n\r\n")
        }
        val prefix=head.toByteArray()
        val suffix=("\r\n--"+boundary+"--\r\n").toByteArray()
        check(file.isFile && file.length() in 1..20L*1024*1024){"전송할 이미지 크기 확인"}
        val c=endpoint(path).openConnection() as HttpURLConnection
        try{
            c.requestMethod="POST"
            c.instanceFollowRedirects=false
            c.doOutput=true
            c.readTimeout=90000
            c.connectTimeout=5000
            c.setFixedLengthStreamingMode(prefix.size+file.length()+suffix.size)
            c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary)
            c.setRequestProperty("Cookie",cookie)
            c.outputStream.use{stream->
                stream.write(prefix)
                file.inputStream().use{it.copyTo(stream,65536)}
                stream.write(suffix)
            }
            c.requirePeerResponse()
            return JSONObject(String(c.inputStream.limited(256*1024)))
        }finally{c.disconnect()}
    }
    fun inputThumbnail(id:String):ByteArray=call("/api/assets/"+UUID.fromString(id)+"/thumbnail",null,"","GET")
    fun downloadInput(id:String,dest:File){
        fetchOriginal(endpoint("/api/assets/"+UUID.fromString(id)+"/content?integrity=true"),cookie,dest,true)
    }
    override fun preview(server:String,id:String,dest:File){
        fetchOriginal(endpoint("/api/native/previews/"+UUID.fromString(id)+"?server_id="+UUID.fromString(server)),
            cookie,dest,true,2L*1024*1024)
    }
    override fun download(id:String,dest:File){
        fetchOriginal(endpoint("/api/images/"+id+"/download?integrity=true"),cookie,dest,true)
    }
}

fun mergeEntry(k:String,old:Entry?,row:JSONObject?,reason:String,ack:Set<String>,uploaded:Set<String>):Entry? {
    if(old!=null && reason.isNotEmpty())
        return old.copy(conflict=reason,remote=row?.toString()?:"")
    if(old!=null && old.op!="" && old.op !in ack && k !in uploaded)
        return if(old.conflict.isEmpty()) old else old.copy(remote=row?.toString()?:"")
    if(row!=null)return Entry(k,row.getJSONObject("data"),row.getString("rev"))
    return old?.copy(conflict="PC에서 삭제됨",remote="",op="")
}

fun Entry.tags()=data.optJSONArray("tags")?.strings()?:emptySet()
fun tagNames(text:String)=text.split(',').map{it.trim().replace(Regex("\\s+")," ")}
    .filter{it.isNotEmpty()}.distinctBy{it.lowercase()}

fun galleryEdit(e:Entry,labels:List<String>,favorite:Boolean):Entry {
    val d=JSONObject(e.data.toString())
    if(!d.has("tagBase"))d.put("tagBase",JSONArray(e.tags()))
    if(favorite!=e.data.optBoolean("favorite")){
        d.put("favoriteEdited",true)
        d.put("favorite_at",if(favorite)java.time.Instant.now().toString() else JSONObject.NULL)
        d.put("expires",if(favorite)JSONObject.NULL else java.time.Instant.now().plusSeconds(604800).toString())
    }
    d.put("tags",JSONArray(labels)).put("favorite",favorite)
    return e.copy(data=d,op=uid())
}

fun tagChange(e:Entry,server:String):JSONObject? {
    val base=e.data.optJSONArray("tagBase")?.strings()?.associateBy{it.lowercase()}?:return null
    val current=e.tags().associateBy{it.lowercase()}
    if(current.keys==base.keys)return null
    return JSONObject().put("server",server).put("op",e.op)
        .put("add",JSONArray((current-base.keys).values.toList().sorted()))
        .put("remove",JSONArray((base-current.keys).values.toList().sorted()))
}
