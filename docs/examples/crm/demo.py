"""Seed a rich CRM database, print reports, or run an end-to-end stress check."""

import argparse
import json
import subprocess
from collections.abc import Iterator
from decimal import Decimal
from pathlib import Path

PROJECT = Path(__file__).resolve().parent
JINGLE = PROJECT.parents[2] / "jingle"
STAGES = ("qualified", "discovery", "proposal", "negotiation", "won", "lost")


def run_jingle(*args: str) -> str:
    return subprocess.run(
        [str(JINGLE), *args], check=True, stdout=subprocess.PIPE, text=True
    ).stdout


def request(database: Path, method: str, target: str, body: dict | None = None, expected: int | None = None) -> dict:
    args = ["eval", str(PROJECT), target, "--database", str(database), "--method", method]
    if body is not None:
        args += ["--body", json.dumps(body)]
    envelope = json.loads(run_jingle(*args))
    want = expected if expected is not None else (201 if method == "POST" else 200)
    if envelope["status"] != want:
        reason = envelope["body"].get("code", "unexpected_response") if isinstance(envelope["body"], dict) else "unexpected_response"
        raise ValueError(f"{method} {target} returned {envelope['status']} (expected {want}, {reason})")
    return envelope["body"]


def seed(database: Path) -> None:
    sample = json.loads((PROJECT / "sample.json").read_text(encoding="utf-8"))
    with database.open("xb"):
        pass
    run_jingle("db-init", str(PROJECT), "--database", str(database))
    companies = {}
    for code, company in sample["companies"].items():
        row = request(database, "POST", "/api/sales/companies", {"code": code, **company})
        companies[code] = row["id"]
    for contact in sample["contacts"]:
        company_id = companies[contact.pop("company")]
        request(database, "POST", "/api/sales/contacts", {"companyId": company_id, **contact})
    deals = {}
    for key, deal in sample["deals"].items():
        company_id = companies[deal.pop("company")]
        row = request(database, "POST", "/api/sales/deals", {"companyId": company_id, **deal})
        deals[key] = row["id"]
    for activity in sample["activities"]:
        deal_id = deals[activity.pop("deal")]
        request(database, "POST", "/api/ops/activities", {"dealId": deal_id, **activity})
    for note in sample["notes"]:
        company_id = companies[note.pop("company")]
        request(database, "POST", "/api/ops/notes", {"companyId": company_id, **note})
    for product in sample["products"]:
        request(database, "POST", "/api/billing/products", product)
    invoices = {}
    for key, invoice in sample["invoices"].items():
        company_id = companies[invoice.pop("company")]
        payload = {"companyId": company_id, **invoice}
        if "deal" in payload:
            payload["dealId"] = deals[payload.pop("deal")]
        row = request(database, "POST", "/api/billing/invoices", payload)
        invoices[key] = row["id"]
    for payment in sample["payments"]:
        invoice_id = invoices[payment.pop("invoice")]
        request(database, "POST", "/api/billing/payments", {"invoiceId": invoice_id, **payment})
    for ticket in sample["tickets"]:
        company_id = companies[ticket.pop("company")]
        request(database, "POST", "/api/ops/tickets", {"companyId": company_id, **ticket})
    total = (
        len(sample["companies"]) + len(sample["contacts"]) + len(sample["deals"])
        + len(sample["activities"]) + len(sample["notes"]) + len(sample["products"])
        + len(sample["invoices"]) + len(sample["payments"]) + len(sample["tickets"])
    )
    print(f"Loaded {total} CRM records across 9 resources into {database}.")


def records(database: Path, resource: str, limit: int = 4) -> Iterator[dict]:
    target = f"/api/{resource}?limit={limit}"
    while True:
        page = request(database, "GET", target)
        yield from page["items"]
        if "next" not in page:
            return
        target = f"/api/{resource}?limit={limit}&after={page['next']}"


def money(cents: int) -> str:
    return f"${Decimal(cents).scaleb(-2):,.2f}"


def pipeline(database: Path) -> None:
    companies = {row["id"]: row["name"] for row in records(database, "sales/companies")}
    deals = {row["id"]: row for row in records(database, "sales/deals")}
    activities = [
        row for row in records(database, "ops/activities")
        if "followUpOn" in row and not row["complete"]
        and deals[row["dealId"]]["stage"] not in ("won", "lost")
    ]
    invoices = list(records(database, "billing/invoices"))
    tickets = list(records(database, "ops/tickets"))

    print(f"{'Stage':<14} {'Deals':>5} {'Value (USD)':>16}")
    other_stages = sorted({deal["stage"] for deal in deals.values()} - set(STAGES))
    for stage in (*STAGES, *other_stages):
        amounts = [deal["amountCents"] for deal in deals.values() if deal["stage"] == stage]
        print(f"{stage:<14} {len(amounts):>5} {money(sum(amounts)):>16}")
    open_total = sum(deal["amountCents"] for deal in deals.values()
                     if deal["stage"] not in ("won", "lost"))
    print(f"Open pipeline: {money(open_total)}")

    print("\nBilling summary")
    for status in ("paid", "sent", "overdue", "draft", "void"):
        total = sum(Decimal(inv["totalAmount"]) for inv in invoices if inv["status"] == status)
        count = sum(1 for inv in invoices if inv["status"] == status)
        print(f"{status:<14} {count:>5} ${total:>15,.2f}")

    open_tickets = [t for t in tickets if t["status"] not in ("resolved", "closed")]
    print(f"\nOpen tickets: {len(open_tickets)} (total: {len(tickets)})")
    for prio in ("critical", "high", "medium", "low"):
        count = sum(1 for t in open_tickets if t["priority"] == prio)
        if count:
            print(f"  {prio:<10} {count}")

    print("\nScheduled follow-ups")
    if not activities:
        print("No open follow-ups.")
    for activity in sorted(activities, key=lambda row: (row["followUpOn"], row["summary"])):
        deal = deals[activity["dealId"]]
        company = companies[deal["companyId"]]
        print(f"{activity['followUpOn']}  {company} / {deal['name']}  {activity['summary']}")


