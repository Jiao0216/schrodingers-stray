package com.catrescue.api.security;

import com.catrescue.api.config.ShareAccessProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.http.Cookie;

import static org.assertj.core.api.Assertions.assertThat;

class ShareAccessFilterTest {

    private static final String PASSWORD = "test-pass";

    private static ShareAccessFilter filter() {
        ShareAccessProperties props = new ShareAccessProperties();
        props.setPassword(PASSWORD);
        return new ShareAccessFilter(props);
    }

    /** A request as it arrives through a tunnel: from loopback, with forwarding headers. */
    private static MockHttpServletRequest viaTunnel(String path) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-For", "203.0.113.7");
        req.addHeader("X-Forwarded-Proto", "https");
        return req;
    }

    private static MockHttpServletResponse run(MockHttpServletRequest req, MockFilterChain chain) throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter().doFilter(req, res, chain);
        return res;
    }

    @Test
    void homepageWithoutPasswordShowsPasswordPage() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse res = run(viaTunnel("/"), chain);
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getContentAsString()).contains("Test Access Password");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void apiWithoutPasswordIs401Json() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse res = run(viaTunnel("/api/v1/cats"), chain);
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getContentType()).startsWith("application/json");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void correctPasswordSetsSecureCookieAndRedirects() throws Exception {
        MockHttpServletRequest req = viaTunnel("/");
        req.setParameter("access_key", PASSWORD);
        MockHttpServletResponse res = run(req, new MockFilterChain());
        assertThat(res.getStatus()).isEqualTo(302);
        assertThat(res.getRedirectedUrl()).isEqualTo("/");
        String setCookie = res.getHeader("Set-Cookie");
        assertThat(setCookie).contains("cat_rescue_share_auth=").contains("HttpOnly").contains("Secure");
    }

    @Test
    void wrongPasswordStaysOnPasswordPage() throws Exception {
        MockHttpServletRequest req = viaTunnel("/");
        req.setParameter("access_key", "nope");
        MockHttpServletResponse res = run(req, new MockFilterChain());
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getHeader("Set-Cookie")).isNull();
    }

    @Test
    void cookieFromLoginOpensApi() throws Exception {
        MockHttpServletRequest login = viaTunnel("/");
        login.setParameter("access_key", PASSWORD);
        String setCookie = run(login, new MockFilterChain()).getHeader("Set-Cookie");
        String token = setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));

        MockHttpServletRequest api = viaTunnel("/api/v1/cats");
        api.setCookies(new Cookie("cat_rescue_share_auth", token));
        MockFilterChain chain = new MockFilterChain();
        run(api, chain);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void localSidecarWithoutForwardingHeadersPasses() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/cats");
        req.setRemoteAddr("127.0.0.1");
        MockFilterChain chain = new MockFilterChain();
        run(req, chain);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void healthCheckIsOpen() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        run(viaTunnel("/actuator/health"), chain);
        assertThat(chain.getRequest()).isNotNull();
    }
}
