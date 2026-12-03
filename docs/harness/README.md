# Motor do harness: fusão Claude Code + Hermes, em Kotlin

Este diretório documenta o motor novo do módulo "Terminal e ferramentas". O desenho aprovado está em
https://ailoverdev.viktor.page/fusao-claude-hermes-harness. A divisão é por responsabilidade:
- **do Claude Code:** loop com motivo de parada, ordem de permissão deny → ask → modo, e a regra de nunca fingir sucesso;
- **do Hermes:** registro de ferramentas com validação, memória limitada, sessão durável e registro de evidência.

Nada de código proprietário nem runtime de desktop foi embutido: o CLI do Claude Code e o Python do Hermes **não** estão no APK.
Este motor reimplementa as ideias documentadas, em Kotlin.

## Onde fica

| Item | Valor |
|---|---|
| Módulo Gradle | `:harness-engine` (pasta `harness-engine/`) |
| Tipo | Kotlin JVM puro: sem Android, sem dependências de terceiros, só `kotlin-stdlib` |
| Pacote | `dev.openport.harness.engine` |
| Kotlin | plugin `org.jetbrains.kotlin.jvm` 2.1.0, `apiVersion`/`languageVersion` 2.0, JVM 17, `explicitApi()` |
| Testes | `./gradlew :harness-engine:test` (JUnit 4, rodam no CI no mesmo passo do build Android) |

A UI e o chat original **não** foram alterados neste trabalho. A UI Compose (outro branch) liga o motor depois; o chat
original do APK continua com o motor dele.

## Contrato público (F1)

Tudo é bloqueante. Chame fora da main thread, por exemplo com `Dispatchers.IO`.

```kotlin
val host = HarnessToolHost(
    ToolHostConfig(
        workspaceRoot = pastaDoProjeto,
        stateDir = File(filesDir, "harness-engine"), // privado: spill e plano; ferramentas não alcançam
        mode = PermissionMode.ASK,                     // padrão
        capabilities = ToolHostConfig.DEFAULT_CAPABILITIES, // READ, PLAN_STATE, WORKSPACE_WRITE
    ),
    approvals = ApprovalGateway { req -> dialogo(req) },  // Permitir uma vez / nesta sessão / Negar
    events = EngineEventSink { ev -> transcript(ev) },
    shell = prootShellRunner,      // obrigatório para "bash"; só aparece se SHELL estiver nas capacidades
    fetcher = JvmWebFetcher(),     // "webfetch" (NETWORK)
    delegate = exploreDelegate,    // "task" (DELEGATION); o filho usa outro host com READ_ONLY
)
val tools = host.definitions()                       // nome, descrição, classe de efeito, schema JSON
val result = host.execute(ToolCall(id, name, argsJson), cancelSignal)
mandarAoModelo(result.toModelJson())                 // envelope {id,tool,status,output,exit,durationMs,truncated,ref,error}
host.closeSession()                                  // aprovações "nesta sessão" expiram
```

| Tipo | Papel |
|---|---|
| `PermissionMode` | `PLAN` (nenhum efeito), `ASK` (padrão), `ACCEPT_EDITS` (edições sem perguntar; shell e rede perguntam). Não existe modo "pular tudo". |
| `EffectClass` | `READ`, `PLAN_STATE`, `WORKSPACE_WRITE`, `SHELL`, `NETWORK`, `DELEGATION`. A política avalia a classe, não o nome. |
| `ToolResult` / `ToolStatus` | Envelope único: `ok`, `erro`, `negado`, `cancelado`, `timeout`, com `errorCode` estável (`invalid_arguments`, `conflict`, `outside_workspace`, `denied_before`, `plan_mode`, `capability_disabled`, `user_denied`, `nonzero_exit`…). |
| `ApprovalGateway` | Implementado pela UI. Exceção, `null` ou mais de `approvalTimeoutMs` (120 s) contam como **negação**. Ao estourar o tempo, o motor emite `EngineEvent.ApprovalTimedOut` para a UI fechar o diálogo. |
| `EngineEventSink` | `ToolStarted`, `PolicyDecided`, `ToolFinished`, `ApprovalTimedOut`, `Status`. |
| `ShellRunner` | O app injeta a implementação Android/PRoot. `JvmShellRunner` existe para testes e desktop. |
| `WebFetcher` | `JvmWebFetcher`: só HTTPS público, sem redirecionamento automático (cada salto é rechecado), 256 KiB. |
| `TaskDelegate` | Subagente. O motor não roda filhos na F1, só despacha. |
| `RunKernel`, `EventStore`, `SqlDriver`, `ModelClient`, `ChatMessage` (F2) | Loop persistido, log SQLite, retomada (`reconcile()`) e migração do `session-v1`. Detalhes em `F2.md`. |
| `RunState`, `RunReport`, `Usage`, `Evidence`, `EngineEvent.RunFinished` (F3) | Estados finais com texto distinto, relatório honesto, uso por execução/conversa/dia, teto de orçamento. Detalhes em `F3.md`. |

