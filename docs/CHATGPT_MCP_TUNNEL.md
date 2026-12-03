# ChatGPT web → ferramentas do celular (Secure MCP Tunnel)

Nova aba **ChatGPT** na tela “Terminal e ferramentas” (Kotlin + Compose + Material 3, tema original).
Ela deixa o **ChatGPT web** chamar as ferramentas do harness deste celular pelo conector MCP
personalizado oficial da OpenAI com **Secure MCP Tunnel**. A interface compilada do APK 0.8.0
(smali) não muda.

O que isso **não** faz: não torna uma conta ChatGPT (Free ou outra) provedora do chat nativo do
OpenCode, não lê respostas do ChatGPT e não usa sessão nem cookies do ChatGPT. Só deixa o
ChatGPT web pedir ferramentas que o celular expõe, e cada pedido precisa da sua aprovação aqui.

## Como funciona

- O protocolo é o publicado pela OpenAI para clientes de túnel em qualquer linguagem
  ([openai/tunnel-client `docs/protocol.md`](https://github.com/openai/tunnel-client/blob/master/docs/protocol.md),
  [guia Secure MCP Tunnel](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels)).
  O app faz **só conexões de saída** HTTPS para `https://api.openai.com/v1/tunnels/{tunnel_id}/poll`
  e `/response`. Nenhuma porta é aberta e não há túnel público (sem ngrok/cloudflared). O host fica fixo no código.
- `harness-engine/.../mcp/TunnelClient.kt`: long-poll, `request_id` e `channel` ecoados no corpo, `shard_token` só no
  cabeçalho `X-Tunnel-Shard-Token`, `notify_ack` para notificações, `session_termination_response`,
  tipos desconhecidos ignorados, `response_timeout` respeitado (comando vencido não recebe resposta),
  backoff para 429/5xx, parada com mensagem clara em 401/403/404, sem nunca registrar a chave.
- `McpToolBridge.kt`: servidor MCP em processo (`initialize`, `ping`, `tools/list`, `tools/call`).
  Cada `tools/call` passa por `HarnessToolHost.execute`: schema → capacidade → política → aprovação.
- `BridgeSession.kt`: consentimento explícito, de 1 a 60 min. A sessão expira, pode ser revogada e é
  revogada ao fechar a tela. Uma chamada revogada durante a aprovação não devolve saída.
- `ToolHostConfig.confirmReads = true` (novo, padrão `false` para o agente local): na ponte, **até leitura pede
  aprovação**. “Aceitar edições” também não pula a pergunta.

## Ferramentas expostas

| Grupo | Ferramentas | Padrão |
| --- | --- | --- |
| Leitura | read, glob, grep, todoread | ligado, cada chamada pede aprovação |
| Edição | write, edit, patch | desligado |
| Shell | bash | desligado |
| Rede e subagentes | webfetch, task | nunca expostos |

## Pareamento (o que o usuário faz no navegador)

1. **platform.openai.com → Settings → Organization → Tunnels**: crie um túnel e associe-o ao seu
   workspace do ChatGPT (para conta pessoal, use a organização pessoal da mesma conta). Copie o `tunnel_id`.
2. Crie uma **chave de API restrita com Tunnels Read + Use**. Cole-a só no celular, na aba ChatGPT. Ela é
   cifrada com o Android Keystore e nunca é mostrada de novo. Não cole a chave em chat nenhum.
3. No celular: aba **ChatGPT**, coloque o `tunnel_id`, escolha as permissões e a duração, toque em **Autorizar sessão**,
   marque “Entendo e quero continuar” e deixe a tela aberta.
4. **chatgpt.com/plugins → + → Adicionar servidor MCP personalizado**. Dê um nome, em **Conexão** escolha **Túnel**
   e selecione o túnel (ou cole o `tunnel_id`).
5. Em **Autenticação**, escolha **Sem autenticação**. OAuth exige um servidor de autorização que o navegador
   alcance, e o celular não hospeda um. Marque o aviso de risco e **Crie como plugin**. O ChatGPT lista as ferramentas.
6. Numa conversa, digite `@`, escolha o plugin e peça algo. Cada chamada abre “ChatGPT web pede: …” no
   celular: **Permitir uma vez**, **Permitir nesta sessão** (só para os mesmos argumentos) ou **Negar**.

## Limites conhecidos

- **Plano**: pela central de ajuda da OpenAI, MCP completo (inclusive escrita) é para Business e Enterprise/Edu;
  no Pro, servidores MCP personalizados só com leitura/busca. Não está confirmado se o Free/Plus tem esse recurso.
- A ponte funciona só com a aba aberta (sem serviço em segundo plano). Com o app em segundo plano, pedidos
  sem resposta expiram em 90 s e são **negados**. Use o ChatGPT web em outro aparelho, com o celular aberto nesta tela.
- Limites do serviço: 120 s por pedido, 10 MiB por mensagem, 600 pedidos/min.
- Sem autenticação no conector, qualquer pessoa do workspace associado ao túnel que adicionar o
  plugin pode **pedir** ferramentas. Nada roda sem a aprovação no celular, e a sessão expira.
- Não foi testado com uma conta real da OpenAI nem num celular físico. O protocolo foi testado com um
  transporte HTTP falso (JVM) e a tela, no emulador API 28.
