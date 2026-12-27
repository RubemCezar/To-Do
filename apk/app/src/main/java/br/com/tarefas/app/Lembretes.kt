package br.com.tarefas.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lembretes agendados no proprio Android, para tocarem com o app fechado.
 * A pagina manda a lista inteira de lembretes futuros ({t:"lembretes", itens:[{id,at,titulo,texto}]});
 * a lista fica guardada e cada item vira um alarme. Ao tocar, o item sai da lista.
 */
object Lembretes {
    data class Item(val id: String, val at: Long, val titulo: String, val texto: String)

    const val CANAL = "lembretes"
    private const val PREFS = "lembretes"
    const val MAX_ITENS = 300
    /** Lembrete que passou com o celular desligado: ainda avisa se tiver menos de 12 h. */
    const val JANELA_PERDIDO_MS = 12 * 3600_000L

    /** Le e valida a lista vinda da pagina (ou guardada). Itens invalidos sao ignorados. */
    fun ler(json: JSONArray?): List<Item> {
        if (json == null) return emptyList()
        val vistos = HashSet<String>()
        val out = ArrayList<Item>()
        for (i in 0 until json.length()) {
            val o = json.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val at = o.optLong("at", 0L)
            if (id.isEmpty() || id.length > 80 || at <= 0L || !vistos.add(id)) continue
            val titulo = o.optString("titulo").trim().take(200).ifEmpty { "Lembrete" }
            out += Item(id, at, titulo, o.optString("texto").trim().take(200))
        }
        return out.sortedBy { it.at }.take(MAX_ITENS)
    }

    fun paraJson(itens: List<Item>): String = JSONArray().apply {
        itens.forEach { put(JSONObject().put("id", it.id).put("at", it.at).put("titulo", it.titulo).put("texto", it.texto)) }
    }.toString()

    /** Separa o que agendar, o que avisar agora (perdido ha pouco) e o que descartar. */
    fun separar(itens: List<Item>, agora: Long): Pair<List<Item>, List<Item>> {
        val futuros = itens.filter { it.at > agora }
        val perdidos = itens.filter { it.at <= agora && agora - it.at < JANELA_PERDIDO_MS }
        return futuros to perdidos
    }

    /** A lista da pagina manda; a do segundo plano so acrescenta o que a pagina ainda nao conhece. */
    fun unir(pagina: List<Item>, fundo: List<Item>): List<Item> {
        val ids = pagina.map { it.id }.toSet()
        return (pagina + fundo.filter { it.id !in ids }).sortedBy { it.at }
    }

    /** Marca de "ja avisei este lembrete neste horario". */
    fun marca(item: Item) = "${item.id}@${item.at}"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun lista(c: Context, chave: String): List<Item> =
        ler(try { JSONArray(prefs(c).getString(chave, "[]")) } catch (e: Exception) { null })

    private fun avisados(c: Context): Set<String> = prefs(c).getStringSet("avisados", emptySet()) ?: emptySet()

    /** Avisa uma unica vez; guarda so as marcas das ultimas 12 h (depois disso o item nao volta mais). */
    private fun avisar(c: Context, item: Item, perdido: Boolean) {
        val antes = avisados(c)
        if (marca(item) in antes) return
        mostrar(c, item, perdido)
        val limite = System.currentTimeMillis() - JANELA_PERDIDO_MS
        val novas = antes.filter { (it.substringAfterLast('@').toLongOrNull() ?: 0L) > limite }.toSet() + marca(item)
        prefs(c).edit().putStringSet("avisados", novas).apply()
    }

    /** Troca os alarmes pelos destas duas listas e guarda tudo. */
    private fun aplicar(c: Context, pagina: List<Item>, fundo: List<Item>) {
        val ativos = unir(pagina, fundo)
        val ids = ativos.map { it.id }.toSet()
        val antigos = prefs(c).getStringSet("agendados", emptySet()) ?: emptySet()
        antigos.filter { it !in ids }.forEach { cancelar(c, it) }
        ativos.forEach { agendar(c, it) }
        prefs(c).edit().putString("itens", paraJson(pagina)).putString("fundo", paraJson(fundo))
            .putStringSet("agendados", ids).apply()
    }

