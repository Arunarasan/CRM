package com.arudra.crm.service;

import com.arudra.crm.entity.Employee;
import com.arudra.crm.entity.User;
import com.arudra.crm.repository.EmployeeRepository;
import com.arudra.crm.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * What a non-admin may do with leads: each right is granted per employee on their HR profile. Editing is
 * also open to whoever is working a task on that lead. Used by {@code @PreAuthorize} and the write guard.
 */
@Service("leadAccessService")
public class LeadAccessService {

    public enum Right {
        EDIT(Employee::isCanEditAllLeads),
        DELETE(Employee::isCanDeleteLeads),
        CONVERT(Employee::isCanConvertLeads),
        TEAM(Employee::isCanAssignLeadTeam),
        CLOSE(Employee::isCanCloseLeads);

        private final Predicate<Employee> granted;
        Right(Predicate<Employee> granted) { this.granted = granted; }
    }

    private final EmployeeRepository employeeRepository;
    private final EmployeeTaskService employeeTaskService;
    private final CurrentUserService currentUserService;

    public LeadAccessService(EmployeeRepository employeeRepository, @Lazy EmployeeTaskService employeeTaskService,
                             CurrentUserService currentUserService) {
        this.employeeRepository = employeeRepository;
        this.employeeTaskService = employeeTaskService;
        this.currentUserService = currentUserService;
    }

    public boolean isAdmin() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    /** For {@code @PreAuthorize("@leadAccessService.can('DELETE')")}. */
    public boolean can(String right) {
        User user = currentUserService.getCurrentUser();
        return user != null && has(user, Right.valueOf(right));
    }

    public boolean has(User user, Right right) {
        return employeeRepository.findByUserIdAndIsDeletedFalse(user.getId())
                .map(right.granted::test).orElse(false);
    }

    @Transactional(readOnly = true)
    public boolean onOpenTask(Long leadId, User user) {
        return employeeTaskService.isOnOpenLeadWork(leadId, user);
    }

    public boolean canEdit(Long leadId, User user) {
        return has(user, Right.EDIT) || onOpenTask(leadId, user);
    }

    /** What the signed-in user may do on this lead — drives which buttons the lead page shows. */
    public Map<String, Boolean> accessTo(Long leadId) {
        boolean admin = isAdmin();
        User user = currentUserService.getCurrentUser();
        Map<String, Boolean> m = new LinkedHashMap<>();
        m.put("edit", admin || canEdit(leadId, user));
        m.put("delete", admin || has(user, Right.DELETE));
        m.put("convert", admin || has(user, Right.CONVERT));
        m.put("team", admin || has(user, Right.TEAM));
        m.put("close", admin || has(user, Right.CLOSE));
        return m;
    }
}
