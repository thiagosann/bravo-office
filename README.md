# Bravo Office (pasta `leitor-docs`)

Produto da Bravo. PDF, Word e Excel no celular: abre na hora, sem anúncio, APK de ~270 KB.
Identidade: preto/grafite + bronze #C18C5D (mesma família da Câmera Bravo). Conceito em `docs/conceito.png`.

- Pacote: `br.bravo.office` · Android 10+ (minSdk 29) · Kotlin puro, sem AppCompat nem Apache POI.
- APK: `dist/leitor-docs.apk` (assinado com a chave fixa `~/.android/leitor-docs.jks`; senha em `~/.android/leitor-docs-signing.properties`). **Nunca gerar outra chave**: sem ela a atualização automática não instala por cima.

## O que faz (0.1)
- **PDF**: `PdfRenderer` nativo, visualizador contínuo próprio (páginas sob demanda numa thread, cache LRU, alta resolução da área visível no zoom), pinça, toque duplo, fling, barra de rolagem arrastável, busca de texto com destaque (Android 15+), modo noite, ir para página, lembra a última página.
- **Word .docx**: XML lido direto (negrito/itálico/sublinhado/tachado, tamanho/cor, realce, títulos, listas numeradas e com marcador, alinhamento, recuo, tabelas, imagens). Pinça muda o tamanho da letra. Busca.
- **Word .doc** (97-2003): só o texto (tabela de peças do OLE2).
- **Excel .xlsx / .xls / CSV**: grade desenhada à mão (só células visíveis), cabeçalhos fixos, abas, datas e números no padrão BR, último valor salvo das fórmulas, toque na célula mostra o conteúdo inteiro (copiável). Busca.
- "Abrir com" para PDF/Word/Excel/CSV (content:// e file://), "Abrir com outro app" (para editar no WPS/Collabora), compartilhar, recentes.
- Atualização automática pelo GitHub (`thiagosann/bravo-office`, release `latest/version.json`), 1 checagem a cada 12 h.

## Edição (0.2)
- **Planilha**: toca na célula, o texto vem selecionado (digitar substitui), ⇥ grava e vai para a direita, ✓ grava e desce. Número, data dd/mm/aaaa, R$ e % entendidos. Grava no .xlsx mexendo só nas células editadas (mantém estilo; o Excel recalcula as fórmulas ao abrir). .csv grava no próprio formato; .xls vira cópia .xlsx.
- **Word**: toca no parágrafo, edita embaixo com ↶ B I U S, OK. Grava só os parágrafos editados no .docx (mantém estilo do parágrafo e fonte). Enter cria parágrafo novo; texto vazio apaga. .doc antigo vira .docx. Tabelas, imagens e caixas de texto ainda não editam.
- **PDF (Android 17+)**: Assinar (desenha uma vez, fica salva; segurar o botão refaz), Texto, Marcar (marca-texto arrastando), Desfazer. Usa a API nativa de anotação do Android 17 (por reflexão, o AGP 8.7 não compila contra a 37). Sempre salva cópia "(editado).pdf".
- **Novo documento / nova planilha / Assinar PDF** na tela inicial.
- **Digitalizar**: recebe `br.bravo.office.action.SCAN` da Câmera Bravo (fotos JPEG via FileProvider no clipData, extra opcional `br.bravo.office.extra.TITLE`) e também "Compartilhar fotos → Bravo Office"; monta o PDF (largura A4), salva em Download/Bravo Office e abre.
- **Salvar**: botão bronze aparece quando há alteração. Grava por cima se o app de origem deu permissão de escrita; senão (WhatsApp, por exemplo) salva cópia em `Download/Bravo Office`. Voltar com alteração pergunta se salva.

## Fora (honesto)
PDF com senha; preencher formulário de PDF; PowerPoint; editar tabela/imagem do Word; cabeçalho/rodapé; formatação de células do Excel; fórmulas recalculadas no app; Excel 95; edição de PDF no Android 16 ou anterior.

## Compilar e instalar
```
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot'; .\gradlew.bat assembleRelease
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r dist\leitor-docs.apk
```
Publicar versão nova (sobe o versionCode antes; só com OK do Thiago): `.\publicar-atualizacao.ps1 -Notas "..."`.
O repositório `thiagosann/bravo-office` precisa ser **público** (ou ao menos os releases) para o app baixar a atualização sem senha.

Arquivos de teste: `python gerar-testes.py teste` (pasta `teste/` fica fora do git).