### Como ligar no app (para a UI)

```groovy
implementation(project(':harness-engine'))
```

O APK original já embarca um kotlin-stdlib (ofuscado por R8), e `scripts/build_original.py` recusa classes duplicadas no
DEX extra. Resolver isso é tarefa da integração da UI (branch `fix/compose-harness-ui`). O motor não exige nada além do
stdlib e não usa coroutines.

## Ferramentas

Os nomes são os mesmos do harness atual. Todas têm schema estrito (`additionalProperties: false`) e classe de efeito.

| Ferramenta | Efeito | Observações |
|---|---|---|
| `read` | leitura | Arquivo com linhas numeradas e `[sha256=…]`, ou pasta. Com `ref`, pagina a saída completa de uma ferramenta truncada. |
| `glob`, `grep` | leitura | Até 200 resultados. Não seguem symlinks. |
| `write` | escrita-workspace | Precondição de versão. Sobrescrever arquivo existente exige leitura antes (`read_required`). |
| `edit` | escrita-workspace | Trecho exato e único. `expectedHash` opcional; o executor usa o da última leitura. |
| `patch` | escrita-workspace | Até 20 trocas em vários arquivos, atômico: ou todas entram, ou nenhuma. |
| `todowrite`, `todoread` | plano | Gravado em `stateDir`, fora do workspace. |
| `bash` | shell | Até 90 s. Exit ≠ 0 vira `erro` com `exit`. Tempo esgotado vira `timeout`; cancelar vira `cancelado`. |
| `webfetch` | rede | Deny fixo para http, localhost, IPs privados, link-local, CGNAT, `.local`, credenciais na URL e portas ≠ 443. |
| `task` | delegação | Só despacha para o `TaskDelegate` do app. |

## Ordem da política (`PolicyEngine`)

1. **Validação do schema.** Argumento inválido nunca chega ao handler nem à aprovação.
2. **Capacidade.** Ferramenta desligada → `negado/capability_disabled`. Separamos "disponível" de "aprovada", como no Claude Code.
3. **Deny fixo**, na preparação e sem efeito: caminho fora da raiz (com symlinks resolvidos), estado privado do motor e rede não pública.
4. **Negado antes.** Repetir os mesmos argumentos, ou alterar por outra ferramenta um caminho cuja escrita foi negada, é bloqueado.
   - Para o `bash` isso é **heurística**: o comando cita o caminho e tem um construtor de escrita.
   - Como diz a política de segurança do Hermes, só o isolamento do SO é fronteira, e PRoot não é sandbox.
5. **Modo.**
6. **Aprovação "nesta sessão"** guardada por `sha256(ferramenta + argumentos canônicos)`.
7. **Pergunta ao usuário**, com falha fechada.

## Status das fases

| Fase | Status | PR |
|---|---|---|
| F0 base de testes | **Implementada.** Fixtures de ferramentas (F1); provedor falso roteirizado, injetor de falhas nos 6 pontos e roteiros determinísticos (F2). | PR #4 + PR da F2 |
| F1 contrato e política | **Implementada e testada na JVM.** Ainda não ligada à UI nem validada em aparelho. | ver `F1.md` |
| F2 eventos SQLite e retomada | **Implementada e testada na JVM** (SQLite real via JDBC). Adaptador Android documentado, não validado em aparelho. | ver `F2.md` |
| F3 estados finais, evidência e custo | **Implementada e testada na JVM.** Aparelho pendente. | ver `F3.md` |
| F4 contexto, memória e skills | Pendente | — |
| F5 subagentes paralelos | Pendente | — |
| F6 hooks e `patch` com hooks | Pendente (o `patch` atômico básico já está na F1) | — |
| F7 MCP por HTTP | Pendente | — |
| F8 workers com escrita | Pendente | — |

**A fusão não está completa.** F0 a F3 (todas as fases P0) estão entregues na JVM; F4 a F8 estão pendentes, e nada foi validado em aparelho.
