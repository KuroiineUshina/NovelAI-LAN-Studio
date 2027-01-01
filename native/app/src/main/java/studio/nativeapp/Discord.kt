package studio.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

private val allowedHook=Regex("""https://(discord\.com|canary\.discord\.com|ptb\.discord\.com|discordapp\.com)(?::443)?/api(?:/v\d+)?/webhooks/(\d{17,20})/([a-zA-Z0-9_.-]{20,})/?""")
fun hookUrl(raw:String):String{
    val m=allowedHook.matchEntire(raw.trim())
    requireNotNull(m){"Discord에서 복사한 HTTPS 웹훅 주소를 입력하세요"}
    return "https://discord.com/api/webhooks/"+m.groupValues[2]+"/"+m.groupValues[3]
}
fun Library.hooks():Map<String,String>{
    val map=JSONObject(prefs.getString("localHooks","{}")!!)
    return map.keys().asSequence().associateWith{map.text(it)}
}
fun Library.saveHook(id:String,title:String,url:String){
    val names=JSONObject(hooks())
    val key="hook_"+id
    require(title.isNotBlank() && title.length<=80)
    require(hooks().none{it.key!=id && it.value.equals(title.trim(),true)}){"같은 이름의 대상이 있어요"}
    if(url.isNotBlank())vault.put(key,hookUrl(url))
    else check(names.has(id)){"주소가 필요해요"}
    check(prefs.edit().putString("localHooks",names.put(id,title.trim()).toString()).commit())
}
fun Library.deleteHook(id:String){
    vault.put("hook_"+id,"")
    check(prefs.edit().putString("localHooks",JSONObject(hooks()-id).toString()).commit())
}
internal fun discordBody(e:Entry,image:ByteArray,includeTags:Boolean,includeMeta:Boolean,boundary:String):ByteArray{
    require(image.size in 1..10*1024*1024){"Discord 전송은 10MB 이하만 지원해요"}
    val parts=ByteArrayOutputStream()
    val attachments=JSONArray()
    val payload=JSONObject().put("allowed_mentions",JSONObject().put("parse",JSONArray()).put("replied_user",false))
    if(includeTags && e.tags().isNotEmpty())payload.put("content",e.tags().joinToString(" "){"#"+it}.take(2000))
    fun write(s:String){parts.write(s.toByteArray())}
    fun file(name:String,contentType:String,data:ByteArray){
        val i=attachments.length()
        attachments.put(JSONObject().put("id",i).put("filename",name))
        write("--"+boundary+"\r\nContent-Disposition: form-data; name=\"files["+i+"]\"; filename=\""+name+"\"\r\n")
        write("Content-Type: "+contentType+"\r\n\r\n")
        parts.write(data)
        write("\r\n")
    }
    val filename=(if(e.data.optBoolean("nsfw"))"SPOILER_" else "")+"novelai-"+e.id
    file(filename+e.suffix(),e.mime(),image)
    if(includeMeta)file(filename+"-metadata.json","application/json; charset=utf-8",e.publicMetadata().toString(2).toByteArray())
    write("--"+boundary+"\r\nContent-Disposition: form-data; name=\"payload_json\"\r\n\r\n")
    write(payload.put("attachments",attachments).toString())
    write("\r\n--"+boundary+"--\r\n")
    return parts.toByteArray()
}

fun Library.sendDiscord(e:Entry,id:String,pc:Boolean,tags:Boolean,metadata:Boolean):String{
    compare(e)
    if(pc){
        check(e.rev.isNotEmpty() && e.op.isEmpty() && e.conflict.isEmpty()){"먼저 PC와 동기화하세요"}
        val result=currentPeer().json("/api/images/"+e.id+"/discord",JSONObject()
            .put("webhook_id",id).put("include_tags",tags).put("include_metadata",metadata))
        check(result.optBoolean("sent"))
    }else{
        val boundary=uid()
        val address=hookUrl(vault.get("hook_"+id))
        val body=discordBody(e,file(e.id).readBytes(),tags,metadata,boundary)
        val c=URL(address+"?wait=true").openConnection() as HttpURLConnection
        try{
            c.instanceFollowRedirects=false
            c.connectTimeout=6000
            c.readTimeout=60000
            c.requestMethod="POST"
            c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary)
            c.setFixedLengthStreamingMode(body.size)
            c.doOutput=true
            c.outputStream.use{it.write(body)}
            check(c.responseCode in 200..299){"Discord 응답 HTTP "+c.responseCode}
        }finally{c.disconnect()}
    }
    return "Discord에 전송했어요"
}

