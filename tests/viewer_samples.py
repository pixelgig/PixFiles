"""Generate local test inputs with openpyxl in the given output directory."""
from datetime import date
from pathlib import Path
from sys import argv
from zipfile import ZipFile

from openpyxl import Workbook

root = Path(argv[1])
book = Workbook()
sheet = book.active
sheet["A1"] = "Invoice"
sheet["C1"] = date(2025,1,4)
sheet["D1"] = .25
sheet["D1"].number_format = "0%"
sheet["AA1"] = "=D1*4"
book.create_sheet("Notes")["B5"] = "Résumé"
book.save(root/"sample.xlsx")
with ZipFile(root/"sample.xlsx") as source:
    for name in ["bad","shared"]:
        with ZipFile(root/(name+".xlsx"),"w") as z:
            for path in source.namelist():
                data = source.read(path)
                if name=="bad" and path=="xl/workbook.xml":
                    data = b"<!DOCTYPE workbook>"+data
                if name=="shared" and path=="xl/worksheets/sheet1.xml":
                    data = b'<worksheet><row r="1"><c r="A1" t="s"><v>0</v></c></row></worksheet>'
                z.writestr(path,data)
            if name=="shared":
                z.writestr("xl/sharedStrings.xml","<sst><si><r><t>Shared </t></r><r><t>value</t></r></si></sst>")
