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

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun guardados(c: Context): List<Item> =
        ler(try { JSONArray(prefs(c).getString("itens", "[]")) } catch (e: Exception) { null })

    private fun guardar(c: Context, itens: List<Item>) {
        prefs(c).edit().putString("itens", paraJson(itens)).putStringSet("agendados", itens.map { it.id }.toSet()).apply()
    }

    /** Lista nova da pagina: troca todos os alarmes por estes. */
    @Synchronized
    fun substituir(c: Context, novos: List<Item>) {
        val agora = System.currentTimeMillis()
        val futuros = novos.filter { it.at > agora }
        val antigos = prefs(c).getStringSet("agendados", emptySet()) ?: emptySet()
        val ids = futuros.map { it.id }.toSet()
        antigos.filter { it !in ids }.forEach { cancelar(c, it) }
        futuros.forEach { agendar(c, it) }
        guardar(c, futuros)
    }

    /** Depois de reiniciar, mudar o horario ou atualizar o app: agenda de novo o que esta guardado. */
    @Synchronized
    fun reagendar(c: Context) {
        val (futuros, perdidos) = separar(guardados(c), System.currentTimeMillis())
        futuros.forEach { agendar(c, it) }
        perdidos.forEach { mostrar(c, it, perdido = true) }
        guardar(c, futuros)
    }

    /** Alarme tocou: avisa e tira o item da lista. */
    @Synchronized
    fun disparou(c: Context, id: String) {
        val lista = guardados(c)
        val item = lista.firstOrNull { it.id == id } ?: return
        mostrar(c, item, perdido = System.currentTimeMillis() - item.at > 5 * 60_000L)
        guardar(c, lista.filter { it.id != id })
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
