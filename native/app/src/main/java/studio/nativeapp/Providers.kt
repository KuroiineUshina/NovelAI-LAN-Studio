package studio.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

enum class Provider(val label:String, val url:String) {
    GPT("GPT","https://api.openai.com/v1/chat/completions"),
    Claude("Claude","https://api.anthropic.com/v1/messages"),
    Gemini("Gemini","https://generativelanguage.googleapis.com/v1beta/models/"),
    DeepSeek("DeepSeek","https://api.deepseek.com/chat/completions"),
    OpenRouter("OpenRouter","https://openrouter.ai/api/v1/chat/completions"),
    Mistral("Mistral","https://api.mistral.ai/v1/chat/completions");

    fun request(model:String,idea:String):JSONObject {
        require(model.matches(Regex(if(this==OpenRouter)"[A-Za-z0-9_.:-]+/[A-Za-z0-9_.:-]+" else "[A-Za-z0-9_.:-]{1,100}"))){"모델 ID를 입력하세요"}
        require(idea.isNotBlank() && idea.length<=4000){"장면을 1~4,000자로 입력하세요"}
        val instruction="""Write an English NovelAI illustration scene description from the user's idea.
Return only JSON {"positive":"...","negative":"..."}. Focus on pose, expression, location, lighting and composition. No quality or artist tags. Avoid adding ages or character names. Negative describes unwanted features.
Idea: """ + idea.take(4000)
        if(this==Gemini) return JSONObject().put("contents",JSONArray().put(JSONObject().put("parts",
            JSONArray().put(JSONObject().put("text",instruction)))))
        val obj=JSONObject().put("model",model).put("messages", JSONArray().put(
            JSONObject().put("role","user").put("content",instruction)))
        if(this==Claude) obj.put("max_tokens",900)
        return obj
    }

    fun decode(obj:JSONObject):Pair<String,String> {
        fun readText(parts:JSONArray)=parts.objects()
            .filter{!it.optBoolean("thought") && it.text("type","text") in listOf("text","output_text")}
            .joinToString(""){it.text("text")}
        val raw=when(this) {
            Gemini ->readText(obj.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts"))
            Claude ->readText(obj.getJSONArray("content"))
            else -> when(val part=obj.getJSONArray("choices").getJSONObject(0).getJSONObject("message").get("content")){
                is JSONArray->readText(part)
                is String->part
                else->error("본문 없음")
            }
        }
        val start=raw.indexOf('{')
        val end=raw.lastIndexOf('}')
        require(start>=0 && end>start)
        val parsed=JSONObject(raw.substring(start,end+1))
        val positive=(parsed.get("positive") as String).trim()
        val negative=(parsed.get("negative") as String).trim()
        require(positive.length in 1..32000 && negative.length<=32000)
        return positive to negative
    }

    fun suggest(model:String,key:String,idea:String):Pair<String,String> {
        require(key.isNotBlank()){"AI API 키를 먼저 저장하세요"}
        val bytes=request(model,idea).toString().toByteArray()
        val conn=URL(if(this==Gemini) url+model+":generateContent" else url).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.connectTimeout=15000
            conn.readTimeout=90000
            conn.requestMethod="POST"
            conn.doOutput=true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type","application/json")
            when(this) {
                Gemini -> conn.setRequestProperty("x-goog-api-key",key)
                Claude -> {
                    conn.setRequestProperty("x-api-key",key)
                    conn.setRequestProperty("anthropic-version","2023-06-01")
                }
                else -> conn.setRequestProperty("Authorization","Bearer "+key)
            }
            conn.outputStream.use{it.write(bytes)}
            check(conn.responseCode in 200..299){when(conn.responseCode){
                400,404->label+" 모델 ID와 사용 가능 여부를 확인하세요"
                401,403->label+" API 키와 접근 권한을 확인하세요"
                402->label+" API 크레딧을 확인하세요"
                429->label+" 이용 한도와 요청 간격을 확인하세요"
                else->label+" 응답 오류 HTTP "+conn.responseCode
            }}
            val result=String(conn.inputStream.limited(2*1024*1024))
            return runCatching {decode(JSONObject(result))}.getOrElse{error("AI 응답 형식이 달라 초안을 변경하지 않았어요")}
        } finally {conn.disconnect()}
    }
}
