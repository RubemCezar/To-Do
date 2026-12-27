package br.com.tarefas.app

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class LembretesTest {
    @Test fun leValidaEOrdena() {
        val j = JSONArray("""[
            {"id":"b","at":2000,"titulo":"Dois","texto":"Agora · 10:00"},
            {"id":"a","at":1000,"titulo":"  Um  ","texto":""},
            {"id":"","at":5,"titulo":"sem id"},
            {"id":"c","at":0,"titulo":"sem hora"},
            {"id":"a","at":3000,"titulo":"repetido"},
            {"id":"d","at":4000,"titulo":""}
        ]""")
        val l = Lembretes.ler(j)
        assertEquals(listOf("a", "b", "d"), l.map { it.id })
        assertEquals("Um", l[0].titulo)
        assertEquals("Lembrete", l[2].titulo)
    }

    @Test fun limiteDeItens() {
        val j = JSONArray()
        for (i in 0 until 500) j.put(org.json.JSONObject().put("id", "t$i").put("at", 1000L + i).put("titulo", "x"))
        assertEquals(Lembretes.MAX_ITENS, Lembretes.ler(j).size)
    }

    @Test fun idaEVoltaJson() {
        val l = listOf(Lembretes.Item("x", 123, "Título", "Em 10 min · 09:00"))
        assertEquals(l, Lembretes.ler(JSONArray(Lembretes.paraJson(l))))
    }

    @Test fun separaFuturosPerdidosEVelhos() {
        val agora = 100 * 3600_000L
        val l = listOf(
            Lembretes.Item("futuro", agora + 1, "f", ""),
            Lembretes.Item("perdido", agora - 3600_000L, "p", ""),
            Lembretes.Item("velho", agora - 13 * 3600_000L, "v", ""),
        )
        val (fut, perd) = Lembretes.separar(l, agora)
        assertEquals(listOf("futuro"), fut.map { it.id })
        assertEquals(listOf("perdido"), perd.map { it.id })
    }

    @Test fun unirPrefereAPaginaESomaOQueEhNovo() {
        val pagina = listOf(Lembretes.Item("alexa:1", 500, "editada", ""))
        val fundo = listOf(Lembretes.Item("alexa:1", 100, "antiga", ""), Lembretes.Item("alexa:2", 200, "nova", ""))
        val u = Lembretes.unir(pagina, fundo)
        assertEquals(listOf("alexa:2", "alexa:1"), u.map { it.id })
        assertEquals("editada", u[1].titulo)
    }

    @Test fun listaNulaOuVazia() {
        assertEquals(0, Lembretes.ler(null).size)
        assertEquals(0, Lembretes.ler(JSONArray()).size)
    }
}
