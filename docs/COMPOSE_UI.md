# Interface adicional em Kotlin + Compose

## Causa do bug

O menu original abria nossa `WorkbenchActivity.java`, que ainda desenhava terminal e ferramentas com Android Views e o tema antigo.

## O que muda

- O item original “Terminal e ferramentas” continua sendo desenhado pelo código compilado do APK 0.8.0, mas agora abre `WorkbenchActivity.kt`, com Jetpack Compose + Material 3.
- Toda a produção Java que escrevemos em `app/src/main/java/dev/openport/harness` foi removida, inclusive a Activity-base duplicada. Não existe Activity de demonstração nem caminho de fallback para a tela antiga. Java de testes, stubs `compileOnly` do ABI original e bibliotecas de terceiros não são a camada de produção removida.
- Terminal, Chat, Arquivos, Plano, Conexão e diálogos usam a mesma família visual original. `OriginalTheme.kt` registra os ARGB de `m1/e1`, serif/sans/mono do original e a geometria dos ícones. Não alteramos as telas originais para fazê-las parecer novas.
- O host original continua executando seu próprio chat/configuração/Linux/arquivos em smali/DEX. Não recuperamos o Kotlin original. Apenas os dois hooks já aprovados são reaplicados; 2.807 arquivos smali são comparados e só os mesmos dois podem mudar.
- Integração **F1**, dependente da PR #4: `:harness-engine` fornece ferramentas, schemas, política, hash de edição e aprovação. O adaptador Android implementa provider, shell cancelável e filhos read-only. F2/F3 não fazem parte desta PR.
- Filhos recebem contexto novo, apenas read/glob/grep, no máximo três por sessão e oito rodadas cada. Aprovação é explícita por ação/sessão, expira e fecha negando. O chat original não passa por esse motor.

## Isolamento do runtime e recursos

O Compose do host foi reduzido/ofuscado por R8; juntar outro AndroidX sem isolamento gera colisões de descritores e referências a APIs que não existem no host.

`scripts/relocate_addon.py` realoca **somente** o AndroidX adicional para `openport.*` (e `android.support` para `portapp.support`). A cópia adicional da biblioteca JNI de paths acompanha essa mudança; a biblioteca original é preservada. Mantemos DEX 038/minSdk 26 para instruções usadas pelo novo runtime. O build rejeita descritores duplicados e vazamento dos stubs.

Os IDs da tabela de recursos reduzida original também diferem dos IDs R do novo Material 3. Por isso o build embute um arquivo **somente de recursos** em `assets/harness-resources.apk`: manifesto, `resources.arsc` e `res/` do build adicional, sem DEX, rootfs ou prompts. `HarnessResourceContext` usa a API pública `getResourcesForApplication` sobre esse arquivo privado, com nome por SHA-256. Apenas a Activity adicional usa esses recursos/tema; prompts e Alpine continuam vindo dos assets do host. Não usamos APIs ocultas e não mesclamos nem reescrevemos a tabela original.

A instrumentação também alinha suas referências AndroidX às dependências realocadas, mantendo `androidx.test` como entrypoint. Sem isso o runner falhava em `androidx.tracing.Trace` antes de executar testes.

## Dados e limites

Pasta `files/project`, preferências `harness-connection`, sessão `harness-session-v1.json`, rootfs e históricos de filhos mantêm os mesmos caminhos. `todo.json` é copiado/validado para `harness-engine/todos.json` apenas se ainda não existir; nunca apagamos o legado nem sobrescrevemos um plano novo.

Terminal continua sendo shell persistente orientado a linhas, sem PTY/ANSI/TUI ou serviço em segundo plano. PRoot não é sandbox de segurança. Não testamos aparelho físico, API paga, Termux instalado nem execução PRoot em todas as ABIs. Os testes de rootfs extraem os três arquivos Alpine reais. Não há chave de assinatura de produção: os artefatos CI são debug e a atualização exige certificado compatível.

## Reprodução e verificação

JDK 17, Android SDK 35/build-tools 35.0.0:

```sh
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest :harness-engine:test
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 scripts/build_original.py
```

Instalar **o host final**, não o APK intermediário do Gradle:

```sh
adb install -r build/outputs/apk/restore-look/opencode-original-harness-debug.apk
adb install -r build/outputs/apk/restore-look/harness-ui-test.apk
timeout 300 adb shell am instrument -w -r dev.openport.mobile.test/androidx.test.runner.AndroidJUnitRunner
```

O teste percorre o menu real, abre terminal, preenche o campo e executa `echo ORIGINAL_HOST_OK`, verifica stdout (não só o comando ecoado), percorre Conexão/Chat/editor/plano, volta para o chat original e abre configuração/Linux/arquivos originais. Captura o display Android real via UiAutomation. Não são mockups ou renderizações HTML.

Evidências ficam em `docs/validation/compose-ui/`: `before-*` = master `3608fc8`, com o bug da tela Java; `after/patched-*` = novo build, mesmo AVD API 28 x86_64, Pixel 2, 1080×1920, densidade 420. O 0.8.0 não tinha a tela adicional; as comparações reais 0.8.0/host preservado da rodada anterior continuam em `docs/validation/restore-look/`.

Resultado local: 45 testes JVM sem falhas, sete guardas Python, lint e assinatura v2/v3 aprovados; instrumentação `OK (1 test)` incluindo cancelamento dos diálogos do chat/editor. Chat original, configuração original e retorno por Back têm zero pixels diferentes na região `(0,64)-(1080,1794)`, excluindo relógio/status bar e navegação do sistema.

Também foi feita atualização real via `adb install -r`, do host debug da master para o novo host, sem desinstalar/limpar dados. Fixtures sintéticas de arquivo da pasta, sessão, preferências e plano legado mantiveram os hashes; o plano legado foi copiado e preservado. A instrumentação passou novamente após a atualização. Ver `upgrade-preservation.json`; isso não substitui teste de migração com dados reais em aparelho físico.
