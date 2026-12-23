# Chapter 10 — The generated web console

[Contents](README.md) · [Previous: Security](09-security.md) · [Next: Jobs and Java](11-jobs-and-java.md)

The web console lets a developer or business reviewer see a resource's behavior without constructing every form or table by hand. Treat it as a generated view of the application's contract, not a separate source of truth.

## 10.1 Web visibility

A resource declared with `web` participates in the generated console. Compare the persistent resources and explicitly declared endpoints in the [CRM example](../examples/crm/README.md). API-only resources do not automatically become console pages. Adding or removing web visibility changes the available human-facing navigation; it does not grant or revoke API authorization.

The UI is generated from the resource and endpoint descriptions. The framework supplies navigation, typed input controls, forms, record lists, record detail and create/edit/delete workflows. Relationship fields can be presented with record-selection controls, and choices with the allowed alternatives. A nonpersistent endpoint with query or body inputs can be represented as a generated operation form.

The generated UI is useful precisely because the resource definition is still the contract. When reviewing a form, navigate back to its declaration and ask which constraints and permissions produce what you see.

## 10.2 Use the directory console

Make a disposable database before operating the browser:

```sh
db="$(mktemp -d)/directory.sqlite"
./jingle db init docs/examples/directory --database "$db"
./jingle run docs/examples/directory --database "$db"
```

Open the HTTPS loopback URL printed by the server, usually https://127.0.0.1:8443/web. Trust the generated local certificate only after checking it against the path printed at startup. Explore Customers. Add a customer and revisit the customer record. Order is API-only in this example, so create an order using its API as in Chapter 7 rather than expecting an Orders console page. To see generated relationship selectors, use the CRM's web resources in Chapter 15. The forms perform real mutations; do not point this experiment at an existing customer database.

Try creating a duplicate email. Compare the visible validation message with the API response from Chapter 7. Observe which operation buttons the application actually offers. Public access is present in this example because its declarations permit it, not because the console is available.

## 10.3 Review from two perspectives

Developers can inspect the response shape, schema, access rules and framework diagnostics. A business reviewer may work from a different vocabulary:

| In the console | Corresponding review question |
| --- | --- |
| Required customer name | Must this be known at creation? |
| Active checkbox | Should new customers start active? |
| Customer relationship | Can an order ever be unrelated to a customer? |
| Delete action | Who may remove a record? What relationships constrain deletion? |
| Audit history | Who changed which record? Can the reviewer see enough evidence? |
| Endpoint input form | Are the inputs and resulting behavior intelligible? |

Compare ordinary users and administrators in the CRM lab from Chapter 9. Operations may be hidden or unavailable based on permissions. Verify direct HTTP behavior too: omitting a button is not sufficient enforcement.

## 10.4 UI implementation boundary

Jingle's console belongs to its Java framework implementation, not to a separate application-specific frontend in every Jingle project. The UI module supplies the rendering templates and infrastructure, including Pebble, Tailwind and htmx assets. A change to the generator can affect every application that uses it.

Inspect [WebUi](../../ui/src/main/java/com/kerosenelabs/jingle/ui/WebUi.java) only when studying framework internals; as an application developer, prefer the documented resource-level contract and avoid depending on internal markup or private CSS classes.

The [UI guide](../ui.md) identifies the supported UI surfaces and framework asset-building workflow. When modifying the framework itself, test multiple resource types, forms, accessibility and different authenticated roles rather than judging only one screenshot.

## 10.5 Review walkthrough

Choose an existing resource and conduct a short review with a non-programmer:

1. Read its field and access declarations together.
2. Ask the reviewer to predict the behavior of the form.
3. Open the console and enter a valid example and an invalid one.
4. Record any mismatch between the reviewer’s expectation and the actual result.
5. Identify whether the issue belongs to domain modeling, the user interface or the runtime.

Do not teach the reviewer to ignore a confusing declaration because an experienced engineer understands it. A readable contract is part of the product.

**Checkpoint:** identify the exact declaration that makes a resource visible and the separate declaration that permits one of its operations. Explain why a generated UI cannot guarantee that a domain rule is represented correctly.

For console behavior and frontend development, use the [UI guide](../ui.md).
