import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const root = "dataset";
const cities = ["Seoul", "Busan", "Incheon", "Daegu", "Daejeon", "Gwangju", "Suwon", "Seongnam"];
const names = ["Kim Minjun", "Lee Seoyeon", "Park Jiho", "Choi Hana", "Jung Doyun", "Kang Yuna"];

mkdirSync(root, { recursive: true });

function pad(value, width = 3) {
  return String(value).padStart(width, "0");
}

function businessNumber(index) {
  return `${100 + index}-${10 + (index % 80)}-${String(10000 + index * 73).slice(0, 5)}`;
}

function money(index, multiplier) {
  return (1_000_000_000 + index * multiplier).toLocaleString("en-US");
}

for (let index = 1; index <= 50; index += 1) {
  const id = pad(index);
  const caseDir = join(root, id);
  mkdirSync(caseDir, { recursive: true });

  const representative = names[index % names.length];
  const city = cities[index % cities.length];
  const bn = businessNumber(index);
  const address = `${city} Digital-ro ${100 + index}`;
  const issueDate = `2026-${pad((index % 6) + 1, 2)}-${pad((index % 24) + 1, 2)}`;
  const expiryDate = `2026-${pad(((index + 2) % 6) + 7, 2)}-${pad((index % 24) + 1, 2)}`;
  const revenue = money(index, 17_500_000);
  const debt = money(index, 8_200_000);
  const equity = money(index, 5_400_000);
  const debtRatio = Math.round((Number(debt.replaceAll(",", "")) / Number(equity.replaceAll(",", ""))) * 100);

  const groundTruth = {
    caseId: id,
    companyName: `Modaly Sample ${id} Co Ltd`,
    documentTypes: [
      "business_registration",
      "national_tax_certificate",
      "local_tax_certificate",
      "lease_contract",
      "financial_statement"
    ],
    fields: {
      businessNumber: bn,
      representative,
      address,
      issueDate,
      expiryDate,
      revenue,
      debt,
      equity,
      debtRatio: `${debtRatio}%`
    }
  };

  writeFileSync(join(caseDir, "business_registration.txt"), [
    "BUSINESS REGISTRATION",
    `Company: Modaly Sample ${id} Co Ltd`,
    `Representative: ${representative}`,
    `Business number: ${bn}`,
    `Business address: ${address}`,
    `Issue date: ${issueDate}`,
    ""
  ].join("\n"));

  writeFileSync(join(caseDir, "national_tax_certificate.txt"), [
    "NATIONAL TAX PAYMENT CERTIFICATE",
    `Taxpayer: ${representative}`,
    `Business number: ${bn}`,
    "Arrears: none",
    `Issue date: ${issueDate}`,
    `Valid until: ${expiryDate}`,
    ""
  ].join("\n"));

  writeFileSync(join(caseDir, "local_tax_certificate.txt"), [
    "LOCAL TAX PAYMENT CERTIFICATE",
    `Taxpayer: ${representative}`,
    `Business number: ${bn}`,
    "Arrears: none",
    `Issue date: ${issueDate}`,
    `Valid until: ${expiryDate}`,
    ""
  ].join("\n"));

  writeFileSync(join(caseDir, "lease_contract.txt"), [
    "LEASE CONTRACT",
    `Lessee: Modaly Sample ${id} Co Ltd`,
    `Premises: ${address}`,
    "Lease start: 2026-01-01",
    `Lease end: ${expiryDate}`,
    ""
  ].join("\n"));

  writeFileSync(join(caseDir, "financial_statement.txt"), [
    "FINANCIAL STATEMENT",
    `Revenue: ${revenue}`,
    `Debt: ${debt}`,
    `Equity: ${equity}`,
    `Debt ratio: ${debtRatio}%`,
    ""
  ].join("\n"));

  writeFileSync(join(caseDir, "ground_truth.json"), `${JSON.stringify(groundTruth, null, 2)}\n`);
}
