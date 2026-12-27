# To-Do

App de lista de tarefas (PWA): limpo, offline e instalável no Android e no iPhone.

**Site:** https://rubemcezar.github.io/To-Do/

## Funcionalidades
- Visões **Hoje** (com progresso do dia), **Em breve** e **Todas**, mais listas coloridas
- **Adição rápida em português:** `estudar civil amanhã !alta #Faculdade`, `academia toda segunda`, `prova 20/12`
- Tarefas que **se repetem** (todo dia, semana ou mês)
- **Subtarefas**, notas, prioridade e data em cada tarefa
- **Calendário** mensal com pontos nos dias que têm tarefas
- **Horário e lembretes** (`reunião às 15h30`), com notificação enquanto o app está aberto ou ao abrir
- **Alexa** (em configuração): dizer uma tarefa para a Alexa e ela aparecer no app — ver `alexa/`
- Busca, desfazer ao concluir ou excluir, backup (exportar e importar)
- **Gestos:** deslizar para a direita conclui, para a esquerda exclui; segurar seleciona várias
- **Atrasadas:** botão "Mover para hoje"
- **Backup:** armazenamento persistente e lembrete quando o último backup tem mais de 30 dias
- Modo escuro automático; funciona offline; dados salvos no próprio aparelho

## Como instalar
- **Android (Chrome):** menu ⋮ → "Adicionar à tela inicial" / "Instalar app"
- **iPhone (Safari):** Compartilhar → "Adicionar à Tela de Início"

## App Android (APK)

A pasta `apk/` tem o app Android: ele abre este site e agenda os lembretes no próprio celular, para tocarem na hora mesmo com o app fechado (e depois de reiniciar o celular).

- O GitHub Actions (`.github/workflows/apk.yml`) monta o APK a cada mudança em `apk/` e publica numa Release `apk-v<N>` com o arquivo `tarefas.apk`.
- Com o app fechado, a cada ~15 minutos (o Android pode atrasar para economizar bateria) ele confere o que a Alexa anotou e já agenda os lembretes. A tarefa entra na lista quando o app é aberto. Precisa da Alexa conectada **no app** e das notificações ligadas.
- O app confere as Releases ao abrir e mostra o botão **Atualizar versão**.
- Assinatura: um único segredo do repositório, `APK_SENHA`. Na primeira vez o Actions cria a chave do app e guarda-a cifrada com essa senha em `apk/chave.enc`. Não apague nem troque o segredo, senão o celular não aceita mais atualizações (seria preciso desinstalar e instalar de novo).
- As tarefas do app ficam separadas das do Chrome: para passar, exporte o backup no Chrome e importe no app.
