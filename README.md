# Bravo Office (pasta `leitor-docs`)

Produto da Bravo. PDF, Word e Excel no celular: abre na hora, sem anúncio, APK de ~200 KB.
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

## Fora da 0.1 (honesto)
Edição; PDF com senha; PowerPoint; cabeçalho/rodapé/notas/caixas de texto do Word; formatação de células do Excel (cores, mesclagem, larguras salvas); gráficos; fórmulas recalculadas; Excel 95.

## Plano
- **0.2 edição para o dedo**: planilha (toca na célula, digita, ⇥/✓), Word (toca no parágrafo, edita, B/I/U), PDF (preencher formulário, assinar, marcar texto). Salvar no próprio arquivo quando o app de origem permitir, senão "salvar cópia".

## Compilar e instalar
```
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot'; .\gradlew.bat assembleRelease
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r dist\leitor-docs.apk
```
Publicar versão nova (sobe o versionCode antes; só com OK do Thiago): `.\publicar-atualizacao.ps1 -Notas "..."`.
O repositório `thiagosann/bravo-office` precisa ser **público** (ou ao menos os releases) para o app baixar a atualização sem senha.

Arquivos de teste: `python gerar-testes.py teste` (pasta `teste/` fica fora do git).
