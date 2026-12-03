# Console dentro da tela Linux do APK original

## Causa e escopo

**Causa:** as funções novas estavam numa segunda interface, em vez de dentro das telas compiladas do APK.

Este é somente o passo 1 da integração: um console de comandos **Android sh**, inserido na composição original **Ambiente Linux**. Não cria Activity, abas, tema, layouts XML, recursos visuais nem runtime Compose. O chat, os provedores e o motor originais não foram trocados. Não há ponte ChatGPT.

O entrypoint antigo “Terminal e ferramentas” da master foi preservado nesta etapa para não retirar funções antes de migrá-las. O console novo não o abre nem passa pela WorkbenchActivity. A remoção dessa entrada é uma etapa posterior, não algo que este PR disfarça como concluído.

Instale o artefato final **`opencode-mobile-debug`** do CI, arquivo `build/outputs/apk/restore-look/opencode-original-harness-debug.apk`. `app/build/.../app-debug.apk` é somente o estágio aditivo antigo, **não** a entrega final.

## O que desenha o console

O APK 0.8.0 continua sendo a fonte binária da interface. Seu Kotlin pré-ofuscação não foi recuperado.

`scripts/linux_console_patch.py` insere uma chamada depois do cartão Alpine em `a/a.a(...)`. `scripts/smali/ConsoleUi.smali` e `ConsoleLabel.smali` são glue novo, não cópias de componentes:

| Parte | Código compilado do próprio APK |
|---|---|
| Coluna, scroll, cabeçalho, cartão Alpine | `a/a.a(...)`, inalterados fora de uma chamada |
| Campo de comando | `D/S0.a(...)`, modificador original de largura e label `m1/Z` |
| Executar / cancelar | `D/e1.b(...)` / `D/e1.i(...)` |
| Texto dos controles | `D/Y1.b(...)` |
| Saída, estado, copiar e expandir | `m1/f2.g("bash",...)` |
| Descarte ao sair da tela | `G/d.c(...)` e `G/H` originais |

O composer é o próprio `G/p`; estado e callbacks são `G/c0` e `A1/*`. Stubs em `original-api` são `compileOnly`, nunca empacotados. Retornos usam o Unit original `n1/l`, não o Unit de outro runtime.

`LinuxConsoleAdapter.kt` não renderiza UI: conecta esses estados à execução, agenda atualizações na main thread e cancela ao sair da composição original, ao pôr a Activity em segundo plano ou destruí-la. `ConsoleRunner.kt` é independente de Android/Compose.

Não se pode assumir o ABI de uma biblioteca Compose atual: R8 removeu branches/parâmetros padrão. O primeiro teste real achou um modificador nulo no campo; o glue final passa o modificador compilado original explicitamente. Nenhum componente foi refeito para contornar o problema.

## Execução e segurança

- Execução manual explícita pelo botão, na pasta privada `files/project`. Não é um agente acionando shell sem aprovação.
- `/system/bin/sh`, não GNU Bash; stdout e stderr combinados, código de saída e progresso enquanto trabalha.
- Um comando por vez; entrada desabilitada durante execução; até 8.000 caracteres, 30 segundos e 32.768 caracteres de saída retida. Saída excedente é drenada e marcada como limitada.
- `setsid` cria o grupo, e um PID temporário privado permite cancelar o grupo sem `Process.pid`/reflexão/hidden API. Sem `setsid`, recusa executar. A chamada de cancelamento não bloqueia a main thread.
- Comandos não persistem após recriar a Activity. Não há PTY, stdin interativo, ANSI/TUI, serviço de fundo ou histórico persistente.
- Não é uma sandbox de segurança; comandos manuais têm o UID/permissões do app e podem produzir efeitos fora da pasta. Um comando que deliberadamente se desassocia em outro grupo pode escapar do cancelamento normal.
- A imagem Alpine, PRoot e Termux originais permanecem intactos, mas **este console não os conecta**. O aviso original “Alpine interno ainda não está conectado ao chat” continua verdadeiro.

## Preservação e build

O build continua SHA-pinned ao APK e ao apktool. Dos 2.807 smali originais, muda apenas os dois hooks já existentes na master (`MainActivity`, drawer `m1/d1`) e agora `a/a.smali`. Acrescenta dois glue smali com namespace próprio.

Os 28 recursos/assets/native binários originais permanecem byte a byte. A checagem de descritores agora considera também os dois glue no host reassemblado, rejeita duplicatas e stubs empacotados. O manifest final não ganhou Activity nova nesta mudança.