    /** Lista nova da pagina (app aberto). [ligado] = lembretes ligados no menu. */
    @Synchronized
    fun substituir(c: Context, novos: List<Item>, ligado: Boolean) {
        val futuros = novos.filter { it.at > System.currentTimeMillis() }
        val ids = novos.map { it.id }.toSet()
        aplicar(c, futuros, if (ligado) lista(c, "fundo").filter { it.id !in ids } else emptyList())
    }

    /** Lembretes do que a Alexa anotou e a pagina ainda nao importou (busca com o app fechado). */
    @Synchronized
    fun substituirFundo(c: Context, novos: List<Item>, ligado: Boolean) {
        val pagina = lista(c, "itens")
        val conhecidos = pagina.map { it.id }.toSet()
        val (futuros, perdidos) = separar(
            if (ligado) novos.filter { it.id !in conhecidos } else emptyList(), System.currentTimeMillis())
        perdidos.forEach { avisar(c, it, perdido = true) } // passou da hora entre uma busca e outra
        aplicar(c, pagina, futuros)
    }

    /** Depois de reiniciar, mudar o horario ou atualizar o app: agenda de novo o que esta guardado. */
    @Synchronized
    fun reagendar(c: Context) {
        val agora = System.currentTimeMillis()
        val (pagina, perdidosPagina) = separar(lista(c, "itens"), agora)
        val (fundo, perdidosFundo) = separar(lista(c, "fundo"), agora)
        unir(perdidosPagina, perdidosFundo).forEach { avisar(c, it, perdido = true) }
        aplicar(c, pagina, fundo)
    }

    /** Alarme tocou: avisa e tira o item das listas. */
    @Synchronized
    fun disparou(c: Context, id: String) {
        val pagina = lista(c, "itens")
        val fundo = lista(c, "fundo")
        val item = unir(pagina, fundo).firstOrNull { it.id == id } ?: return
        avisar(c, item, perdido = System.currentTimeMillis() - item.at > 5 * 60_000L)
        aplicar(c, pagina.filter { it.id != id }, fundo.filter { it.id != id })
    }

    private fun intentAlarme(c: Context, id: String) =
        Intent(c, AlarmeReceiver::class.java).setData(Uri.parse("tarefas://lembrete/" + Uri.encode(id)))

    private fun agendar(c: Context, item: Item) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(c, 0, intentAlarme(c, item.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val exato = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (exato) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
        }
    }

    private fun cancelar(c: Context, id: String) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(c, 0, intentAlarme(c, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: return
        am.cancel(pi)
        pi.cancel()
    }

    fun podeNotificar(c: Context): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(c).areNotificationsEnabled()

    fun criarCanal(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CANAL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CANAL, c.getString(R.string.canal_lembretes), NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Avisos dos lembretes das tarefas"
                enableVibration(true)
            },
        )
    }

    @SuppressLint("MissingPermission") // conferido em podeNotificar()
    private fun mostrar(c: Context, item: Item, perdido: Boolean) {
        if (!podeNotificar(c)) return
        criarCanal(c)
        val abrir = PendingIntent.getActivity(c, 0,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val texto = if (perdido) "Lembrete perdido · " + item.texto.substringAfter(" · ", item.texto) else item.texto
        val n = NotificationCompat.Builder(c, CANAL)
            .setSmallIcon(R.drawable.ic_notificacao)
            .setColor(ContextCompat.getColor(c, R.color.icone_notificacao))
            .setContentTitle(item.titulo)
            .setContentText(texto)
            .setWhen(item.at)
            .setShowWhen(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(abrir)
            .build()
        try { NotificationManagerCompat.from(c).notify(item.id.hashCode(), n) } catch (e: SecurityException) { }
    }
}
