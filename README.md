# OpenCode Mobile — interface original + extensão

**O app volta a executar a interface compilada do APK 0.8.0.** Não é uma recriação
visual. O menu lateral original ganha **Terminal e ferramentas**, que abre os
recursos do PR #2 em uma tela separada. O chat original não foi substituído.

## Gerar o APK correto

```sh
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 scripts/build_original.py
```

JDK17; SDK Android35/build-tools35. O último comando baixa o apktool2.11.1 com
SHA256 fixo, decodifica o APK original, aplica dois hooks, junta o DEX adicional,
alinha, assina debug e verifica o pacote.

**Entrega:** `build/outputs/apk/restore-look/opencode-original-harness-debug.apk`
ou artefato **opencode-mobile-debug** do GitHub Actions. Não instale o APK
intermediário de `app/build/...`: ele contém apenas o módulo adicional.

Assinatura debug diferente da original: pode exigir desinstalar a versão anterior
com perda de dados. Faça backup. Não há chave release disponível.

- UI original: próprio DEX e recursos do APK na raiz; 2.805/2.807 smali sem mudanças,
  com dois hooks pequenos nos restantes; recursos binários originais byte a byte.
- Fonte legível em `app/`: extensão Java do PR #2, namespace `dev.openport.harness`.
- `original-api/`: somente descritores compileOnly, nunca empacotados.
- Chat/provedores/histórico originais não são convertidos para os do módulo.
  Ambos usam a mesma pasta de arquivos, mas têm conexão e sessão separadas.
- CI: testes JVM, lint, apktool, assinatura e smoke Android com screenshots reais.

Veja [arquitetura, causa e fronteira da correção](docs/ORIGINAL_UI.md) e
[provas visuais](docs/validation/restore-look/README.md).

---

## Documentação histórica do módulo #2

O texto abaixo descreve os recursos da extensão; não descreve a tela inicial
original restaurada. O Java anterior foi reconstruído manualmente, **não é o
Kotlin original desofuscado**.

# OpenCode Mobile

Código Android reconstruído a partir de `OpenCode-Mobile-0.8.0-release.apk`.
O APK original continua na raiz e em [Release v0.8.0](https://github.com/AiLoverDevq/Opencode-mobile/releases/tag/v0.8.0).

## Compilar

JDK 17, Android SDK Platform 35 e Build Tools 35.0.0.
Defina `ANDROID_HOME` ou crie `local.properties` com `sdk.dir=/caminho/android-sdk`.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

O workflow **Android** entrega um APK debug instalável no artefato `opencode-mobile-debug`.
O debug usa assinatura de desenvolvimento; pode ser necessário desinstalar o APK original
antes de instalá-lo (a desinstalação apaga os dados). Não possuímos a chave de assinatura original.

## Usar

1. Abra **Conexão**, escolha protocolo, URL base com versão, ID do modelo e sua chave.
   OpenRouter e servidores compatíveis usam OPENAI. Nenhum modelo/API paga está incluído.
2. **Terminal → Iniciar** abre o shell Android na pasta local. Digite `pwd`, `ls`,
   `mkdir meu-app`, `cd meu-app` e `printf 'olá\\n' > README.md`. A sessão mantém
   diretório e variáveis e mostra saída conforme chega. Há histórico de 50 entradas.
3. Para ferramentas Linux, toque **Instalar Alpine offline**. O app extrai o rootfs
   já incluído e só o marca utilizável após validar PRoot com `/bin/sh`. Use **Trocar shell**
   para escolher Android/Alpine. A mesma pasta fica montada em `/workspace`.
   Pacotes adicionais exigem internet (`apk add git nodejs npm`, por exemplo).
4. **Arquivos** permite abrir, editar, importar um arquivo de texto via seletor Android
   e exportar toda a pasta como ZIP (até 50 MiB). A importação de árvore inteira ainda
   não está implementada. O ZIP não inclui a configuração/chave do provedor.
5. **Chat**: peça uma tarefa. O agente planeja, lê, edita, executa comandos aprovados
   e mostra a etapa atual com tempo decorrido. Consulte **Plano** para os todos.
6. `task` cria sessões Explore isoladas, somente leitura, com histórico próprio e
   referências a arquivos. Máximo de 3 filhos por sessão e 8 rodadas por filho;
   sem escrita, shell, webfetch ou filhos de filhos. A delegação é sequencial.

### Ferramentas

`read` (paginado, linhas numeradas), `write`, `edit`, `glob`, `grep`, `bash`,
`todowrite`, `todoread`, `webfetch`, `task` e o caminho legado `alpine` (Termux externo).
O `bash` usa `/bin/sh` Alpine, quando disponível, ou `/system/bin/sh` Android;
o nome da ferramenta não significa que o binário GNU Bash esteja instalado.
Cada mutação, comando do agente e acesso web pede aprovação explícita.
Webfetch aceita HTTPS público, sem redirects/credenciais e com resposta textual limitada.

Não há segredos/serviços necessários para compilar ou testar. Testes de provedores usam
transporte falso. Para conversar de verdade, configure sua chave **no dispositivo**.
Ela é armazenada nos SharedPreferences privados (não em texto no repositório), protegidos
pelo isolamento/armazenamento Android; não há criptografia adicional via Keystore.
Backups e transferência dos dados foram desabilitados.

### Limites importantes

- Console interativo **sem PTY/ANSI**: suporta comandos e entrada linha a linha,
  não é emulador de terminal completo; `vim`, `top` e interfaces TUI não são suportados.
  Use o editor de Arquivos. **Interromper** encerra o shell, não envia SIGINT a uma TUI.
  Não use processos de fundo persistentes; no shell Android não há supervisão garantida
  de todos os descendentes. O `bash` do agente tem limite de 90 s/64 mil caracteres.
- PRoot não é barreira de segurança. Um comando aprovado tem privilégios do app:
  pode acessar dados privados, apagar arquivos ou acessar a rede. Revise os comandos.
- Sem execução persistente em segundo plano/foreground service: mantenha o app aberto.
  A rotação preserva a Activity; encerramento/process death interrompe o trabalho.
- Contexto limitado a 600 mil caracteres, 32 rodadas e 12 ferramentas por resposta.
  Não há sumarização automática ou streaming de tokens; há status de operações reais.
- APIs reais, acessibilidade/TalkBack, teclado, permissões Termux, execução nativa
  PRoot e compatibilidade com dispositivos de páginas 16 KiB não foram validados
  em aparelho. A instalação Alpine faz um smoke test no próprio dispositivo e
  mantém o shell Android como alternativa em caso de falha.

## Recuperação e limites

Consulte [proveniência e diferenças](docs/RECOVERY.md). Isto é reconstrução manual
auditável, não o fonte Kotlin original e não um APK byte-a-byte idêntico.
Não foi testado em dispositivo Android nesta recuperação. O build e testes JVM não
provam funcionamento de permissões, teclado, rede real, PRoot ou Termux.

Os `.so` e minirootfs Alpine `.tgz` extraídos são versionados em Git normal
(`app/src/main/jniLibs` e `app/src/main/assets/alpine`), não LFS e sem download
oculto durante o build. O runtime integrado os utiliza sem exigir Termux.\nO caminho legado Termux não compartilha a pasta privada automaticamente.
Os prompts e avisos upstream foram preservados. Não há fonte C desses binários aqui:
revise as obrigações de distribuição/fornecimento de fonte GPL antes de redistribuir.
