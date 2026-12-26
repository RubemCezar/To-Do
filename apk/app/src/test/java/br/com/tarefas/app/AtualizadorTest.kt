package br.com.tarefas.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AtualizadorTest {
    private fun rel(tag: String, nome: String = "tarefas.apk", url: String = "https://github.com/RubemCezar/To-Do/releases/download/$tag/tarefas.apk", draft: Boolean = false) =
        """{"tag_name":"$tag","draft":$draft,"prerelease":false,"assets":[{"name":"$nome","browser_download_url":"$url","size":1234}]}"""

    @Test fun escolheAMaisNova() {
        val json = "[" + listOf(rel("apk-v3"), rel("apk-v5"), rel("apk-v4")).joinToString(",") + "]"
        assertEquals(5L, Atualizador.escolher(json, 2)!!.codigo)
    }

    @Test fun ignoraVelhaOutroRepoOutroNomeRascunho() {
        assertNull(Atualizador.escolher("[" + rel("apk-v2") + "]", 2))
        assertNull(Atualizador.escolher("[" + rel("apk-v9", url = "https://github.com/outro/repo/releases/download/x/tarefas.apk") + "]", 1))
        assertNull(Atualizador.escolher("[" + rel("apk-v9", nome = "outro.apk") + "]", 1))
        assertNull(Atualizador.escolher("[" + rel("apk-v9", draft = true) + "]", 1))
        assertNull(Atualizador.escolher("[" + rel("casca-v9") + "]", 1))
        assertNull(Atualizador.escolher("lixo", 1))
    }
}
