package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;

/**
 * Evaluates declarative access rules ({@code public}, default {@code authenticated}, or {@code role "..."}) for {@code /web} requests
 * using {@link WebUi#requiredAccess(String, String)} and logs only sanitized static route categories.
 * JSON API routes enforce their {@code allow} rules directly inside {@link Program#evaluate(Program.Input)}.
 */
final class AccessPolicy {
    private final ServerLog log;

    /**
     * Creates an access policy enforcer backed by {@code log}.
     *
     * @param log structured server event logger
     */
    AccessPolicy(ServerLog log) {
        this.log = log;
    }

    /**
     * Enforces the declarative access rule for a {@code /web} request.
     *
     * @param activeUi           active web UI instance
     * @param id                 request ID
     * @param method             HTTP method
     * @param target             raw request target
     * @param request            incoming HTTP request
     * @param principal          resolved caller principal
     * @param canRedirectToLogin {@code true} when built-in login routes are enabled
     * @param hsts               {@code true} to emit Strict-Transport-Security headers
     * @param started            request start timestamp from {@link System#nanoTime()}
     * @return denial/redirect {@link HttpResponse}, or {@code null} if access is permitted
     */
    HttpResponse enforceWeb(WebUi activeUi, String id, String method, String target, HttpRequest request,
                            Program.Principal principal, boolean canRedirectToLogin, boolean hsts, long started) {
        String required = activeUi.requiredAccess(method, target);
        if (principal.allows(required)) return null;
        String safeRoute = LocalServer.webRoute(target);
        boolean hx = "true".equalsIgnoreCase(request.getHeader("HX-Request"));
        if (!principal.isAuthenticated()) {
            if (canRedirectToLogin && method.equals("GET") && !hx) {
                var headers = LocalServer.responseHeaders(id, true, hsts);
                headers.put("Location", Program.WEB_PREFIX + "/login");
                log.webRequest(id, method, safeRoute, 302, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.FOUND).build();
            }
            if (canRedirectToLogin && hx) {
                var headers = LocalServer.responseHeaders(id, true, hsts);
                headers.put("HX-Redirect", Program.WEB_PREFIX + "/login");
                log.webRequest(id, method, safeRoute, 401, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.UNAUTHORIZED).build();
            }
            var page = activeUi.failure(401, hx, principal);
            var headers = LocalServer.responseHeaders(id, true, hsts);
            headers.putAll(page.headers());
            log.webRequest(id, method, safeRoute, 401, System.nanoTime() - started);
            return new HttpResponse.Builder().headers(headers).status(HttpStatus.UNAUTHORIZED)
                    .contentType(MimeType.TEXT_HTML).content(page.body()).build();
        }
        var page = activeUi.failure(403, hx, principal);
        var headers = LocalServer.responseHeaders(id, true, hsts);
        headers.putAll(page.headers());
        log.webRequest(id, method, safeRoute, 403, System.nanoTime() - started);
        return new HttpResponse.Builder().headers(headers).status(HttpStatus.FORBIDDEN)
                .contentType(MimeType.TEXT_HTML).content(page.body()).build();
    }
}
