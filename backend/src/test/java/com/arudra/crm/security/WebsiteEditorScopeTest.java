package com.arudra.crm.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebsiteEditorScopeTest {

    private static boolean blocked(String path, String... authorities) {
        UserDetails user = User.withUsername("u@example.test").password("x").authorities(authorities).build();
        return JwtAuthenticationFilter.outsideWebsiteEditorScope(user, new MockHttpServletRequest("GET", path));
    }

    @Test
    void websiteEditorReachesOnlyWebsiteEndpoints() {
        String[] editor = {"ROLE_WEBSITE_EDITOR", "WEBSITE_READ", "WEBSITE_WRITE"};
        assertFalse(blocked("/api/website/products", editor));
        assertFalse(blocked("/api/uploads", editor));
        assertFalse(blocked("/api/auth/logout", editor));
        assertTrue(blocked("/api/leads", editor));
        assertTrue(blocked("/api/users", editor));
        assertTrue(blocked("/api/notifications/unread-count", editor));
        assertTrue(blocked("/api/website/../leads", editor));
    }

    @Test
    void otherAccountsAreNotAffected() {
        assertFalse(blocked("/api/leads", "ROLE_ADMIN"));
        assertFalse(blocked("/api/leads", "ROLE_EMPLOYEE"));
        assertFalse(blocked("/api/leads", "ROLE_EMPLOYEE", "ROLE_WEBSITE_EDITOR"));
    }
}
