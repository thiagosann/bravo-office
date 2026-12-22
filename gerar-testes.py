import sys, zipfile, os
from docx import Document
from docx.shared import Pt, RGBColor
out = sys.argv[1]
d = Document()
d.add_heading('Proposta Bravo Home', 0)
d.add_heading('1. Objetivo', level=1)
p = d.add_paragraph('Texto normal com '); r = p.add_run('negrito'); r.bold = True; p.add_run(', '); r = p.add_run('itálico'); r.italic = True
p.add_run(' e '); r = p.add_run('vermelho grande'); r.font.color.rgb = RGBColor(200, 0, 0); r.font.size = Pt(18)
for t in ['Automação residencial', 'Placas NFC', 'Sites']: d.add_paragraph(t, style='List Bullet')
for t in ['Primeiro passo', 'Segundo passo', 'Terceiro passo']: d.add_paragraph(t, style='List Number')
t = d.add_table(rows=3, cols=3); t.style = 'Table Grid'
for i, row in enumerate([['Item', 'Qtd', 'Valor'], ['Placa NFC', '10', 'R$ 25,00'], ['Instalação', '1', 'R$ 150,00']]):
    for j, v in enumerate(row): t.cell(i, j).text = v
for i in range(80): d.add_paragraph(f'Parágrafo {i+1}: lorem ipsum dolor sit amet, rolagem longa para testar fluidez em Crateús.')
d.save(os.path.join(out, 'teste-word.docx'))

def x(s): return s.replace('&','&amp;').replace('<','&lt;')
strings = ['Produto', 'Preço', 'Data', 'Qtd', 'Total', 'Moto Honda CG 160', 'Capacete', 'Óleo 1L']
ss = '<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="%d" uniqueCount="%d">%s</sst>' % (len(strings), len(strings), ''.join('<si><t>%s</t></si>' % x(s) for s in strings))
def sheet(rows):
    body = ''
    for r, cells in enumerate(rows, 1):
        body += '<row r="%d">' % r
        for c, (kind, v, s) in enumerate(cells):
            ref = chr(65 + c) + str(r)
            if kind == 's': body += '<c r="%s" t="s"%s><v>%d</v></c>' % (ref, f' s="{s}"' if s else '', v)
            else: body += '<c r="%s"%s><v>%s</v></c>' % (ref, f' s="{s}"' if s else '', v)
        body += '</row>'
    return '<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>%s</sheetData></worksheet>' % body
rows1 = [[('s',0,0),('s',1,0),('s',2,0),('s',3,0),('s',4,0)]]
for i in range(500):
    rows1.append([('s', 5 + i % 3, 0), ('n', 15990.5 + i, 2), ('n', 46000 + i, 1), ('n', i % 7 + 1, 0), ('n', (15990.5 + i) * (i % 7 + 1), 2)])
rows2 = [[('s',0,0),('n',0.125,3)]]
styles = '''<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<numFmts count="1"><numFmt numFmtId="164" formatCode="&quot;R$&quot;\\ #,##0.00"/></numFmts>
<cellXfs count="4"><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="164"/><xf numFmtId="10"/></cellXfs></styleSheet>'''
wb = '''<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Vendas" sheetId="1" r:id="rId1"/><sheet name="Resumo" sheetId="2" r:id="rId2"/></sheets></workbook>'''
rels = '''<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/><Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>'''
ct = '''<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>'''
root = '''<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>'''
with zipfile.ZipFile(os.path.join(out, 'teste-planilha.xlsx'), 'w', zipfile.ZIP_DEFLATED) as z:
    z.writestr('[Content_Types].xml', ct); z.writestr('_rels/.rels', root); z.writestr('xl/workbook.xml', wb)
    z.writestr('xl/_rels/workbook.xml.rels', rels); z.writestr('xl/sharedStrings.xml', ss); z.writestr('xl/styles.xml', styles)
    z.writestr('xl/worksheets/sheet1.xml', sheet(rows1)); z.writestr('xl/worksheets/sheet2.xml', sheet(rows2))
open(os.path.join(out, 'teste.csv'), 'w', encoding='utf-8').write('nome;cidade;valor\nJoão;Crateús;10,50\nMaria;Fortaleza;7\n')
