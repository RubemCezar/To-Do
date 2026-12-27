package br.com.tarefas.app

import android.content.ContentValues
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Ponte pagina <-> app (objeto window.TarefasPonte, so para o site do app e so no frame principal).
 *  pagina -> app  {t:"pronto"}
 *                 {t:"lembretes", ligado, itens:[{id,at,titulo,texto}]}   lista inteira dos lembretes futuros
 *                 {t:"permissao"}                                  pede a permissao de notificacao
 *                 {t:"arquivo", nome, mime, b64}                   (gerada pelo app ao baixar um blob:)
 *  app -> pagina  {t:"permissao", ok:true|false}
 */
object Ponte {
    const val NOME = "TarefasPonte"
    private const val TAG = "Ponte"
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var proxy: JavaScriptReplyProxy? = null

    /** Quem pede a permissao de notificacao ao Android (a tela); responde pelo callback. */
    @Volatile var pedirPermissao: (((Boolean) -> Unit) -> Unit)? = null

    fun suportada(): Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)

    fun instalar(webView: WebView, contexto: Context) {
        val app = contexto.applicationContext
        WebViewCompat.addWebMessageListener(webView, NOME, setOf(App.ORIGEM_SITE)) { _, mensagem: WebMessageCompat, _, ehFramePrincipal, resposta ->
            if (!ehFramePrincipal) return@addWebMessageListener
            val json = try { JSONObject(mensagem.data ?: return@addWebMessageListener) } catch (e: Exception) { return@addWebMessageListener }
            when (json.optString("t")) {
                "pronto" -> proxy = resposta
                "lembretes" -> {
                    val itens = Lembretes.ler(json.optJSONArray("itens"))
                    val ligado = json.optBoolean("ligado", true)
                    Thread { Lembretes.substituir(app, itens, ligado) }.start()
                }
                "permissao" -> {
                    proxy = resposta
                    main.post {
                        val pedir = pedirPermissao
                        if (pedir == null) responderPermissao(Lembretes.podeNotificar(app))
                        else pedir { ok -> responderPermissao(ok) }
                    }
                }
                "arquivo" -> salvarArquivo(app, json)
            }
        }
    }

    private fun responderPermissao(ok: Boolean) {
        val p = proxy ?: return
        main.post { try { p.postMessage("""{"t":"permissao","ok":$ok}""") } catch (e: Exception) { proxy = null } }
    }

    fun desligar() { proxy = null; pedirPermissao = null }

    /** Backup exportado pela pagina (blob:) -> pasta Downloads. */
    private fun salvarArquivo(contexto: Context, json: JSONObject) {
        try {
            val bytes = Base64.decode(json.getString("b64"), Base64.DEFAULT)
            val nome = json.optString("nome").replace(Regex("""[^\w.\-]"""), "_").take(80).ifBlank { "tarefas-backup.json" }
            val valores = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, nome)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = contexto.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores) ?: error("sem uri")
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            main.post { Toast.makeText(contexto, "Salvo em Downloads: $nome", Toast.LENGTH_LONG).show() }
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao salvar arquivo", e)
            main.post { Toast.makeText(contexto, "Não consegui salvar o arquivo.", Toast.LENGTH_LONG).show() }
        }
    }

    /** JS injetado quando o WebView tenta baixar um blob: (o WebView nao baixa blob sozinho). */
    fun jsBaixarBlob(url: String, nome: String): String {
        val u = JSONObject.quote(url)
        val n = JSONObject.quote(nome)
        return """
            (async()=>{try{
              const r=await fetch($u); const b=await r.blob(); const fr=new FileReader();
              fr.onloadend=()=>$NOME.postMessage(JSON.stringify({t:"arquivo",nome:$n,mime:b.type,b64:String(fr.result).split(",")[1]}));
              fr.readAsDataURL(b);
            }catch(e){console.log("blob falhou "+e);}})();
        """.trimIndent()
    }
}
