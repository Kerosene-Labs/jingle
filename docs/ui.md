# Web Console

`jingle run` serves a built-in web console at `/web` with no UI code to write or build. Jingle reads your checked program and turns every `web resource` into a section and every endpoint into a form-based action (such as **Add item** or **Find report**).

The console hides raw HTTP paths, methods, status codes, and source locations—it is built for the people using your app. For developer/agent views, use [`jingle inspect` and `eval`](reference.md#command-line) or [MCP](resources.md#connect-an-agent-over-mcp).

Pages are server-rendered with [htmx](https://htmx.org) and [Tailwind CSS](https://tailwindcss.com). No Node.js runtime or generated frontend files are needed.

## Try it

```sh
./jingle run docs/examples/store
```

Open the printed `Web UI:` URL (accepting the [temporary local certificate](getting-started.md#serve-the-program-locally)). Select **Add item**, fill in a title and quantity, and submit.

> **Actions are real.** Endpoints with side effects (like SQLite writes or Java calls) execute normally when submitted from the console. Keep local development servers on loopback with sample data.

## Choose what people see

Prefix a resource declaration with `web` to expose it in `/web`. A plain `resource` stays API-only and returns `404` under `/web`.

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"

web resource Report
    endpoint GET "/{name}" returns Summary
        allow public
        accepts name as Text from path
        return {"label": label(name)} with 200
```

`web` only controls console visibility—it does **not** change API access. In the [catalog example](examples/catalog/), `Report` appears in `/web` while `Health` does not, yet both `/api/reports/{name}` and `/api/health` serve public requests.

## How names map to the UI

Clear resource, path, and field names automatically produce clear pages:

| In your source | In the console |
| --- | --- |
| `name = "Corner store"` in [`jingle.toml`](reference.md#project-settings) | **Corner store** in the header |
| Directory `order_desk` (no `jingle.toml`) | **Order desk** |
| First path segment `/order_items` | Section **Order items** at `/web/order_items` |
| `GET` with no inputs | **View items** (loads automatically with the page) |
| `GET` with inputs | **Find item** (single) or **Find items** (list) |
| `POST` | **Add item** |
| `PATCH`, or `PUT` alone | **Update item** |
| `PUT` alongside `PATCH` on the same path | **Replace item** |
| `DELETE` | **Delete item** (prompts for confirmation first) |
| `POST "/{id}/cancel"` | **Cancel** |
| Field `unit_price` | **Unit price** |
| Input `id` | **Item ID** |

Duplicate action names within a section are numbered automatically. Action URLs follow the generated name (for example `/web/items/add-item`). Visiting `/web` lists all sections—or redirects straight to the only section if there is just one.

## Forms and results

- `Text`, `Number`, `Email`, `URL`, `Timestamp`, and `Decimal` inputs render as text fields; `Boolean` renders as yes/no.
- Lists of scalars take one entry per line; nested lists and objects accept JSON.
- Validation errors appear next to the field and preserve typed input.
- Empty `Text` values are allowed except in path parameters. To reject blank input, check it in your endpoint and return `400` with an `error` or `message` field—the console displays that message directly.
- Responses render as labelled key/value details; lists of objects render as tables; booleans display as **Yes** / **No**.
- Forms work without JavaScript (returning a full page).

## Security and request checks

- **Cross-site protection:** Console writes check `Sec-Fetch-Site` and reject cross-site browser submissions with `403`. Non-browser clients like `curl` without that header are still accepted.
- **Strict CSP & escaping:** Pages set a Content Security Policy allowing only bundled scripts and styles; all request and response values are HTML-escaped.
- **Body limits:** Form submissions must be UTF-8 `application/x-www-form-urlencoded` up to 1 MiB (otherwise `400`, `413`, or `415`).
- **Status mapping:** Pages mirror the underlying endpoint status, except `204` renders as `200` (since a `204` response cannot carry a body).
- **Safe logging:** The [server log](reference.md#server-log) records fixed route templates such as `/web/{section}/{action}`—never raw inputs or form values.

## Customize or rebuild assets

The [`ui` module](../ui/) depends only on `interpreter`:

- [`WebUi`](../ui/src/main/java/com/kerosenelabs/jingle/ui/WebUi.java) — HTTP routing for `/web`
- [`Console`](../ui/src/main/java/com/kerosenelabs/jingle/ui/Console.java) — section and action naming
- [`HtmlRenderer`](../ui/src/main/java/com/kerosenelabs/jingle/ui/HtmlRenderer.java) — server-rendered HTML templates
- [`RequestBuilder`](../ui/src/main/java/com/kerosenelabs/jingle/ui/RequestBuilder.java) — maps form data to API requests

Run module tests with `./mvnw -pl ui -am clean verify`.

Bundled assets served from `/web/_assets/` (with content-hashed URLs):

| File | Source |
| --- | --- |
| `htmx.min.js` | Unmodified `dist/htmx.min.js` from [htmx.org 2.0.11](https://www.npmjs.com/package/htmx.org/v/2.0.11) (0BSD) |
| `console.js` | Drawer slide-in/slide-out transitions, Escape handling, and the custom confirmation modal that intercepts `hx-confirm` |
| `styles.css` | Compiled with Tailwind CSS 4.3.5 (MIT) from [`styles.css`](../ui/src/main/tailwind/styles.css) and classes used in `HtmlRenderer` |

Maven does not run Tailwind automatically. If you add new utility classes to `HtmlRenderer`, rebuild and commit `styles.css` (`WebUiTest` fails if a rendered class is missing):

```sh
work=$(mktemp -d)
npm install --prefix "$work" --ignore-scripts tailwindcss@4.3.5 @tailwindcss/cli@4.3.5
NODE_PATH="$work/node_modules" "$work/node_modules/.bin/tailwindcss" --minify \
  -i ui/src/main/tailwind/styles.css \
  -o ui/src/main/resources/com/kerosenelabs/jingle/ui/assets/styles.css
```
