from pathlib import Path

from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import getSampleStyleSheet
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle


DATASET_ROOT = Path("dataset")
DOCUMENTS = {
    "business_registration.txt": "Business Registration",
    "national_tax_certificate.txt": "National Tax Payment Certificate",
    "local_tax_certificate.txt": "Local Tax Payment Certificate",
    "lease_contract.txt": "Lease Contract",
    "financial_statement.txt": "Financial Statement",
}


def parse_lines(path: Path) -> tuple[str, list[tuple[str, str]]]:
    lines = [line.strip() for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]
    if not lines:
        return path.stem.replace("_", " ").title(), []
    title = lines[0].title()
    rows: list[tuple[str, str]] = []
    for line in lines[1:]:
        if ":" in line:
            label, value = line.split(":", 1)
            rows.append((label.strip(), value.strip()))
        else:
            rows.append(("Note", line))
    return title, rows


def build_pdf(source: Path, title_override: str) -> None:
    title, rows = parse_lines(source)
    title = title_override or title
    output = source.with_suffix(".pdf")
    styles = getSampleStyleSheet()
    document = SimpleDocTemplate(
        str(output),
        pagesize=A4,
        rightMargin=42,
        leftMargin=42,
        topMargin=42,
        bottomMargin=42,
        title=title,
    )
    story = [
        Paragraph("Modaly Synthetic Credit Review Dataset", styles["Title"]),
        Spacer(1, 10),
        Paragraph(title, styles["Heading2"]),
        Spacer(1, 16),
    ]
    table_data = [["Field", "Value"], *rows]
    table = Table(table_data, colWidths=[150, 330])
    table.setStyle(
        TableStyle(
            [
                ("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#eaf2ff")),
                ("TEXTCOLOR", (0, 0), (-1, 0), colors.HexColor("#0f2e5f")),
                ("FONTNAME", (0, 0), (-1, 0), "Helvetica-Bold"),
                ("FONTNAME", (0, 1), (0, -1), "Helvetica-Bold"),
                ("FONTSIZE", (0, 0), (-1, -1), 10),
                ("GRID", (0, 0), (-1, -1), 0.5, colors.HexColor("#c9d7ee")),
                ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, colors.HexColor("#f8fbff")]),
                ("VALIGN", (0, 0), (-1, -1), "TOP"),
                ("LEFTPADDING", (0, 0), (-1, -1), 8),
                ("RIGHTPADDING", (0, 0), (-1, -1), 8),
                ("TOPPADDING", (0, 0), (-1, -1), 8),
                ("BOTTOMPADDING", (0, 0), (-1, -1), 8),
            ]
        )
    )
    story.extend(
        [
            table,
            Spacer(1, 18),
            Paragraph(
                "Synthetic non-PII sample. Use only for OCR, normalization, rule-engine, and report-generation evaluation.",
                styles["BodyText"],
            ),
        ]
    )
    document.build(story)


def main() -> None:
    if not DATASET_ROOT.is_dir():
        raise SystemExit("dataset directory is missing")
    generated = 0
    for case_dir in sorted(path for path in DATASET_ROOT.iterdir() if path.is_dir()):
        for file_name, title in DOCUMENTS.items():
            source = case_dir / file_name
            if source.exists():
                build_pdf(source, title)
                generated += 1
    print(f"generated {generated} dataset PDFs")


if __name__ == "__main__":
    main()
