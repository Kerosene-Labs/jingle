# Fieldwork CRM

Fieldwork is a small sales CRM built with Jingle's persistent resources. Use it to track accounts, their contacts, sales opportunities, and the work needed to close each deal.

| Resource | What it tracks | Relationship |
| --- | --- | --- |
| [Company](resources/companies/company.jgl) | Account code, name, industry, validated `URL` website, owner, and active status | An account code is unique. |
| [Contact](resources/contacts/contact.jgl) | Name, validated `Email` work email, job title, phone, and email opt-in | Belongs to a company. Work email is unique. |
| [Deal](resources/deals/deal.jgl) | Stage, value in US cents, close date, next step, plus `/tools/quote` and `/tools/stage-note` endpoints | Belongs to a company. Uses `Result`, `Optional`, and `Number` arithmetic. |
| [Activity](resources/activities/activity.jgl) | A call, meeting, email, note, or task with an optional follow-up date | Belongs to a deal. Incomplete activities can appear in the follow-up list. |
| [Note](resources/notes/note.jgl) | Account note with validated `Email` author, `Timestamp` creation time, and pin flag | Belongs to a company. |
| [Lead](resources/leads/lead.jgl) | Stateless lead qualification & scoring engine (`POST /api/sales/leads/qualify`) | Validates `Email`, `URL`, `Timestamp`, `Decimal`, and returns typed `Qualification`. |
| [Forecast](resources/forecasts/forecast.jgl) | Revenue & commission planner (`/api/sales/forecasts/commission`, `/api/sales/forecasts/quarter`) | Uses `Result`, `Number` arithmetic, logical ops, and `else if` chains. |

## Start with sample data

Use the [Java 21 build](../../getting-started.md#build-once) and Python 3.10 or later. Run these commands from the repository root.

```sh
db="$(mktemp -d)/fieldwork.sqlite"
./jingle check docs/examples/crm
python3 docs/examples/crm/demo.py seed "$db"
python3 docs/examples/crm/demo.py pipeline "$db"
./jingle run docs/examples/crm --database "$db" --port 0
```

The seed command initializes a new file and creates three companies, four contacts, five deals, and six activities through Jingle's requests. It refuses an existing database. Each row commits separately. If a seed run fails partway through, use a fresh file for the next attempt.

The pipeline prints five stage totals, an open value of **$29,000.00**, and three scheduled follow-ups. It follows Jingle's list cursors and joins deal and activity rows in the example client. Won and lost deals are excluded from the open total and follow-up list.

Open the **Web UI** URL printed by Jingle. The four resource sections expose create, list, find, update, and delete forms.

## Work a deal

1. Open **Deals** and run **Find deals**. Find **Warehouse rollout** and copy its `id` and `companyId`.
2. Open **Update deal**, paste those IDs, and keep the deal name and amount of `1250000` cents. Change its stage from `proposal` to `negotiation`. Copy the close date and next step if you want to retain them. Update replaces the entire record.
3. Open **Activities** and add a `call` against the deal ID. Enter a summary, a recorded date, and a follow-up date. Leave **Complete** blank to use its default of false.
4. In a second terminal, rerun the pipeline command with the same database path. The deal's value moves to **Negotiation**, and the new follow-up appears by date.

Try deleting Northline Parts from **Companies** while its contacts and deals still reference it. SQLite rejects the deletion with a 409 conflict. The same rule prevents deleting a deal that still has activities. A duplicate company code or contact email also returns 409.

## Share the CRM with a team

Use the [shared deployment guide](../../deployment.md) to deploy this same project on a private network. The console and all CRM routes prompt for the deployment credential when shared mode is enabled.

## Run with an empty database

```sh
./jingle db-init docs/examples/crm
./jingle run docs/examples/crm
```

These commands use `docs/examples/crm/jingle.sqlite`. For a different file, use the same `--database FILE` argument in both commands. To list deals from the terminal against the seeded database, run:

```sh
./jingle eval docs/examples/crm '/api/sales/deals?limit=4' --database "$db"
```

The collection returns up to four rows and a `next` cursor when there are more. Use that cursor as the `after` query parameter on the next request.

The seed data is fictional. Stages (`one of`) and activity kinds (`one of`) are enforced as checked choices with SQL `CHECK` constraints, OpenAPI enums, and `/web` dropdowns; ISO-style dates are text conventions in the example. The pipeline lives in `demo.py` and reads the generated CRUD routes. See the [persistence reference](../../reference.md#persistent-resources) for the constraints Jingle enforces.
