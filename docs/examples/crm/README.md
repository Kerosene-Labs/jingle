# Fieldwork CRM

Fieldwork is Jingle's flagship multi-domain CRM and stress-test application. It exercises **12 resources across 3 domain sections** (`sales/`, `ops/`, `billing/`), **5 reusable `choice` types** under `types/`, inline `one of` fields, every validated scalar type, foreign-key relationships with `ON DELETE RESTRICT`, `PATCH` partial updates, a scheduled background job, stateless business-logic engines, OpenAPI 3.1, `/web` console drawers & dropdowns, and the transactional `_jingle_audit_log`.

## Shared `choice` types (`types/`)

- [`DealStage`](types/deal_stage.jgl) (`qualified`, `discovery`, `proposal`, `negotiation`, `won`, `lost`)
- [`Priority`](types/priority.jgl) (`low`, `medium`, `high`, `critical`)
- [`Currency`](types/currency.jgl) (`USD`, `EUR`, `GBP`, `CAD`)
- [`InvoiceStatus`](types/invoice_status.jgl) (`draft`, `sent`, `paid`, `overdue`, `void`)
- [`TicketStatus`](types/ticket_status.jgl) (`open`, `waiting`, `escalated`, `resolved`, `closed`)

## Resources

### Sales (`resources/sales/`)
| Resource | What it tracks | Key Jingle features |
| --- | --- | --- |
| [Company](resources/sales/companies/company.jgl) | Account code, name, industry, tier, status, validated `URL` website, owner, active flag | Unique code, `one of` dropdowns, full CRUD + `PATCH` |
| [Contact](resources/sales/contacts/contact.jgl) | Name, validated `Email`, job title, role, preferred channel, phone, email opt-in | FK to `Company`, unique email, full CRUD + `PATCH` |
| [Deal](resources/sales/deals/deal.jgl) | Stage, priority, source, value in cents, ARR (`Decimal`), close date, next step, `/tools/quote`, `/tools/stage-note` | FK to `Company`, reusable `DealStage` & `Priority` choices, `Result`, `Optional`, full CRUD + `PATCH` |
| [Lead](resources/sales/leads/lead.jgl) | Stateless lead qualification & scoring (`POST /api/sales/leads/qualify`) | `Email`, `URL`, `Timestamp`, `Decimal`, resource-local `lib/` & `types/` |
| [Forecast](resources/sales/forecasts/forecast.jgl) | Revenue & commission planner (`/api/sales/forecasts/commission`, `/api/sales/forecasts/quarter`) | `Result`, `Number` arithmetic, logical ops, `else if` chains |

### Operations (`resources/ops/`)
| Resource | What it tracks | Key Jingle features |
| --- | --- | --- |
| [Activity](resources/ops/activities/activity.jgl) | Call, meeting, email, note, or task with priority, outcome, and optional follow-up date | FK to `Deal`, `one of` dropdowns, full CRUD + `PATCH` |
| [Note](resources/ops/notes/note.jgl) | Account note with validated `Email` author, category, visibility, `Timestamp`, and pin flag | FK to `Company`, `one of` dropdowns, full CRUD + `PATCH` |
| [Ticket](resources/ops/tickets/ticket.jgl) | Support ticket code, subject, status, priority, channel, assignee, SLA due time, `/health/sla` | FK to `Company` & optional `Contact`, reusable `TicketStatus` & `Priority`, scheduled `every day at "08:00"` job |
| [Playbook](resources/ops/playbooks/playbook.jgl) | Stateless SLA lookup (`GET /api/ops/playbooks/sla`) | Resource-local `lib/sla.jgl` & `types/sla_plan.jgl`, `Result`, `Optional` |

### Billing (`resources/billing/`)
| Resource | What it tracks | Key Jingle features |
| --- | --- | --- |
| [Product](resources/billing/products/product.jgl) | SKU, name, category, billing cycle, unit price (`Decimal`), currency, active flag | Unique SKU, reusable `Currency`, full CRUD + `PATCH` |
| [Invoice](resources/billing/invoices/invoice.jgl) | Invoice number, company, optional deal, status, currency, total (`Decimal`), dates, PO, `/tools/tax` | FKs to `Company` & `Deal`, reusable `InvoiceStatus` & `Currency`, `Result` tax helper |
| [Payment](resources/billing/payments/payment.jgl) | Invoice reference, payment ref, method, status, amount (`Decimal`), currency, paid timestamp | FK to `Invoice`, unique reference, `one of` dropdowns, full CRUD + `PATCH` |

## Seed, report, and stress test

Every route in Fieldwork CRM is **authenticated by default** (`create`, `find`, `list`, `update`, `replace`, and all custom endpoints require a signed-in user; `delete` requires `role "admin"`).

Use the [Java 21 build](../../getting-started.md#build-once) and Python 3.10+. Run from the repository root:

```sh
db="docs/examples/crm/jingle.sqlite"
rm -f "$db"
./jingle check docs/examples/crm
python3 docs/examples/crm/demo.py seed "$db"
python3 docs/examples/crm/demo.py pipeline "$db"
python3 docs/examples/crm/demo.py stress "$db"
./jingle audit docs/examples/crm --database "$db" --limit 10
./jingle user-add docs/examples/crm admin@example.com --role admin --database "$db"
./jingle run docs/examples/crm --database "$db" --port 0
```

- **`seed`** creates **74 interconnected records** across all 9 persistent tables (6 companies, 10 contacts, 10 deals, 12 activities, 8 notes, 6 products, 8 invoices, 6 payments, 8 tickets) and logs every write to `_jingle_audit_log`.
- **`pipeline`** walks paginated list cursors and prints the sales stage breakdown, billing totals, open support tickets by priority, and scheduled follow-ups.
- **`stress`** verifies pagination, invalid choice rejection (`400`), duplicate unique key (`409`), foreign-key `RESTRICT` (`409`), `PATCH` partial updates preserving omitted fields, stateless endpoints across all 3 sections, and audit trail entries.
- **`user-add`** prompts for a password (or reads `JINGLE_USER_PASSWORD`) and creates an admin account for signing in at `/web/login` or `POST /api/auth/login`.

## Share the CRM with a team

Use the [shared deployment guide](../../deployment.md) to run this same project behind TLS with shared credentials or user accounts.
