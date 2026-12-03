# Validação da primeira rodada de melhorias

## Antes (PR 1 / 1baaa3a)

`./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug`:
5 testes, sem falhas; 0 erros e 2 avisos de lint; APK debug assinado v2.
Sem terminal local, sem webfetch e sem executor de sessões-filhas.
O PR 1 foi integrado enquanto o PR 2 estava em desenvolvimento, sem merge pelo agente.

## Depois (este PR)

`./gradlew --no-daemon clean testDebugUnitTest lintDebug assembleDebug`:
BUILD SUCCESSFUL, 50 tarefas executadas, 18 testes, sem falhas/erros;
lint: 0 erros e 0 avisos. Log: harness-build.log.
`apksigner verify --verbose`: assinatura v2 válida.
Nenhuma chave de API, modelo pago ou serviço externo necessário aos testes.

Cobertura: confinamento canônico e symlinks do workspace, edição atômica,
recusa de mutações/comandos, paginação de leitura, protocolos de ferramenta
OpenAI/Anthropic/Gemini (incluindo assinatura opaca Gemini), loop de ferramentas,
execução de shell com exit code, drenagem de saída volumosa, timeout, sessão
interativa mantendo cwd, bloqueio de redes privadas no webfetch, plano persistido,
capabilities de filhos (inclusive chamadas forjadas), histórico isolado de filhos,
limite de delegação, traversal de TAR e extração real dos **três** rootfs Alpine.
Os testes de processos usam `/bin/sh` Linux no worker/CI, não Android.

## Antes / Depois visual

Não capturado: nenhum dispositivo Android disponível e `/dev/kvm` ausente no worker.
Não foram produzidas imagens simuladas. A mudança de layout está descrita em DESIGN.md.
Build, lint e testes JVM **não** validam a interface em uso.

## Roteiro pendente no aparelho

- Instalar APK debug, abrir Conexão, configurar chave de teste e confirmar que ela fica mascarada.
- Terminal Android: `pwd`, criar pasta, `cd`, gravar/ler arquivo; conferir saída ao vivo/histórico.
- Instalar Alpine offline; conferir smoke test, shell e `apk --version` em cada ABI.
- Em rede, aprovar instalação explícita de um pacote e executar um build pequeno.
- Pedir ao agente uma mudança, negar/permitir edição e bash, conferir arquivo/exit code.
- Pedir plano, uma investigação Explore e webfetch; conferir atores, status e limites.
- Verificar TalkBack, fonte ampliada, rotação, teclado, importação SAF e exportação ZIP.
- Validar cancelamento/retomada, processo morto, retorno ao app e Android de páginas 16 KiB.
- Validar Termux externo e suas permissões separadamente; ele não recebe a pasta privada.

## Limites assumidos

Console sem PTY/ANSI (sem vim/top/TUIs), sem background service, sem sincronização
SAF de árvores inteiras, sem streaming de tokens/sumarização automática, sem patch
multi-arquivo, sem garantia de encerramento dos descendentes de comandos Android
em segundo plano. Explore é somente leitura e sequencial, não um executor paralelo
com permissão irrestrita. O README explica esses limites para quem instalar.
