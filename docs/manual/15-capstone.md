# Chapter 15 — Capstone: Fieldwork CRM

[Contents](README.md) · [Previous: Deployment](14-deployment.md) · [Next: Inside Jingle](16-internals.md)

The [Fieldwork CRM example](../examples/crm/README.md) is the capstone of this book. It contains 12 resources (nine persistent), arranged around sales, support operations and service reporting. Rather than starting from a blank application, we will learn to understand, operate and change an existing one.

## 15.1 Map the domain

Begin with the project tree and the resource definitions, not the generated console.

- Read [Company](../examples/crm/resources/sales/companies/company.jgl), [Contact](../examples/crm/resources/sales/contacts/contact.jgl) and [Deal](../examples/crm/resources/sales/deals/deal.jgl).
- Locate each relationship to Company. Identify the required fields, choices, unique fields and defaults.
- Read [Ticket](../examples/crm/resources/ops/tickets/ticket.jgl). Identify which company and optional contact it references and its schedule.
- Examine the other resources and named types in the [project](../examples/crm/), then draw a relationship diagram on paper.

For each persistent resource, label what ordinary authenticated users can do and what only administrators can do. Do the access review before creating data, so that you can predict the behavior of the console.

## 15.2 Prepare a safe lab

From the repository root:

```sh
project="$(mktemp -d)/crm"
cp -R docs/examples/crm "$project"
db="$(mktemp -d)/crm.sqlite"
./jingle check "$project"
./jingle fmt "$project" --check
./jingle db init "$project" --database "$db"
./jingle db status "$project" --database "$db"
```

All exercises now use the copy. Read the example's README and its demo script before choosing to use its seed, pipeline or stress commands. Alternatively, create a few test records manually using the generated APIs or console. Follow Chapter 9 to create an ordinary and an administrator account against this specific copy and database.

## 15.3 Trace a quote by hand

The Deal resource contains a quote endpoint and two helpers. Before using the evaluator, read `validateQuote` and `discountPercent`, and calculate a result for 25 seats priced at 1,000 cents per seat.

```sh
./jingle eval "$project" \
  '/api/sales/deals/tools/quote?seats=25&pricePerSeatCents=1000' \
  --database "$db"
```

The expected status is 200 and the fields are subtotalCents = 25000, discountPercent = 10, discountCents = 2500 and totalCents = 22500. Jingle's integer arithmetic and division matter: these are cents, not floating-point currency amounts.

Build a boundary table before running these tests:

| Seats | Price per seat (cents) | Expected status | Expected discount |
| --- | ---: | ---: | ---: |
| 0 | 1000 | 400 | — |
| 9 | 1000 | 200 | 0% |
| 10 | 1000 | 200 | 5% |
| 24 | 1000 | 200 | 5% |
| 25 | 1000 | 200 | 10% |
| 99 | 1000 | 200 | 10% |
| 100 | 1000 | 200 | 20% |

Use the same command with each seat count. Try a zero or malformed price, and a missing parameter. Next, inspect the other helper, `stageGuidance`: predict the response to `stage=won`, then evaluate `/api/sales/deals/tools/stage-note?stage=won`. The endpoint returns 404 for a stage without active guidance. This is a useful example of Optional in a domain context.

## 15.4 Exercise the persistent workflow

Use the copied project and database in `jingle run`. Sign in at the console as the ordinary user. Read the source before populating each form:

1. Create a test company using the fields required by Company.
2. Create a contact attached to that company.
3. Create a Deal for the company; observe the initial stage and priority defaults.
4. Create a support Ticket, optionally relating it to the contact.
5. Try a duplicate unique field and a malformed email; confirm that invalid records are rejected.
6. Inspect the audit history as the administrator and compare it to the mutations.

Attempt to delete a disposable record as an ordinary user using a direct HTTPS request, providing the session and JSON content type. Expect permission denial. Sign in as administrator and demonstrate deletion on an unreferenced disposable record; then try a referenced parent and observe the integrity constraint. Do not use the CLI evaluator as the permission test.

## 15.5 Make one business change without an assistant

In the copied Deal resource, imagine the business now requires 15% discount for at least 50 seats but fewer than 100. Keep the existing 20%, 10%, 5%, and 0% rules for the other ranges.

1. Write the proposed policy as one sentence and a threshold table.
2. Edit only the relevant helper by hand. Preserve the ordering of threshold checks.
3. Format and check the copy.
4. Evaluate 49, 50, 51, 99 and 100 seats. Re-run the earlier test cases, updating expected outcomes only where the policy changes.
5. Run impact analysis. Explain which endpoint depends on the helper and what changed externally.
6. Review your own diff as if another person authored it.

No Java binding, schema migration or UI source change should be necessary for this change. If you introduce one, explain why. Compare your direct implementation with a tool-generated proposal only after completing the manual exercise.

## 15.6 Deliver the evidence

The capstone deliverable is a short change review containing the business statement, the source diff, expected and actual boundary test results, impact analysis, any authorization effects, and uncertainty. Show it to a non-developer and ask them to explain the new rule from the source.

**Checkpoint:** a successful capstone means you can predict and verify this application's behavior, not just run its commands. You are ready to build a small Jingle service of your own when you can explain the resource, type, access, storage, and endpoint boundaries without relying on generated explanations.
