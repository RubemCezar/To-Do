package br.com.tarefas.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Hora de um lembrete: mostra o aviso. */
class AlarmeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment ?: return
        Lembretes.disparou(context, id)
    }
}
