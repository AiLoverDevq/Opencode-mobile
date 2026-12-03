# Antes / Depois — APK original executado, não recriado

**Antes:** `OpenCode-Mobile-0.8.0-release.apk` original da raiz, SHA256
`b81d8f81ca3f51c11aed4920f70adee32c84900e660c28bc6113ca819e73e17f`.
**Depois:** host original reassemblado com apktool e dois hooks + DEX aditivo do #2.
Não estamos usando o visual reconstruído do master como referência: a referência
pedida é o próprio APK 0.8.0.

Ambos foram instalados/executados no **mesmo emulador**, Android9/API28 x86_64,
Pixel2, 1080×1920, densidade420, TCG sem KVM. Capturas reais de framebuffer,
sem editar o conteúdo das telas. O relógio variou entre instalações.

| Tela | Antes: original 0.8.0 | Depois: patch |
|---|---|---|
| Inicial | ![Original inicial](original-home.png) | ![Patch inicial](patched-home.png) |
| Menu lateral | ![Original menu](original-drawer.png) | ![Patch menu](patched-drawer.png) |
| Provedores | ![Original provedores](original-providers.png) | ![Patch provedores](patched-providers.png) |
| Ambiente Linux | ![Original Linux](original-linux.png) | ![Patch Linux](patched-linux.png) |
| Arquivos | ![Original arquivos](original-files.png) | ![Patch arquivos](patched-files.png) |

## Comparação objetiva

Na região do app `(0,63)-(1080,1794)`, excluindo as barras do sistema:

- Inicial: **0 pixels diferentes em 1.869.480**.
- Provedores: **0 pixels diferentes em 1.869.480**.
- Ambiente Linux: **0 pixels diferentes em 1.869.480**.
- Arquivos: **0 pixels diferentes em 1.869.480**.
- Menu: alteração intencional de uma linha, **Terminal e ferramentas**; a linha
  usa o próprio composable do APK. Recentes desloca para baixo por causa dela.

Resultado computado por `Pillow.ImageChops.difference` nas PNGs acima, em RGB;
saída bruta em [pixel-comparison.txt](pixel-comparison.txt). O crop é informado,
não há alegação de igualdade do relógio/barras do sistema nem de todos os estados
possíveis do app.

## A extensão abre de verdade

![Terminal Android real do módulo adicional](patched-terminal.png)

O terminal do #2 executou `echo ORIGINAL_HOST_OK` em `/system/bin/sh` e recebeu
stdout real, conferido por instrumentação (não só o eco do comando). A mensagem
do shell sobre ausência de tty é esperada: o console não implementa PTY/ANSI/TUI.
Voltar retornou à tela original de arquivos; a navegação não troca o launcher.

## Testes e provas

- [instrumentation.log](instrumentation.log): **OK (1 test)**, navegação por cinco
  telas originais + entrada da extensão + stdout do shell + retorno à UI original.
- [smoke-result.txt](smoke-result.txt): ambiente e asserções Android.
- [addon-build.log](addon-build.log): build/test/lint do módulo e test APK passaram;
  **18 testes JVM sem falhas, lint sem erros / 6 avisos** (dependências de testes,
  strings sem uso no estágio e textos do extra DEX sem recursos próprios).
- [guard-tests.log](guard-tests.log): **4 testes Python** de hash/âncoras/dex.
- [host-build.log](host-build.log), [provenance.json](provenance.json): 2.807 smali
  originais; exatamente2 alterados por hooks; 28 entradas binárias preservadas;
  nenhuma classe DEX duplicada; APK final com assinatura v2/v3 válida.

Fonte do teste: `app/src/androidTest/java/dev/openport/harness/OriginalUiTest.java`.
A versão final mantém uma conexão UiAutomation e aguarda eventos de acessibilidade;
nenhum XML antigo é reutilizado. Um protótipo anterior via repetidas execuções de
`uiautomator dump` foi descartado porque API28 pode devolver root nulo mantendo
arquivo XML anterior. As capturas Depois acima vieram do teste final aprovado.

Limites: sem aparelho físico, API paga/credencial, Termux externo ou validação PRoot
no aparelho. Não há evidência para dizer que todos os fluxos de provedor e todos
os estados originais foram testados.

## Correção encontrada no primeiro CI remoto

O build passou, mas Android recusou iniciar a instrumentação porque os APKs
do host e do teste estavam com certificados diferentes. O build agora reassina
explicitamente o test APK com a mesma chave debug do host e compara os dois
SHA256 de certificado, em vez de pressupor a escolha de debug keystore do AGP.
A verificação de assinatura/igualdade passou localmente; as telas e o código
de execução não mudaram por essa correção.
