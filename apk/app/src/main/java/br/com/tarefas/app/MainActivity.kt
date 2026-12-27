package br.com.tarefas.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * App Tarefas: abre o site num WebView. O que o WebView nao faz sozinho e fica aqui:
 *  - lembretes agendados no Android (ver Lembretes e Ponte), com a permissao de notificacao,
 *  - seletor de arquivo (importar backup) e download blob: (exportar backup),
 *  - botao "Atualizar versao" (Releases do GitHub).
 */
class MainActivity : androidx.activity.ComponentActivity() {

    private lateinit var raiz: FrameLayout
    private lateinit var webView: WebView
    private var seletorArquivo: ValueCallback<Array<Uri>>? = null
    private var respostaPermissao: ((Boolean) -> Unit)? = null

    private val escolherArquivo = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val resultado = if (r.resultCode == RESULT_OK)
            WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data) ?: r.data?.data?.let { arrayOf(it) }
        else null
        seletorArquivo?.onReceiveValue(resultado)
        seletorArquivo = null
    }

    private val pedirNotificacao = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        respostaPermissao?.invoke(ok && Lembretes.podeNotificar(this))
        respostaPermissao = null
        if (ok) Thread { Lembretes.reagendar(applicationContext) }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        Lembretes.criarCanal(this)
        BuscaAlexa.agendar(this)

        val fundo = ContextCompat.getColor(this, R.color.fundo)
        raiz = FrameLayout(this).apply { setBackgroundColor(fundo) }
        webView = WebView(this).apply { setBackgroundColor(fundo) }
        raiz.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        faixaAtualizar = Button(this).apply {
            visibility = View.GONE
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#4F46E5"))
            setOnClickListener { baixarAtualizacao() }
        }
        raiz.addView(faixaAtualizar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ALTURA_FAIXA_DP.dp(), Gravity.TOP))
        setContentView(raiz)
        window.decorView.setBackgroundColor(fundo)

        // targetSdk 35 desenha atras das barras do sistema: devolve o espaco delas ao layout.
        ViewCompat.setOnApplyWindowInsetsListener(raiz) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        window.isNavigationBarContrastEnforced = false

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true      // localStorage (tarefas.v1)
            allowFileAccess = false
            setSupportZoom(false)
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        if (Ponte.suportada()) Ponte.instalar(webView, this)
        else Log.e(TAG, "WebView sem WEB_MESSAGE_LISTENER: atualize o Android System WebView")
        Ponte.pedirPermissao = { resposta -> pedirPermissaoNotificacao(resposta) }

        webView.webViewClient = clienteWeb()
        webView.webChromeClient = clienteChrome()
        webView.setDownloadListener { url, _, _, _, _ ->
            if (url.startsWith("blob:")) {
                val nome = "tarefas-backup-" + java.time.LocalDate.now() + ".json"
                webView.evaluateJavascript(Ponte.jsBaixarBlob(url, nome), null)
            } else abrirExterno(Uri.parse(url))
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })

        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) webView.loadUrl(App.URL_SITE)
    }

    private fun pedirPermissaoNotificacao(resposta: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            respostaPermissao?.invoke(false)
            respostaPermissao = resposta
            pedirNotificacao.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else resposta(Lembretes.podeNotificar(this))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        verificarAtualizacao()
    }

    override fun onPause() {
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        Ponte.desligar()
        raiz.removeAllViews()
        webView.destroy()
        super.onDestroy()
    }

    // ---- atualizacao do app (Releases do GitHub) ----

    private lateinit var faixaAtualizar: Button
    private var novaVersao: Atualizador.Versao? = null
    private var ultimaVerificacao = 0L
    private var baixando = false

    private fun Int.dp() = (this * resources.displayMetrics.density).toInt()

    /** Confere (no maximo a cada 30 min) se ha versao nova e mostra a faixa "Atualizar versao". */
    private fun verificarAtualizacao() {
        val agora = System.currentTimeMillis()
        if (baixando || novaVersao != null || agora - ultimaVerificacao < 30 * 60 * 1000L) return
        ultimaVerificacao = agora
        val app = applicationContext
        Thread {
            val v = Atualizador.buscar(app)
            if (v != null) runOnUiThread { if (!isDestroyed) mostrarFaixa(v) }
        }.start()
    }

    private fun mostrarFaixa(v: Atualizador.Versao) {
        novaVersao = v
        faixaAtualizar.text = "Atualizar versão (${v.tag.removePrefix("apk-")})"
        faixaAtualizar.isEnabled = true
        faixaAtualizar.visibility = View.VISIBLE
        (webView.layoutParams as FrameLayout.LayoutParams).topMargin = ALTURA_FAIXA_DP.dp()
        webView.requestLayout()
    }

    private fun baixarAtualizacao() {
        val v = novaVersao ?: return
        if (baixando) return
        baixando = true
        faixaAtualizar.isEnabled = false
        faixaAtualizar.text = "Baixando…"
        val app = applicationContext
        Thread {
            val erro = try { Atualizador.baixarEInstalar(app, v); null } catch (e: Exception) { e.message ?: "erro" }
            runOnUiThread {
                baixando = false
                if (isDestroyed) return@runOnUiThread
                faixaAtualizar.isEnabled = true
                faixaAtualizar.text = if (erro == null) "Atualizar versão (${v.tag.removePrefix("apk-")})"
                else "Falhou ($erro). Tocar para tentar de novo"
            }
        }.start()
    }

    // ---- navegacao ----

    private fun interno(u: Uri): Boolean =
        u.scheme == "https" && u.host == "rubemcezar.github.io" && (u.path ?: "").startsWith("/To-Do")

    private fun abrirExterno(u: Uri) {
        if (u.scheme != "https" && u.scheme != "http" && u.scheme != "mailto") return
        try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: ActivityNotFoundException) { }
    }

    private fun clienteWeb() = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url
            if (u.scheme == "blob" || u.scheme == "about") return false
            if (interno(u)) return false
            abrirExterno(u)
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && request.url.toString().startsWith(App.URL_SITE)) {
                view.loadDataWithBaseURL(
                    null,
                    "<meta name=viewport content='width=device-width'><body style='font-family:sans-serif;padding:24px'>" +
                        "<h2>Sem conexão</h2><p>Abra o Tarefas uma vez com internet para ele funcionar sem conexão depois.</p>" +
                        "<button onclick=\"location.href='${App.URL_SITE}'\" style='padding:12px 20px;font-size:16px'>Tentar de novo</button>",
                    "text/html", "utf-8", null,
                )
            }
        }
    }

    private fun clienteChrome() = object : WebChromeClient() {
        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            seletorArquivo?.onReceiveValue(null)
            seletorArquivo = callback
            return try {
                // Qualquer arquivo: o Android costuma marcar o .json do backup como "desconhecido" e esconde-lo
                // se o filtro for application/json. A pagina confere o conteudo ao importar.
                escolherArquivo.launch(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                )
                true
            } catch (e: ActivityNotFoundException) {
                seletorArquivo = null
                false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            Log.i("TarefasWeb", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
            return true
        }

        override fun onCreateWindow(view: WebView, d: Boolean, u: Boolean, r: Message?) = false
    }

    companion object {
        private const val TAG = "Tarefas"
        private const val ALTURA_FAIXA_DP = 44
    }
}
