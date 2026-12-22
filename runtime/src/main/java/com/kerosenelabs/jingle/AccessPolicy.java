package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.constant.HttpStatus;

/**
 * Evaluates declarative access rules ({@code public}, default {@code authenticated}, or {@code role "..."}) for {@code /web} requests
 * using {@link WebUi#requiredAccess(String, String)} and logs only sanitized static route categories.
 * JSON API routes enforce their {@code allow} rules directly inside {@link Program#evaluate(Program.Input)}.
 */
final class AccessPolicy {
    private final ServerLog log;

    AccessPolicy(ServerLog log) {
        this.log = log;
    }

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
            log.webRequest(id, method, safeRoute, 401, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.UNAUTHORIZED, "authentication_required", true, false, hsts);
        }
        log.webRequest(id, method, safeRoute, 403, System.nanoTime() - started);
        return LocalServer.failure(id, HttpStatus.FORBIDDEN, "forbidden", true, false, hsts);
    }
}
