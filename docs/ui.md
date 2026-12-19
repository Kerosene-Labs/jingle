# Explore a service in the browser

`jingle run` serves a web UI next to your API. It reads the checked program, so every resource, type and route appears without any UI code in your source. Jingle renders the pages on the server with [htmx](https://htmx.org) and [Tailwind CSS](https://tailwindcss.com). Nothing is generated on disk and no Node.js installation is needed.

```sh
./jingle run docs/examples/writes.jgl
```

Open the `Web UI:` URL from the startup output. Your browser will warn about the [temporary certificate](getting-started.md#serve-the-program-locally), because it is not in your system trust store. Choose `POST /api/items`, enter a title and a quantity and select **Execute POST**. The result shows `HTTP 201`, the fields of the response and its raw JSON.

**Executing a route runs it.** An endpoint that calls a [Java method](java.md) with side effects performs them. Keep the server on loopback with sample data. The UI has no sign-in.

## Pages

| Path | Shows |
| --- | --- |
| `/web` | Every resource, type and route. `/` redirects here |
| `/web/resources/{name}` | The routes of a resource with its owned and returned types |
| `/web/types/{name}` | The fields of a type and the routes that return it |
| `/web/routes/{index}` | The inputs of a route, a form to call it and the latest result |

The index is the position of the route in `jingle inspect`, counted from zero. It can change when you edit the source, so do not bookmark it. JSON endpoints keep their own prefix, `/api`. The [request rules](reference.md#request-handling) describe how declared paths are mounted.

## Forms

Path, query and body inputs each get a field. `Integer` uses a number field, `Boolean` a menu and `List of …` a JSON text area. To send a body the form cannot express, such as one with an unknown key, open **Raw JSON override**. A value there replaces all the body fields.

Empty `Text` body fields are sent as empty strings. Empty fields of other body types are left out, so Jingle reports `missing_input`. Forms work without JavaScript, in which case the result arrives as a full page.

The UI response carries the status of the API response. A 204 cannot have a body, so the UI answers 200 and shows `HTTP 204` in the result.

## Request checks

- Browsers let any website submit a form to your server. The UI refuses a form sent from another site with 403 and `cross_site_request`, based on the `Sec-Fetch-Site` header. Clients such as `curl` do not send the header and are accepted. The `/api` routes require `application/json`, which a cross-site form cannot send.
- Pages set a Content Security Policy that allows only bundled scripts and styles. Values from requests and responses are escaped.
- Form bodies must be UTF-8 `application/x-www-form-urlencoded` up to 1 MiB. Others fail with 400, 413 or 415.
- The [server log](reference.md#server-log) records a fixed route such as `/web/routes/{index}/run`. It never contains names, queries or form values.

## Change the UI

The [ui module](../ui/) depends only on the interpreter. [WebUi](../ui/src/main/java/com/kerosenelabs/jingle/ui/WebUi.java) routes requests, [HtmlRenderer](../ui/src/main/java/com/kerosenelabs/jingle/ui/HtmlRenderer.java) writes the pages and [RequestBuilder](../ui/src/main/java/com/kerosenelabs/jingle/ui/RequestBuilder.java) turns a form into an API request. Run its tests with `./mvnw -pl ui -am clean verify`.

Two files are bundled in the JAR and served from `/web/_assets/`:

| File | Source |
| --- | --- |
| `htmx.min.js` | Unmodified `dist/htmx.min.js` from [htmx.org 2.0.11](https://www.npmjs.com/package/htmx.org/v/2.0.11), 0BSD license |
| `styles.css` | Compiled by Tailwind CSS 4.3.5, MIT license, from [styles.css](../ui/src/main/tailwind/styles.css) and the classes in HtmlRenderer |

The Maven build does not run Tailwind. After using a new class in HtmlRenderer, rebuild the stylesheet from the repository root with Node.js and commit the result. `WebUiTest` fails when a rendered class is missing from it.

```sh
work=$(mktemp -d)
npm install --prefix "$work" --ignore-scripts tailwindcss@4.3.5 @tailwindcss/cli@4.3.5
NODE_PATH="$work/node_modules" "$work/node_modules/.bin/tailwindcss" --minify \
  -i ui/src/main/tailwind/styles.css \
  -o ui/src/main/resources/com/kerosenelabs/jingle/ui/assets/styles.css
```
