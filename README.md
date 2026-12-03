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

1. Abra **Conexão**, escolha o protocolo, URL base com versão, modelo e sua chave de API.
   Para OpenRouter e servidores compatíveis use OPENAI. API paga não está incluída.
2. Em **Arquivos**, crie/edite arquivos por caminho relativo; a pasta é privada do app.
3. Em **Chat**, peça uma tarefa. Leituras e buscas são locais; cada gravação, edição
   e execução externa pede aprovação. **Parar** interrompe a tarefa.
4. O comando `alpine` usa o serviço RUN_COMMAND do Termux. Instale Termux de fonte
   confiável, conceda a permissão e habilite `allow-external-apps=true` no Termux.
   A pasta privada deste app **não** é compartilhada automaticamente com Termux.

Não há serviços ou segredos necessários para compilar/testar. Uma chave de modelo é
necessária somente para conversas reais e fica no armazenamento privado do app, sem
backup. Não a inclua no repositório. Os testes usam transporte falso, sem rede/custos.

## Recuperação e limites

Consulte [proveniência e diferenças](docs/RECOVERY.md). Isto é reconstrução manual
auditável, não o fonte Kotlin original e não um APK byte-a-byte idêntico.
Não foi testado em dispositivo Android nesta recuperação. O build e testes JVM não
provam funcionamento de permissões, teclado, rede real, PRoot ou Termux.

Os `.so` e minirootfs Alpine `.tgz` extraídos são versionados em Git normal
(`app/src/main/jniLibs` e `app/src/main/assets/alpine`), não LFS e sem download
oculto durante o build. Eles permanecem disponíveis para o runtime integrado.
Os prompts e avisos upstream foram preservados. Não há fonte C desses binários aqui:
revise as obrigações de distribuição/fornecimento de fonte GPL antes de redistribuir.
