# Estado atual: UI original executada, sem redesign

A referência visual é exclusivamente o APK0.8.0, executado como host. Ver
[ORIGINAL_UI.md](ORIGINAL_UI.md). O tratamento abaixo permanece apenas na tela
avançada aditiva do PR #2; não é a UI inicial nem substitui telas originais.

## Histórico do módulo #2

# Interface do workbench

Referência solicitada: Claude Code. Consultadas as páginas oficiais `interactive-mode`,
`how-claude-code-works` e `overview` em code.claude.com: transcrição de ferramentas
separada do texto do assistente; estados de execução; controle explícito de permissões.
Não usamos marca/logo Claude nem prometemos compatibilidade com Claude Code.

Tokens locais em `Design.java`: fundo carvão quente, superfícies discretas, texto
marfim, destaque terracota, leitura de terminal em monoespaçada, espaçamento 12 dp.
Ações usam botões nativos, transcrição selecionável e saídas longas expansíveis.
Os atores Você, Assistente, Tool e Explore têm cabeçalhos explícitos; progresso
fica numa linha de status com tempo, sem fingir mostrar raciocínio privado.
TODO: validar contraste, TalkBack, fonte ampliada e teclado em Android real.
