# Chapter 6 — Designing REST APIs

[Contents](README.md) · [Previous](05-functions-and-control-flow.md) · [Next](07-persistence.md)

## 6.1 Routing is a declaration

An endpoint declares an HTTP method and a path relative to its resource. Supported methods: GET, POST, PUT, PATCH and DELETE. A path uses literal segments and uniquely named placeholders, e.g. `"/{id}"`. At runtime the whole resource is mounted under `/api`.

Methods distinguish otherwise identical paths. Overlapping templates for the same method are rejected, even when path bindings have different types. Do not rely on declaration order to disambiguate `/current` and `/{id}`. Create an unambiguous path or use a separate resource.

| Resource relative path | Example mounted path |
| --- | --- |
| `Greeting` + `GET "/{name}"` | `GET /api/greetings/Ada` |
| `Item` + `POST "/"` | `POST /api/items` |
| `Item` + `PATCH "/{id}"` | `PATCH /api/items/7` |

## 6.2 Input binding

Jingle knows the source of each input before a request is handled.

```jingle
accepts name as Text from path
accepts visits as Number from query
```

These lines from the Greeting resource require both bindings. A path input must match one unique route placeholder; GET cannot accept body bindings. Query keys are exact and all declared inputs are required. Duplicate or unknown query keys and malformed encodings are rejected.

A body input reads a field from a JSON object. For the [Item](../examples/store/resources/items/item.jgl) POST endpoint, the declared `title` and `quantity` become the required body fields. Unknown fields, duplicate keys, missing keys, wrong types and unexpected bodies fail validation. Use `application/json` for HTTP body writes. JSON path/query/body binding is not itself authorization or business validation.

The API boundary is intentionally strict. If a client needs to send a field that the server does not understand yet, publish a deliberate contract change rather than relying on silent field dropping.

## 6.3 Response contracts

The [Report](../examples/catalog/resources/reports/report.jgl) endpoint's `returns Summary` on the endpoint header is checked against all its 200 branches. Missing, additional or incorrectly typed keys fail checking (`JGL204`). A 400 business error is not forced to have the same shape as the successful response.

The explicit status syntax is `return {...} with STATUS`. Current source allows 200, 201 for POST/PUT, 204 with an empty object, 400, 404 and 409. Runtime failures can produce other statuses, including authentication or transport failures; do not assume every possible HTTP code is valid in a source return.

| Method | Usual application intent |
| --- | --- |
| GET | Read or calculate without modifying state |
| POST | Create or perform an action |
| PUT | Full replacement |
| PATCH | Partial update |
| DELETE | Remove |

The interpreter does not automatically guarantee that a custom GET calling Java has no side effects. It is the developer's responsibility to keep the HTTP method faithful to the operation and review Java effects.

## 6.4 Lab: requests without a server

The Store example is a stateless demonstration, not a persistent inventory system.

```sh
./jingle eval docs/examples/store /api/items --method POST --body '{"title":"Desk","quantity":3}'
./jingle eval docs/examples/store /api/items/7 --method PATCH --body '{"active":true}'
./jingle eval docs/examples/store /api/items/7 --method DELETE
./jingle eval docs/examples/store /api/items/7
```

Expected outcomes: 201 with title and quantity, 200 with ID and active flag, 204, then 405 since no GET matches. Repeat POST with `"quantity":"3"` and then with an extra body field. Both fail at the binding boundary. Neither creates a database record, because nothing in this example declares persistence.

## 6.5 OpenAPI and clients

The live runtime exposes an OpenAPI 3.1 description at `/openapi.json`. It derives operations from the checked application, including the supported resource inputs/response metadata; access to the document can itself require authentication. The spec is useful for discovering the external contract and client development. It does not prove what a Java library does or express every business condition.

Use a local public sample to inspect both:

```sh
./jingle inspect docs/examples/catalog
./jingle run docs/examples/catalog --port 0
```

With the printed base URL and cert path (chapter 2), request `"$base/openapi.json"` using `curl --cacert "$cert"`. Compare the mounted operation, the path parameter and response contract with the source. Look for what the spec cannot tell you, such as the exact label prefix.

## 6.6 Review checklist

- Is the method appropriate for its effects?
- Is the mounted route unambiguous?
- Are all input types, locations and units correct?
- Is the response type declared when clients need a stable shape?
- Are malformed input, business refusal, missing data and conflict distinguishable?
- Is the access rule intentional rather than accidentally public?

See [request handling](../reference.md#request-handling) for exact status/error mappings.

**Checkpoint:** Design, on paper, a read-only endpoint that evaluates a quotation. Name its allowed caller, required inputs, successful data and invalid cases before writing syntax.
