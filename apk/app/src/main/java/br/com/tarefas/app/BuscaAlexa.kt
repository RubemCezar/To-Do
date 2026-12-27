package br.com.tarefas.app

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Com o app fechado: a cada ~15 min (minimo do Android) abre o site escondido com "#fundo".
 * A pagina SO LE a fila da Alexa e devolve os lembretes, para o alarme ser agendado mesmo que o app
 * nao tenha sido aberto. A tarefa continua sendo importada (e confirmada) quando o app abre.
 * Assim o texto falado e interpretado num lugar so: na pagina.
 */
class BuscaAlexa(contexto: Context, params: WorkerParameters) : CoroutineWorker(contexto, params) {

    private class Resposta(val ligado: Boolean, val itens: List<Lembretes.Item>)

    override suspend fun doWork(): Result {
        val app = applicationContext
        if (!Ponte.suportada() || !Lembretes.podeNotificar(app)) return Result.success()
        val resposta = try {
            withContext(Dispatchers.Main) { perguntar(app) }
        } catch (e: Exception) {
            Log.w(TAG, "Busca em segundo plano falhou", e)
            null
        }
        // sem resposta (sem rede, pagina fora do ar): mantem o que ja estava agendado
        if (resposta != null) Lembretes.substituirFundo(app, resposta.itens, resposta.ligado)
        return Result.success()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun perguntar(app: Context): Resposta? {
        val fim = CompletableDeferred<Resposta?>()
        val web = WebView(app)
        try {
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true // o mesmo localStorage do app
            web.settings.allowFileAccess = false
            WebViewCompat.addWebMessageListener(web, Ponte.NOME, setOf(App.ORIGEM_SITE)) { _, mensagem, _, principal, _ ->
                val json = try { JSONObject(mensagem.data.orEmpty()) } catch (e: Exception) { null }
                if (principal && json != null) when (json.optString("t")) {
                    "fundo" -> fim.complete(Resposta(json.optBoolean("ligado"), Lembretes.ler(json.optJSONArray("itens"))))
                    "falhou" -> fim.complete(null)
                }
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    !request.url.toString().startsWith(App.URL_SITE)

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) fim.complete(null)
                }
            }
            web.loadUrl(App.URL_SITE + "#fundo")
            return withTimeoutOrNull(60_000L) { fim.await() }
        } finally {
            web.destroy()
        }
    }

    companion object {
        private const val TAG = "BuscaAlexa"

        fun agendar(contexto: Context) {
            val pedido = PeriodicWorkRequestBuilder<BuscaAlexa>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(contexto).enqueueUniquePeriodicWork("alexa", ExistingPeriodicWorkPolicy.KEEP, pedido)
        }
    }
}