@Composable fun DiscordDialog(s:Studio,e:Entry,close:()->Unit){
    var pc by remember{mutableStateOf(false)}
    var targets by remember{mutableStateOf(s.db.hooks())}
    var selected by remember{mutableStateOf("")}
    var tags by remember{mutableStateOf(true)}
    var metadata by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf(false)}
    AlertDialog(onDismissRequest=close,title={Text("Discord 보내기")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(!confirm){
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    TextButton({pc=false;targets=s.db.hooks();selected=""},enabled=!s.busy){Text("이 기기")}
                    TextButton({
                        selected="";pc=true;targets=emptyMap()
                        s.task{
                            targets=s.db.currentPeer().json("/api/webhooks").array("items").objects().associate{it.getString("id") to it.getString("name")}
                            "PC 대상 "+targets.size+"개"
                        }
                    },enabled=!s.busy && e.rev!="" && e.op.isEmpty()){Text("PC 목록 받기")}
                }
                Note(if(pc)"PC의 웹훅" else "이 기기의 웹훅")
                if(targets.isEmpty())Note("등록된 대상이 없어요. 설정에서 웹훅을 추가하거나 동기화 후 PC 목록을 받으세요.")
                for((id,name) in targets)FilterChip(selected==id,{selected=id},{Text(name)})
                Toggle("태그 포함",tags){tags=it}
                Toggle("설정 JSON 첨부",metadata){metadata=it}
                if(s.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(pc)Note(s.message)
            }else{
                Text((if(pc)"PC" else "이 기기")+"의 "+targets[selected]+"에 원본 1장을 전송할까요?")
                Text("태그 "+(if(tags)"포함" else "제외")+"  /  JSON "+(if(metadata)"포함" else "제외"))
                Note("JSON을 꺼도 원본 이미지에는 생성 정보가 포함될 수 있어요. 전송 후에는 되돌리기 어려워요.")
            }
        }
    },confirmButton={TextButton({
        if(confirm){close();s.task{s.db.sendDiscord(e,selected,pc,tags,metadata)}}
        else confirm=true
    },enabled=!s.busy && selected in targets && (pc||s.db.file(e.id).isFile)){Text(if(confirm)"지금 전송" else "내용 확인")}},
        dismissButton={TextButton({if(confirm)confirm=false else close()}){Text("취소")}})
}

@Composable fun DiscordSettings(s:Studio){
    var targets by remember{mutableStateOf(s.db.hooks())}
    var id by remember{mutableStateOf("")}
    var name by remember{mutableStateOf("")}
    var url by remember{mutableStateOf("")}
    var remove by remember{mutableStateOf(false)}
    fun reset(){id="";name="";url="";targets=s.db.hooks()}
    Note("주소는 이 기기에 암호화해 저장해요. PC에 등록한 대상은 전송 직전에 이름만 받아올 수 있어요.")
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        FilterChip(id=="",{reset()},{Text("새 대상")})
        for((k,v) in targets)FilterChip(id==k,{id=k;name=v;url=""},{Text(v)})
    }
    Field("대상 이름",name){name=it}
    OutlinedTextField(url,{url=it},label={Text(if(id=="")"웹훅 주소" else "변경할 주소만 입력")},
        modifier=Modifier.fillMaxWidth(),singleLine=true,visualTransformation=PasswordVisualTransformation())
    Row{
        Button({
            val next=id.ifEmpty{uid()}
            val raw=url
            url=""
            s.task{s.db.saveHook(next,name,raw);reset();"웹훅 저장 완료"}
        },enabled=!s.busy && name.isNotBlank() && (id!="" || url.isNotBlank()),colors=actionColors()){Text("저장")}
        if(id!="")TextButton({remove=true},enabled=!s.busy){Text("삭제")}
    }
    if(remove)AlertDialog(onDismissRequest={remove=false},title={Text("이 기기에서 "+targets[id]+" 삭제")},
        confirmButton={TextButton({remove=false;s.task{s.db.deleteHook(id);reset();"웹훅을 삭제했어요"}}){Text("삭제")}},
        dismissButton={TextButton({remove=false}){Text("취소")}})
}
