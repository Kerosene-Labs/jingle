# Give people a console for your app

`jingle run` serves a web console at `/web` for the people who use your app. It needs no UI code. Jingle reads the checked program and turns each `web resource` into a section and each endpoint into an action such as **Add item** or **Find report**. The pages never show paths, HTTP methods, status codes or source locations. For those, use [`inspect` and `eval`](reference.md#command-line) or [MCP](resources.md#connect-an-agent-over-mcp).

Jingle renders the pages on the server with [htmx](https://htmx.org) and [Tailwind CSS](https://tailwindcss.com). Nothing is generated on disk and no Node.js installation is needed.

```sh
./jingle run docs/examples/store
```

Open the `Web UI:` URL from the startup output. Your browser will warn about the [temporary certificate](getting-started.md#serve-the-program-locally), because it is not in your system trust store. Choose **Add item**, enter a title and a quantity and select the button. The console answers **Item added** with the details.

**Actions are real.** An endpoint that calls a [Java method](java.md) with side effects performs them. The console has no sign-in, so keep the server on loopback with sample data.

## Choose what people see

Put `web` before `resource` to show it in the console. A plain `resource` is API only, and its console address returns 404.

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"

web resource Report
    endpoint GET "/{name}" returns Summary
        allow public
        accepts name as Text from path
        return {"label": label(name)} with 200
```

`web` does not control access. The `allow` line in each endpoint does. In the [catalog](examples/catalog/), `Report` appears in the console and `Health` does not, while `/api/reports/{name}` and `/api/health` both answer anyone.

## Names

The console takes its words from your source. Clear resource, path and field names give clear pages.

| In your source | In the console |
| --- | --- |
| `name = "Corner store"` in [jingle.toml](reference.md#project-settings) | **Corner store** at the top of each page |
| Project directory `order_desk`, without a name in `jingle.toml` | **Order desk** |
| First path segment, `/order_items` | Section **Order items** at `/web/order_items` |
| `GET` without inputs | **View items**, loaded with the page |
| `GET` with inputs | **Find item** for one, **Find items** for a list |
| `POST` | **Add item** |
| `PATCH`, or `PUT` on its own | **Update item** |
| `PUT` beside a `PATCH` on the same path | **Replace item** |
| `DELETE` | **Delete item**, which asks first |
| `POST "/{id}/cancel"` | **Cancel** |
| Field `unit_price` | **Unit price** |
| Input `id` | **Item ID** |

If two actions in a section would share a name, the later one gets a number. Each action has an address built from its name, such as `/web/items/add-item`. It stays the same until you rename something. `/web` lists every section, or opens the only one.

## Forms and results

`Text` and `Integer` inputs use a text box, and `Boolean` offers yes or no. A list of scalars takes one entry per line. Other lists and objects ask for JSON, so prefer simple inputs in the endpoints that people use.

Problems appear beside the field and keep what was typed. Empty `Text` inputs are accepted except in a path. To require one, check it in the endpoint and return a 400 with an `error` or `message` field. The console shows that text to the person.

Results show labelled details, and lists of objects become tables. `true` and `false` read as Yes and No. Forms work without JavaScript, in which case the answer arrives as a full page.

## Request checks

- Browsers let any website submit a form to your server. The console refuses a form sent from another site with 403, based on the `Sec-Fetch-Site` header. Clients such as `curl` do not send the header and are accepted. The `/api` routes require `application/json`, which a cross-site form cannot send.
- Pages set a Content Security Policy that allows only bundled scripts and styles. Values from requests and responses are escaped.
- Form bodies must be UTF-8 `application/x-www-form-urlencoded` up to 1 MiB. Others fail with 400, 413 or 415.
- A page carries the status of the endpoint behind it. A 204 cannot have a body, so the page is a 200.
- The [server log](reference.md#server-log) records a fixed route such as `/web/{section}/{action}`. It never contains names, queries or form values.

## Change the console

The [ui module](../ui/) depends only on the interpreter. [WebUi](../ui/src/main/java/com/kerosenelabs/jingle/ui/WebUi.java) routes requests, [Console](../ui/src/main/java/com/kerosenelabs/jingle/ui/Console.java) names the sections and actions, [HtmlRenderer](../ui/src/main/java/com/kerosenelabs/jingle/ui/HtmlRenderer.java) writes the pages and [RequestBuilder](../ui/src/main/java/com/kerosenelabs/jingle/ui/RequestBuilder.java) turns a form into an API request. Run its tests with `./mvnw -pl ui -am clean verify`.

Two files are bundled in the JAR and served from `/web/_assets/`:

| File | Source |
| --- | --- |
| `htmx.min.js` | Unmodified `dist/htmx.min.js` from [htmx.org 2.0.11](https://www.npmjs.com/package/htmx.org/v/2.0.11), 0BSD license |
| `styles.css` | Compiled by Tailwind CSS 4.3.5, MIT license, from [styles.css](../ui/src/main/tailwind/styles.css) and the classes in HtmlRenderer |

The Maven build does not run Tailwind. After using a new class in HtmlRenderer, rebuild the stylesheet from the repository root with Node.js and commit the result. `WebUiTest` fails when a rendered class is missing from it. Page links to both files carry a hash of their contents, so browsers fetch them again after an upgrade.

```sh
work=$(mktemp -d)
npm install --prefix "$work" --ignore-scripts tailwindcss@4.3.5 @tailwindcss/cli@4.3.5
NODE_PATH="$work/node_modules" "$work/node_modules/.bin/tailwindcss" --minify \
  -i ui/src/main/tailwind/styles.css \
  -o ui/src/main/resources/com/kerosenelabs/jingle/ui/assets/styles.css
```
