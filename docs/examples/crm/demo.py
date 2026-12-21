"""Seed a new CRM database or print its sales pipeline using Jingle's CLI."""

import argparse
import json
import subprocess
from collections.abc import Iterator
from decimal import Decimal
from pathlib import Path

PROJECT = Path(__file__).resolve().parent
JINGLE = PROJECT.parents[2] / "jingle"
STAGES = ("qualified", "proposal", "negotiation", "won", "lost")


def run_jingle(*args: str) -> str:
    return subprocess.run(
        [str(JINGLE), *args], check=True, stdout=subprocess.PIPE, text=True
    ).stdout


def request(database: Path, method: str, target: str, body: dict | None = None) -> dict:
    args = ["eval", str(PROJECT), target, "--database", str(database), "--method", method]
    if body is not None:
        args += ["--body", json.dumps(body)]
    envelope = json.loads(run_jingle(*args))
    expected = 201 if method == "POST" else 200
    if envelope["status"] != expected:
        reason = envelope["body"].get("code", "unexpected_response")
        raise ValueError(f"{method} {target} returned {envelope['status']} ({reason})")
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
    print(f"Loaded sample CRM data into {database}.")


def records(database: Path, resource: str) -> Iterator[dict]:
    target = f"/api/{resource}?limit=4"
    while True:
        page = request(database, "GET", target)
        yield from page["items"]
        if "next" not in page:
            return
        target = f"/api/{resource}?limit=4&after={page['next']}"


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

    print(f"{'Stage':<14} {'Deals':>5} {'Value (USD)':>16}")
    other_stages = sorted({deal["stage"] for deal in deals.values()} - set(STAGES))
    for stage in (*STAGES, *other_stages):
        amounts = [deal["amountCents"] for deal in deals.values() if deal["stage"] == stage]
        print(f"{stage:<14} {len(amounts):>5} {money(sum(amounts)):>16}")
    open_total = sum(deal["amountCents"] for deal in deals.values()
                     if deal["stage"] not in ("won", "lost"))
    print(f"Open pipeline: {money(open_total)}")

    print("\nScheduled follow-ups")
    if not activities:
        print("No open follow-ups.")
    for activity in sorted(activities, key=lambda row: (row["followUpOn"], row["summary"])):
        deal = deals[activity["dealId"]]
        company = companies[deal["companyId"]]
        print(f"{activity['followUpOn']}  {company} / {deal['name']}  {activity['summary']}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    seed_command = commands.add_parser("seed", help="Create a new database and load sample records.")
    seed_command.add_argument("database", type=Path)
    pipeline_command = commands.add_parser("pipeline", help="Read the stage totals and scheduled follow-ups.")
    pipeline_command.add_argument("database", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "seed":
            seed(args.database)
        else:
            pipeline(args.database)
    except FileExistsError:
        parser.exit(1, f"{args.database} already exists. Choose a new database for the sample.\n")
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