def stress(database: Path) -> None:
    """Verify PATCH, choice validation, FK restrict, unique conflict, pagination, and custom endpoints."""
    # 1. Pagination cursor walk returns all 10 deals with limit=3.
    all_deals = list(records(database, "sales/deals", limit=3))
    assert len(all_deals) == 10, f"expected 10 deals, got {len(all_deals)}"

    # 2. Invalid reusable choice value is rejected with 400.
    companies = list(records(database, "sales/companies", limit=10))
    first_company = companies[0]
    request(database, "POST", "/api/sales/deals", {
        "companyId": first_company["id"],
        "name": "Bad stage",
        "stage": "bogus",
        "amountCents": 1000,
    }, expected=400)

    # 3. Duplicate unique code returns 409.
    request(database, "POST", "/api/sales/companies", {
        "code": first_company["code"],
        "name": "Duplicate Co",
        "accountOwner": "Maya",
    }, expected=409)

    # 4. Deleting a company with child records returns 409 (FK RESTRICT).
    request(database, "DELETE", f"/api/sales/companies/{first_company['id']}", expected=409)

    # 5. PATCH partial update changes only the provided field.
    deal = all_deals[0]
    patched = request(database, "PATCH", f"/api/sales/deals/{deal['id']}", {"priority": "critical"})
    assert patched["priority"] == "critical"
    assert patched["name"] == deal["name"]
    assert patched["stage"] == deal["stage"]

    # 6. Restore original priority via PATCH so the DB stays clean.
    restored = request(database, "PATCH", f"/api/sales/deals/{deal['id']}", {"priority": deal["priority"]})
    assert restored["priority"] == deal["priority"]

    # 7. Custom stateless endpoints across all 3 domain sections.
    tax = request(database, "GET", "/api/billing/invoices/tools/tax?subtotalCents=10000&taxRatePercent=8")
    assert tax["totalCents"] == 10800
    sla = request(database, "GET", "/api/ops/playbooks/sla?priority=critical&tier=enterprise")
    assert sla["responseHours"] == 1 and sla["channel"] == "pager"
    heartbeat = request(database, "GET", "/api/ops/tickets/health/sla")
    assert heartbeat["status"] == "ticket_sla_checked"
    quote = request(database, "GET", "/api/sales/deals/tools/quote?seats=25&pricePerSeatCents=1000")
    assert quote["discountPercent"] == 10
    comm = request(database, "GET", "/api/sales/forecasts/commission?amountCents=1000000&stage=proposal&accelerator=true")
    assert comm["commissionRate"] == 15
    lead = request(database, "POST", "/api/sales/leads/qualify", {
        "email": "buyer@acme.example",
        "website": "https://acme.example",
        "employees": 250,
        "lastContacted": "2026-12-20T12:00:00Z",
        "estimatedBudget": "50000.00",
        "inbound": True,
    }, expected=200)
    assert lead["fastTrack"] is True

    # 8. Audit log recorded our mutations.
    audit_out = run_jingle("audit", str(PROJECT), "--database", str(database), "--limit", "5")
    assert "UPDATE" in audit_out and "Deal" in audit_out

    print("Stress checks passed: pagination, choices (400), unique (409), FK restrict (409), PATCH, custom endpoints, and audit log.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    seed_command = commands.add_parser("seed", help="Create a new database and load sample records.")
    seed_command.add_argument("database", type=Path)
    pipeline_command = commands.add_parser("pipeline", help="Read stage totals, billing summary, open tickets, and follow-ups.")
    pipeline_command.add_argument("database", type=Path)
    stress_command = commands.add_parser("stress", help="Verify constraints, PATCH, pagination, custom endpoints, and audit log.")
    stress_command.add_argument("database", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "seed":
            seed(args.database)
        elif args.command == "pipeline":
            pipeline(args.database)
        else:
            stress(args.database)
    except FileExistsError:
        parser.exit(1, f"{args.database} already exists. Choose a new database for the sample.\n")
    except (AssertionError, OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
