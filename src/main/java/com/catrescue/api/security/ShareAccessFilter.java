package com.catrescue.api.security;

import com.catrescue.api.config.ShareAccessProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseCookie;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;

/**
 * Lightweight shared-password gate for temporary friend testing.
 *
 * Usage:
 * 1) Configure password in env: CAT_RESCUE_SHARE_PASSWORD=...
 * 2) Enable gate: CAT_RESCUE_SHARE_ENABLED=true
 * 3) Share link: https://your-domain/?access_key=the-password
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ShareAccessFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ShareAccessFilter.class);

    private final ShareAccessProperties props;

    public ShareAccessFilter(ShareAccessProperties props) {
        this.props = props;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null) {
            return true;
        }
        String method = request.getMethod();
        if (method != null && HttpMethod.OPTIONS.matches(method)) {
            return true;
        }
        String p = path.toLowerCase(Locale.ROOT);
        return p.startsWith("/actuator/health")
                || p.startsWith("/error")
                || isLocalSidecar(request);
    }

    /**
     * cat-agent runs on this machine and calls the API directly. A request that came through a proxy or tunnel
     * (cloudflared, nginx) also arrives from loopback, but carries forwarding headers, so it is still gated.
     */
    private static boolean isLocalSidecar(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        boolean loopback = "127.0.0.1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote) || "::1".equals(remote);
        return loopback
                && request.getHeader("X-Forwarded-For") == null
                && request.getHeader("Cf-Connecting-Ip") == null
                && request.getHeader("Forwarded") == null;
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    )
            throws ServletException, IOException {
        String configuredPassword = props.getPassword() == null ? "" : props.getPassword().trim();
        // A non-blank password gates the whole site (pages and API), even when the enabled flag is not set,
        // so a partially loaded environment cannot expose it.
        if (configuredPassword.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        String expectedToken = sha256Hex(configuredPassword);
        String cookieToken = readCookie(request, props.getCookieName());
        if (safeEquals(expectedToken, cookieToken)) {
            filterChain.doFilter(request, response);
            return;
        }

        boolean api = path != null && path.toLowerCase(Locale.ROOT).startsWith("/api/");
        String submitted = firstNonBlank(
                request.getParameter("access_key"),
                request.getParameter("password")
        );
        if (!api && submitted != null && safeEquals(configuredPassword, submitted.trim())) {
            boolean https = request.isSecure()
                    || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"));
            ResponseCookie cookie = ResponseCookie.from(props.getCookieName(), expectedToken)
                    .path("/")
                    .httpOnly(true)
                    .secure(https)
                    .sameSite("Lax")
                    .maxAge(Duration.ofDays(7))
                    .build();
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
            // Drop access_key from the URL after login.
            response.sendRedirect(path == null || path.isBlank() ? "/" : path);
            return;
        }

        if (api) {
            log.info("Share gate refused {} {} host={} origin={} referer={} cookies={} remote={} forwarded={}",
                    request.getMethod(), path, request.getHeader("Host"), request.getHeader("Origin"),
                    request.getHeader("Referer"), cookieNames(request), request.getRemoteAddr(),
                    request.getHeader("X-Forwarded-For") != null || request.getHeader("Cf-Connecting-Ip") != null);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json; charset=UTF-8");
            response.getWriter().write("{\"success\":false,\"error\":\"Access password required. Reload the page and sign in.\"}");
            return;
        }
        renderPasswordPage(response, path);
    }

    private static void renderPasswordPage(HttpServletResponse response, String path) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("text/html; charset=UTF-8");
        String action = escapeHtml(path == null || path.isBlank() ? "/" : path);
        String html = """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>Test Access</title>
                  <style>
                    body { font-family: Arial, sans-serif; background:#0b1020; color:#e2e8f0; display:flex; min-height:100vh; margin:0; align-items:center; justify-content:center; }
                    .box { width:min(420px,92vw); background:#111827; border:1px solid #334155; border-radius:12px; padding:18px; }
                    h1 { margin:0 0 8px; font-size:18px; }
                    p { margin:0 0 14px; color:#94a3b8; font-size:13px; }
                    input { width:100%; padding:10px; border-radius:8px; border:1px solid #475569; background:#0f172a; color:#e2e8f0; }
                    button { margin-top:12px; width:100%; border:0; border-radius:8px; padding:10px; background:#22d3ee; color:#0f172a; font-weight:700; cursor:pointer; }
                    small { display:block; margin-top:10px; color:#64748b; }
                  </style>
                </head>
                <body>
                  <form class="box" method="get" action="__ACTION__">
                    <h1>Test Access Password</h1>
                    <p>Please enter the temporary password shared by the author.<br/>请输入作者提供的临时访问密码。</p>
                    <input type="password" name="access_key" placeholder="Password / 密码" required />
                    <button type="submit">Enter / 进入</button>
                    <small>Protected test mode is enabled.</small>
                  </form>
                </body>
                </html>
                """;
        response.getWriter().write(html.replace("__ACTION__", action));
    }

    /** Cookie names only (never values), for the refusal log. */
    private static String cookieNames(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null || cookies.length == 0) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        for (Cookie c : cookies) {
            sb.append(sb.length() == 0 ? "" : ",").append(c.getName());
        }
        return sb.toString();
    }

    private static String readCookie(HttpServletRequest request, String cookieName) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (cookieName.equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static boolean safeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] out = d.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(String.format(Locale.ROOT, "%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#039;");
    }
}
