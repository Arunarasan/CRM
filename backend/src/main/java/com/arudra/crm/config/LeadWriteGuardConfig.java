package com.arudra.crm.config;

import com.arudra.crm.entity.User;
import com.arudra.crm.security.CurrentUserService;
import com.arudra.crm.service.LeadAccessService;
import com.arudra.crm.service.LeadAccessService.Right;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Employees hold LEAD_WRITE for their field work, so the endpoint permissions alone would let them
 * change any lead. This narrows every change to an existing lead by a non-admin (see LeadAccessService).
 */
@Configuration
public class LeadWriteGuardConfig implements WebMvcConfigurer, HandlerInterceptor {

    private static final Pattern LEAD_PATH = Pattern.compile("/api/leads/(\\d+)(?:/([^/]+))?.*");
    /** Anyone may add these to any lead; changing or removing them needs edit rights. */
    private static final Set<String> ADDABLE = Set.of("documents", "notes", "follow-ups", "communications");

    private final LeadAccessService access;
    private final CurrentUserService currentUserService;

    public LeadWriteGuardConfig(@Lazy LeadAccessService access, @Lazy CurrentUserService currentUserService) {
        this.access = access;
        this.currentUserService = currentUserService;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/leads/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String method = request.getMethod();
        if ("GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method)) return true;
        Matcher m = LEAD_PATH.matcher(request.getRequestURI().substring(request.getContextPath().length()));
        if (!m.matches()) return true;
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) return true;
        User user = currentUserService.getCurrentUser();
        if (user == null) return true; // the security chain rejects it

        Long leadId = Long.valueOf(m.group(1));
        String part = m.group(2) == null ? "" : m.group(2);
        if (!allowed(method, part, leadId, user, request.getParameter("status"))) {
            throw new AccessDeniedException("You don't have permission to do this on the lead. Ask your admin.");
        }
        return true;
    }

    private boolean allowed(String method, String part, Long leadId, User user, String status) {
        if (ADDABLE.contains(part)) return "POST".equals(method) || access.canEdit(leadId, user);
        return switch (part) {
            case "" -> "DELETE".equals(method) ? access.has(user, Right.DELETE) : access.canEdit(leadId, user);
            case "later", "referral", "stage", "location" -> access.canEdit(leadId, user);
            case "assignments", "team", "lead-manager" -> access.has(user, Right.TEAM);
            case "convert", "convert-full" -> access.has(user, Right.CONVERT);
            case "lost", "win-back", "reopen" -> access.has(user, Right.CLOSE);
            case "undo-conversion", "created-by" -> false;
            case "status" -> "Lost".equalsIgnoreCase(status) || "Cancelled".equalsIgnoreCase(status)
                    ? access.has(user, Right.CLOSE) : access.onOpenTask(leadId, user);
            default -> access.onOpenTask(leadId, user);
        };
    }
}
