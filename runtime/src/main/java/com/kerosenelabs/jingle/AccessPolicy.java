package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.orm.AuthStore;
import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.constant.HttpStatus;

import java.io.IOException;
import java.util.function.Supplier;

/** Evaluates declarative {@code allow public|authenticated|role "..."} rules for API and {@code /web} requests. */
final class AccessPolicy {
    private final AuthStore auth;
    private final Supplier<Program> programSupplier;
    private final ServerLog log;
    private final boolean noStore;

    AccessPolicy(AuthStore auth, Supplier<Program> programSupplier, ServerLog log, boolean noStore) {
        this.auth = auth;
        this.programSupplier = programSupplier;
        this.log = log;
        this.noStore = noStore;
    }

    HttpResponse enforceApi(String id, String method, String target, HttpRequest request, long started) {
        String required = requiredAccess(method, target);
        if (required == null || required.equals("public")) return null;
        return enforce(id, method, target, request, required, false, started);
    }

    HttpResponse enforceWeb(String id, String method, String target, HttpRequest request, long started) {
        String required = requiredWebAccess(method, target);
        if (required == null || required.equals("public")) return null;
        boolean hx = "true".equalsIgnoreCase(request.getHeader("HX-Request"));
        return enforce(id, method, target, request, required, method.equals("GET") && !hx, started);
    }

    private HttpResponse enforce(String id, String method, String target, HttpRequest request,
                                 String required, boolean redirectToLogin, long started) {
        try {
            String token = AuthHandler.extractToken(request);
            var user = auth.findSession(token);
            if (user.isEmpty()) {
                log.webRequest(id, method, target, 401, System.nanoTime() - started);
                if (redirectToLogin) {
                    var headers = LocalServer.responseHeaders(id, noStore);
                    headers.put("Location", Program.WEB_PREFIX + "/login");
                    headers.put("Cache-Control", "no-store");
                    return new HttpResponse.Builder().headers(headers).status(HttpStatus.FOUND).build();
                }
                return LocalServer.failure(id, HttpStatus.UNAUTHORIZED, "authentication_required", noStore);
            }
            if (required.startsWith("role:")) {
                String expectedRole = required.substring("role:".length());
                if (!expectedRole.equals(user.get().role())) {
                    log.webRequest(id, method, target, 403, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.FORBIDDEN, "forbidden", noStore);
                }
            }
            return null;
        } catch (IOException error) {
            log.requestFailed(id, method, target, error, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", noStore);
        }
    }

    private String requiredAccess(String method, String target) {
        Program program = programSupplier.get();
        if (program == null) return null;
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        for (var route : Inspection.of(program).routes()) {
            if (route.method().equals(method) && matchesRoute(route.path(), path)) {
                return route.access();
            }
        }
        return null;
    }

    private String requiredWebAccess(String method, String target) {
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        if (!path.startsWith(Program.WEB_PREFIX + "/")) return null;
        String rest = path.substring((Program.WEB_PREFIX + "/").length());
        if (rest.startsWith("_assets/") || rest.equals("_empty") || rest.equals("login") || rest.equals("logout")) {
            return null;
        }
        int createIdx = rest.indexOf("/_create");
        if (createIdx > 0 && createIdx + "/_create".length() == rest.length()) {
            return requiredAccess("POST", Program.API_PREFIX + "/" + rest.substring(0, createIdx));
        }
        int recIdx = rest.indexOf("/_record/");
        if (recIdx > 0) {
            String slug = rest.substring(0, recIdx);
            String after = rest.substring(recIdx + "/_record/".length());
            if (after.endsWith("/delete")) {
                String recId = after.substring(0, after.length() - "/delete".length());
                return requiredAccess("DELETE", Program.API_PREFIX + "/" + slug + "/" + recId);
            }
            String apiMethod = method.equals("POST") ? "PUT" : "GET";
            return requiredAccess(apiMethod, Program.API_PREFIX + "/" + slug + "/" + after);
        }
        return requiredAccess("GET", Program.API_PREFIX + "/" + rest);
    }

    private static boolean matchesRoute(String template, String actual) {
        String[] expectedParts = template.split("/", -1);
        String[] actualParts = actual.split("/", -1);
        if (expectedParts.length != actualParts.length) return false;
        for (int i = 0; i < expectedParts.length; i++) {
            String exp = expectedParts[i];
            if (exp.startsWith("{") && exp.endsWith("}")) {
                if (actualParts[i].isEmpty()) return false;
                continue;
            }
            if (!exp.equals(actualParts[i])) return false;
        }
        return true;
    }
}