Kotlin 2.1.0 é usado somente para os adaptadores sem UI. Não há dependência nova de Compose/Material3 nem realocação AndroidX/novo arquivo de recursos para este console.

```sh
ANDROID_HOME=/opt/android ./gradlew --no-daemon \
  testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
python3 -m unittest discover -s scripts -p 'test_*.py' -v
ANDROID_HOME=/opt/android python3 scripts/build_original.py
```

## Provas reais

Emulador x86_64 API28 / Pixel2, 1080×1920, densidade420, TCG sem KVM.

- 24 testes JVM aprovados (18 existentes + 6 do runner): echo, stderr/exit7, progresso/limite de saída, timeout, cancelar grupo e impedir escrita tardia, cancelar antes de iniciar e rejeitar entrada inválida.
- 10 guardas Python; lint, APK, apktool, zipalign, assinaturas v2/v3 e certificado compartilhado host/teste aprovados.
- Instrumentação real: original antes **OK (1 test)**; patch **OK (1 test)**. Campo editado e botões acionados por accessibility, nunca por chamada direta ao adapter.
- Android real no emulador executou echo, erro com exit7, comando de seis segundos com progresso e término, cancelar comando e confirmar grupo encerrado, executar depois de cancelar e cancelar ao navegar para Provedores.
- `adb install -r`, sem desinstalar/limpar dados, preservou fixtures sintéticas de workspace, sessão e preferências.

Before é o **APK original re-assinado com chave debug**, não uma recriação e não o estágio Java. `prepare_original_baseline.py` confirma DEX, manifest e recursos preservados no baseline. Só o APK de instrumentação separado recebe o DEX do estágio para disponibilizar Kotlin ao AndroidX Test; não muda a aplicação fotografada.

O pixel-diff compara a região `(0,64)-(1080,1150)`: cabeçalho, título, descrição e cartão Alpine, sem relógio Android nem console novo. Resultado: **0 pixels diferentes em 1.172.880**. Não é alegação de tela inteira idêntica; o novo bloco desloca a seção experimental/Termux para baixo.

Capturas reais Before/After, echo, erro, progresso, término e cancelamento estão na mídia da PR. Logs, hashes e comparação ficam em `docs/validation/original-linux-console/`; imagens não são versionadas como código.

### Reproduzir o baseline e a atualização

Depois do build:

```sh
ANDROID_HOME=/opt/android python3 scripts/prepare_original_baseline.py
adb install -r build/original-host/baseline/original-debug.apk
adb install -r build/original-host/baseline/original-test.apk
adb shell am instrument -w -r -e baseline true \
  dev.openport.mobile.test/androidx.test.runner.AndroidJUnitRunner
# Guarde before-linux.png antes de instalar o patch.
adb install -r build/outputs/apk/restore-look/opencode-original-harness-debug.apk
adb install -r build/outputs/apk/restore-look/harness-ui-test.apk
adb shell am instrument -w -r -e verifyUpgrade true \
  dev.openport.mobile.test/androidx.test.runner.AndroidJUnitRunner
# PNGs reais: /sdcard/Android/data/dev.openport.mobile/files/original-ui-proof/
uv run --with pillow python scripts/validate_linux_pixels.py \
  before-linux.png after-linux.png pixel-comparison.json
```

O teste de upgrade usa os dois APKs re-assinados com a **mesma chave debug**. Não prova atualização sobre uma instalação assinada pela chave release do autor. Sem essa chave, a instalação existente pode exigir desinstalação/perda de dados; faça backup. Não houve release nem merge nesta rodada.

## Limites

Não testado em aparelho físico, outras ABIs, fonte ampliada/TalkBack/rotação, provedor pago ou execução real Alpine/Termux. O cancelamento foi verificado no grupo normal do shell API28; não é uma promessa contra processos que escapem deliberadamente. Migração total de motor, aprovações no chat e plano original continuam para os próximos passos, não estão incluídos neste console.

### Ajuste do wrapper CI

O primeiro run do CI executou a instrumentação com sucesso (`OK (1 test)`), mas o wrapper falhou em `${PIPESTATUS[0]}` porque android-emulator-runner executa cada linha isoladamente em `/bin/sh`. O wrapper agora vive num único script Bash com `pipefail`, timeout e trap de coleta de evidências. Quatro testes mockados cobrem sucesso, falha JUnit com adb exit0, erro adb e timeout sem mascarar o status. Não muda o APK nem as capturas.
