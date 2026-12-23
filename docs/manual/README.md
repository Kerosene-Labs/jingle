# The Jingle Developer Manual

*An application developer's textbook and a guide to reviewing executable business behavior.*

**Edition:** Jingle 0.1.0 · based on [main at `8ccb885`](https://github.com/Kerosene-Labs/jingle/commit/8ccb885068e6b3c05932bd93221afc0ae4e93eab), December 2026.

Jingle is a resource-oriented, statically checked and interpreted application language for the JVM. It lets you describe REST APIs, persistent records, access rules, scheduled jobs and administrative interfaces in readable source. The Java framework supplies the machinery; the Jingle program describes what the application should do.

This manual teaches the language from first principles, then follows it through building, operating, reviewing and extending a real application. You can read it sequentially like a textbook or jump directly to a chapter when you need something.

## Table of contents

### Part I — Learn the language

| Chapter | Subject |
| --- | --- |
| [1. The Jingle mental model](01-foundations.md) | Resources, checked source, the interpreter and the reviewer-first philosophy |
| [2. Installing Jingle and creating a project](02-first-project.md) | Java 21, build, scaffolding, check, eval and local HTTPS |
| [3. Projects, resources and imports](03-project-structure.md) | File layout, naming, visibility, types and domain sections |
| [4. Values, types and expressions](04-types-and-expressions.md) | Scalars, JSON objects, typed bindings, arithmetic and comparisons |
| [5. Functions, control flow and collections](05-functions-and-control-flow.md) | Helpers, branches, Result, Optional, lists and bounded loops |

### Part II — Build an application

| Chapter | Subject |
| --- | --- |
| [6. Designing REST APIs](06-rest-apis.md) | Routing, inputs, response contracts, status codes and OpenAPI |
| [7. Persistent resources and relationships](07-persistence.md) | Stored fields, defaults, choices, keys, CRUD and pagination |
| [8. Database lifecycle and auditing](08-database-lifecycle.md) | SQLite/JDBC, schema inspection, additive sync, backups and audit history |
| [9. Authentication and authorization](09-security.md) | User accounts, roles, session tokens, deployment credentials and trust boundaries |
| [10. The generated web console](10-web-console.md) | Resource visibility, generated forms, persistent record views and UX constraints |
| [11. Recurring jobs and Java integration](11-jobs-and-java.md) | Scheduling, static method contracts, exceptions, dependency locks and host effects |

### Part III — Develop, review and ship

| Chapter | Subject |
| --- | --- |
| [12. Developer tooling and semantic analysis](12-tooling.md) | CLI, formatting, editor support, impact analysis and MCP |
| [13. Testing, diagnostics and reviewer-first development](13-testing-and-review.md) | Acceptance cases, repair workflow, permission testing and agent review |
| [14. Deploying and operating Jingle](14-deployment.md) | HTTPS, private network deployment, secrets, monitoring and release practice |
| [15. Capstone: Fieldwork CRM](15-capstone.md) | A complete guided case study with relationships, calculation, roles and failure cases |

### Part IV — Maintain the framework

| Chapter | Subject |
| --- | --- |
| [16. Inside Jingle](16-internals.md) | Java modules, source-to-runtime lifecycle and contribution discipline |
| [Appendix A. Developer desk reference](appendix-a-reference.md) | Syntax, CLI, response statuses, diagnostics, limits and glossary |
| [Appendix B. Exercises and suggested answers](appendix-b-exercises.md) | Assessment and manual practice problems across the book |

## How to use this book

- **If you have never written Jingle:** start at chapter 1; type the examples and intentionally break them. Do not skip the negative cases.
- **If you already develop Java or web applications:** skim chapters 1–3, then concentrate on Jingle's conventions, type and failure semantics, and persistence model.
- **If you review business applications:** read chapters 1, 3–7, 9, 12–13 and the capstone. You need not become a Java engineer to reason about a Jingle application, but you should understand what the runtime does on your behalf.
- **If you maintain the Java implementation:** read the language chapters first, then chapter 16 and the repository's [contribution workflow](../contributing.md).

**Conventions.** Shell commands are run from the repository root unless a chapter says otherwise. They use a POSIX shell and the checked-in launcher `./jingle`; on Windows use the Java JAR and adapt shell commands. A snippet explicitly called an excerpt is not a complete project. Labs use the existing [canonical examples](../README.md#examples) and [invalid fixtures](../../fixtures/invalid/); make scratch copies before editing or creating data. Expected outcomes are described against the cited source, not a guarantee about arbitrary installed versions.

**Scope.** This book documents implemented behavior at the edition's source baseline. The [language reference](../reference.md), [formal grammar](../../spec/v0.ebnf), executable examples and tests define exact contracts. The [v1 design proposal](../v1.md) and [reviewer-first RFC #40](https://github.com/Kerosene-Labs/jingle/issues/40) discuss future ideas, not current features. Where older prose differs from the current reference or implementation, the latter takes precedence.

**Verification.** This edition was checked against repository sources and existing example definitions; its commands and expected results are grounded in those examples and tests. A full Maven verification and end-to-end execution of all labs remain necessary before treating this edition as a tested release manual.

[Begin chapter 1 →](01-foundations.md)
