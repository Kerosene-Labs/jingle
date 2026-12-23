# Chapter 3 — Projects, resources and imports

[Contents](README.md) · [Previous](02-first-project.md) · [Next](04-types-and-expressions.md)

A Jingle project is a directory of declarations. Its layout is part of its meaning, not a cosmetic preference. This allows people and tooling to locate the source of a route without searching a free-form project.

## 3.1 Resource conventions

The [catalog](../examples/catalog/) is arranged like this:

```text
catalog/
  jingle.toml
  types/
    status.jgl
  resources/
    health/
      health.jgl
    reports/
      report.jgl
      lib/
        labels.jgl
      types/
        summary.jgl
```

The declaration `resource Health` lives in `resources/health/health.jgl`; `web resource Report` lives in `resources/reports/report.jgl`. For ordinary named resources, use a PascalCase declaration, snake_case singular filename, and pluralized directory (e.g. `OrderItem` → `resources/order_items/order_item.jgl`). Let the scaffolder handle naming rules rather than guessing plurals. The existing health resource mounts at `/api/health`.

A route relative to the resource is mounted under its resource prefix. For Report, `"/{name}"` becomes `/api/reports/{name}`.

| Declaration | Storage by default? | Appears in web console? |
| --- | --- | --- |
| `resource` | No | No |
| `web resource` | No | Yes |
| `persistent resource` | Yes | No |
| `persistent web resource` | Yes | Yes |

Only persistent resources get generated storage operations, and access declarations opt individual CRUD operations into HTTP exposure.

## 3.2 Scaling by domain

The [Fieldwork CRM](../examples/crm/README.md) groups resources into sales, operations and billing. For example, `resources/sales/companies/company.jgl` maps to `/api/sales/companies` and `/web/sales/companies`. The generated UI groups the resource under a Sales section. The SQL table name remains flat (`companies`); plan names to avoid collisions.

Resource helpers remain local to their own resource even when resources share a domain directory. Organize code along business responsibilities rather than technical layers: companies should not implicitly gain access to contacts' private functions.

## 3.3 Visibility and imports

A file sees only its own declarations and explicit imports. A canonical path relative to the same directory or its children begins with `./`; otherwise use a project-root relative path. Omit the extension. An import is one name per line; aliases, wildcards, parent traversal and re-exporting are not supported.

The catalog report starts with the following imports:

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"
```

The first identifies a private helper. The second identifies the resource-owned shape. The health resource imports its project-level type with `import Status from "types/status"`. Types can be shared across resource definitions; helpers cannot. Names must be unique where their scopes require it.

A type used by another resource does not expose all of the original resource's behavior. It is a contract, not an object with attached methods.

## 3.4 Supporting files

| Location | Contents |
| --- | --- |
| Singular definition file | Resource, endpoints, model fields, access, helpers and jobs |
| `lib/` (possibly nested) | Private functions, constants and Java aliases |
| `service.jgl` | Resource helper declarations |
| `types/` | One type or reusable choice per file |
| `validation.jgl`, `policy.jgl`, `events.jgl`, `errors.jgl`, `tests.jgl` | Reserved supporting filenames; currently only blank lines and comments |

Do not treat a reserved filename as a working framework feature. Separate declarative policies, events, or executable business scenarios are future design work, not current language constructs.

Avoid root-level standalone source mixed into a project. Resource root files not recognized by the layout rules and symlinks are rejected. The loader checks resource/definition/file naming and scope consistency before execution.

## 3.5 Create rather than guess

```sh
work=$(mktemp -d)
./jingle new "$work/store"
launcher="$PWD/jingle"
(cd "$work/store" && "$launcher" add resource Customer)
./jingle inspect "$work/store"
./jingle check "$work/store"
./jingle eval "$work/store" /api/customers
```

The scaffolder writes a starter public GET endpoint returning an empty object. Rename or add resources through the supported conventions; run `inspect` to confirm the externally visible paths. The command refuses to overwrite the resource.

## 3.6 The import review exercise

Copy the catalog to a scratch directory. Remove the import of `label` while leaving its function call. Run a check. The checker should report an unresolved name and may supply the exact import to restore. Then restore it and add an import that is never used. Unused imports fail with `JGL206` rather than silently accumulating.

**Checkpoint:** For each of these changes, predict the impact: add `web` to a plain resource; move a helper to another resource; rename a resource; add a field to a response type. Which changes require a route or contract review?

Read the [resource and type guide](../resources.md) and [reference on imports](../reference.md#imports) for exact rules.
