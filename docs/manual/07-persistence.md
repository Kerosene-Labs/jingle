# Chapter 7 — Persistent resources

[Contents](README.md) · [Previous: REST APIs](06-rest-apis.md) · [Next: Database lifecycle](08-database-lifecycle.md)

A persistent resource describes records and their lifecycle, rather than the body of every endpoint that manipulates those records. It is one of the clearest examples of Jingle's framework-oriented design.

## 7.1 Read a schema as a contract

Open the [directory Customer resource](../examples/directory/resources/customers/customer.jgl). The declaration begins with `persistent web resource Customer`. Each field declaration describes a business fact:

| Declaration feature | Meaning for the reviewer |
| --- | --- |
| `has name as Text required` | A name must be supplied when creating a record. |
| `has email as Email unique` | The email must satisfy the type and cannot duplicate an existing value. |
| `has active as Boolean default true` | Omission on creation supplies the default. |
| `has nickname as Text optional` | The field may be absent. |
| `references Customer` | The UUID must identify an existing record in the target resource. |

Read a relationship in [Order](../examples/directory/resources/orders/order.jgl). A relationship is not merely a text identifier: the generated storage layer enforces it. Deleting a referenced parent is restricted rather than silently cascading.

Every persistent record has a generated UUID identifier. Do not model a second identifier as the primary key or expect a client-supplied identifier to replace it. Optional does not mean arbitrary JSON null. Defaults and optional fields apply at the storage boundary; a field with a default can still be explicitly supplied with a valid value.

Fields are deliberately constrained. The persistent schema allows at most 32 declared fields in addition to the generated identifier, and required Text values must be nonblank, and stored Text fields are limited to 4,096 UTF-16 code units. Named choices, illustrated by the CRM's [deal-stage type](../examples/crm/types/deal_stage.jgl), allow the domain to state the accepted values rather than accepting arbitrary strings.

## 7.2 The generated resource API

The resource name and directory determine its API path. For a resource at `/api/customers`, the generated operations have the following shape. The resource must explicitly grant the operation in its access policy.

| Operation | Method and path | Successful result |
| --- | --- | --- |
| list | GET /api/customers | Page of records |
| find | GET /api/customers/{id} | One record |
| create | POST /api/customers | 201, created record |
| update | PATCH /api/customers/{id} | Updated record; unspecified fields remain |
| replace | PUT /api/customers/{id} | Replaced record |
| delete | DELETE /api/customers/{id} | 204, no body |

The directory's Customer policy grants create, find, list, replace and delete publicly. It does **not** grant update. This is an important distinction between what the framework can generate and what a particular application exposes.

A list is bounded: the default page size is 25, maximum 100. Use `limit` to request a smaller page and the returned cursor as `after` to advance. Do not assume all records fit in one response or impose a business sort order on that cursor.

## 7.3 Experiment on disposable storage

From the Jingle repository root:

```sh
db="$(mktemp -d)/directory.sqlite"
./jingle db-init docs/examples/directory --database "$db"
./jingle eval docs/examples/directory /api/customers --database "$db" \
  --method POST --body '{"name":"Ada","email":"ada@example.test"}'
./jingle eval docs/examples/directory /api/customers --database "$db"
```

Inspect the response: note the generated identifier, default active value and absent nickname. Repeat the POST with the same email; expect a conflict (409), not another customer. Try malformed email or omit the required name and compare the validation response.

Use the returned customer identifier to attempt an Order creation, consulting its actual declaration for the required fields. Substitute a different, nonexistent UUID to observe referential validation. Never use a production database for this exercise.

The CLI evaluator is appropriate for understanding behavior and data constraints. It is intentionally not a substitute for an authenticated HTTP access test.

## 7.4 Audit and ownership

Generated writes and their audit events are recorded together transactionally. Use the audit surface to examine the mutation history:

```sh
./jingle audit docs/examples/directory --resource Customer \
  --limit 10 --database "$db" --json
```

Audit entries are themselves sensitive operational data. The audit interface is intended for administration; exposing a resource publicly does not make its audit history public. The console includes administrative audit views.

Record owners, financial approvals, and per-record privacy requirements remain domain-design questions. A field called owner or accountOwner is not an automatic authorization rule. Reviewers must distinguish schema, API permissions, and business invariants.

## 7.5 Review checklist

- Does every field name identify a real domain concept?
- Are required, optional, default and unique choices justified?
- Are UUID relationships explicit and are deletion consequences understood?
- Which generated operations are actually granted, and to whom?
- Is a filtered or paginated result handled as such?
- Do tests cover duplicate values, invalid input, missing records and reference integrity?

**Checkpoint:** explain the difference between a Jingle object type and a persistent resource. Explain why giving a resource a web console does not, by itself, grant public write access.

For exact storage and resource contracts, consult the [language reference](../reference.md) and [resource guide](../resources.md).
