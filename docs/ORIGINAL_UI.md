# UI original compilada + módulo adicional

## Por que o visual mudou antes

Nos PRs #1/#2 eu substituí a UI Compose original por uma reconstrução Java/Views e um redesign, em vez de manter a interface do APK.

Isso não foi recuperação do Kotlin original. JADX encontrou métodos que não conseguiu
reconstituir e o código legível foi escrito manualmente a partir dos contratos
recuperados. Os binários/assets vieram do APK, mas a interface dos PRs anteriores não.

## O que esta correção executa

O launcher volta a ser **`dev.openport.mobile.MainActivity` do próprio APK 0.8.0**.
Suas telas, fontes, textos, ícones e Compose/Material3 vêm do DEX original, não de
uma implementação visual Kotlin/Java nova. Nenhuma migração Compose foi feita.

`python3 scripts/build_original.py`:

1. Confere SHA256 do APK original na raiz e do apktool 2.11.1 baixado.
2. Decodifica o APK completo, incluindo seus **2.807 arquivos smali**.
3. Acrescenta somente duas chamadas em dois arquivos originais:
   - `dev/openport/mobile/MainActivity.smali`, após `super.onCreate`: fornece a
     Activity ao bridge por `WeakReference`.
   - `m1/d1.smali`, após a linha Ambiente Linux do drawer: chama o próprio
     composable de linha original `m1/e1.b(...)` para mostrar **Terminal e ferramentas**.
     Passa também o estado ocupado e o callback original que fecha o menu.
4. Reassembla com apktool. O DEX original é reassemblado com esses hooks, portanto
   **não é byte-idêntico**; os outros 2.805 smali não são alterados pelo script.
5. Acrescenta os DEX gerados do módulo #2, agora em `dev.openport.harness`, e duas
   declarações privadas no manifest (Activity + receiver). O launcher/receivers
   e a política de backup originais continuam.
6. Reinsere **byte a byte** todos os recursos binários originais, `resources.arsc`,
   assets e bibliotecas nativas (28 entradas). Acrescenta apenas o prompt harness
   e a licença Apache do módulo. IDs públicos originais são mantidos pelo apktool.
7. Rejeita classes DEX duplicadas e stubs originais indevidamente empacotados;
   alinha, assina com chave **debug**, verifica assinatura e grava `provenance.json`.
   O APK de instrumentação é reassinado com a mesma chave, e os certificados
   SHA256 são comparados: não dependemos de qual debug keystore o AGP escolhe no CI.

`original-api/` contém apenas quatro descritores Java **compileOnly**, para ligar
contra `A1.a`, `G.p`, `m1.E` e `m1.e1`. Eles nunca entram no APK. Não são uma cópia
das bibliotecas, nem outra implementação Compose.

O APK continua sendo a fonte binária das telas originais: **não obtivemos o
repositório Kotlin pré-ofuscação**. O build é reproduzível por receita e hashes de
entrada; não se promete APK byte-idêntico (assinatura debug e ferramentas alteram
metadados/ordenação). A versão alvo dos hooks é exatamente a 0.8.0; um APK diferente
faz o build falhar em vez de aplicar patches às cegas.

## Fronteira aprovada

- O chat original continua com seu próprio loop `m1/d.d(String,A1/e,A1/c)`, transporte
  `m1/d.c(m1/a)`, parser `m1/d.b(JSONObject)` e registro no construtor `m1/d`.
- O original já tinha read/write/edit/patch/glob/grep/todowrite/task e bash opcional.
  Não atribuímos esses recursos originais ao PR #2.
- **Terminal e ferramentas** abre o módulo #2 completo, com console Android/Alpine,
  chat avançado, status, read/edit/write/grep/glob/bash/todo/webfetch, Explore,
  aprovação, arquivos, importação de arquivo e exportação ZIP. Voltar retorna à
  tela original. O item recusa abrir enquanto o agente original estiver ocupado.
- As duas interfaces compartilham somente a pasta privada `files/project`.
  Sessão (`harness-session-v1.json`), conexão (`harness-connection`), instalação
  Alpine (`harness-alpine-rootfs`) e staging do módulo são separados dos originais.
  Configuração de provedor deve ser feita separadamente em cada interface.
- Não há injeção do loop #2 no chat original, sincronização de histórico/provedores
  ou migração automática do histórico da versão reconstruída. É uma extensão,
  não uma alegação de integração invisível. A UI avançada continua identificável
  como módulo separado; não substitui nenhuma tela original.

## Build e uso

```sh
# JDK17; ANDROID_HOME aponta para SDK com plataforma35/build-tools35
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 scripts/build_original.py
```

Instale **`build/outputs/apk/restore-look/opencode-original-harness-debug.apk`**,
que é o artefato `opencode-mobile-debug` do workflow. O APK de `app/build/...` é
apenas o estágio aditivo, não a entrega final. A chave debug difere da assinatura
do 0.8.0; instalar por cima pode exigir desinstalar, **apagando dados**. Faça backup
antes. Não há chave de assinatura release disponível.

O CI compila/testa/linta o módulo, verifica os hooks, assina o host e executa um
teste Android real em emulador API28. `OriginalUiTest` usa uma conexão UiAutomation
única e espera eventos/idle, sem reutilizar XML antigo. Percorre as cinco telas
originais, abre o módulo, digita/executa `echo ORIGINAL_HOST_OK` no console e exige
stdout real; Voltar deve retornar aos arquivos originais. Screenshots do teste
ficam no artefato `original-ui-emulator-proof`.

## Provas e limites

`docs/validation/restore-look/` contém capturas **reais** do APK original e do
patch no mesmo emulador x86_64 Android9/API28, 1080×1920, densidade420. Execução local
via TCG (sem KVM); não são HTML, mockups nem renderizações de layouts recriados.
Home, provedores, Linux e arquivos devem manter a composição original; no menu
há intencionalmente a nova entrada. Capturas do terminal não têm equivalente na
versão original. O relógio da barra de sistema pode variar.

Não testado: aparelho físico, provedores pagos/rede autenticada, Termux externo,
TalkBack/fonte ampliada/rotação, todas as ABIs, suporte a páginas16KiB e o PRoot
nativo em aparelho. Terminal continua sem PTY/ANSI/TUI; Explore é sequencial e
somente leitura. PRoot não é sandbox de segurança; chaves ficam em preferências
privadas, sem Keystore adicional. Licenças originais preservadas; a proveniência
das fontes/patches exatos dos binários GPL ainda precisa revisão do mantenedor.

## Console integrado à tela Linux

Detalhes do hook nativo, execução, limites e provas reais: [ORIGINAL_LINUX_CONSOLE.md](ORIGINAL_LINUX_CONSOLE.md).
