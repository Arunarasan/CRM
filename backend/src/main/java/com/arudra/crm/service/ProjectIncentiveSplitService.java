package com.arudra.crm.service;

import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Who gets how much of a project's incentive. The total is the Pay rules amount unless the admin set one for
 * this project. People on the Execution / Installation task share it: anyone already paid keeps what they got,
 * anyone the admin fixed gets that amount, and everyone else splits what is left evenly.
 */
@Service
public class ProjectIncentiveSplitService {

    static final String POOL_KEY = "payroll.project_incentive_amount";
    private static final Set<String> REWARD_TASKS = Set.of("TT_PM_EXECUTION", "TT_PM_INSTALLATION");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TaskAssignmentRepository assignmentRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private SiteSettingRepository siteSettingRepository;

    /** A member's amount and whether it is locked (paid) or set by the admin (fixed). */
    public record Share(BigDecimal amount, boolean fixed, boolean paid) {}

    public record Split(BigDecimal pool, BigDecimal defaultPool, BigDecimal paidTotal, Map<Long, Share> shares) {
        public BigDecimal amountFor(Long userId) {
            Share s = shares.get(userId);
            return s == null ? BigDecimal.ZERO : s.amount();
        }
    }

    /** The sharing rule itself (no database), over the team in order. */
    static Map<Long, Share> divide(BigDecimal pool, BigDecimal paidTotal, Collection<Long> team,
                                   Map<Long, BigDecimal> paid, Map<Long, BigDecimal> fixed) {
        BigDecimal left = pool.subtract(paidTotal);
        int even = 0;
        for (Long id : team) {
            if (paid.containsKey(id)) continue;
            if (fixed.containsKey(id)) left = left.subtract(fixed.get(id));
            else even++;
        }
        BigDecimal each = even == 0 ? BigDecimal.ZERO
                : left.max(BigDecimal.ZERO).divide(BigDecimal.valueOf(even), 2, RoundingMode.HALF_UP);
        Map<Long, Share> out = new LinkedHashMap<>();
        for (Long id : team) {
            if (paid.containsKey(id)) out.put(id, new Share(paid.get(id), false, true));
            else if (fixed.containsKey(id)) out.put(id, new Share(fixed.get(id), true, false));
            else out.put(id, new Share(each, false, false));
        }
        return out;
    }

    /** Users with a live assignment on the project's Execution or Installation task. */
    public Set<Long> participants(Long projectId) {
        Set<Long> ids = new LinkedHashSet<>();
        for (TaskAssignment a : assignmentRepository.findByTaskProjectId(projectId)) {
            Task t = a.getTask();
            if (t == null || Boolean.TRUE.equals(t.getIsDeleted()) || t.getTaskTemplate() == null
                    || !REWARD_TASKS.contains(t.getTaskTemplate().getCode())) continue;
            if ("CANCELLED".equals(a.getStatus()) || "REJECTED".equals(a.getStatus())) continue;
            if (a.getEmployee() != null) ids.add(a.getEmployee().getId());
        }
        return ids;
    }

    public BigDecimal defaultPool() {
        return siteSettingRepository.findBySettingKeyAndIsDeletedFalse(POOL_KEY)
                .map(SiteSetting::getSettingValue)
                .map(v -> { try { return new BigDecimal(v.trim()); } catch (RuntimeException ex) { return BigDecimal.ZERO; } })
                .orElse(BigDecimal.ZERO);
    }

    public BigDecimal pool(Long projectId) {
        List<BigDecimal> own = jdbc.queryForList(
                "SELECT amount FROM project_incentive_pools WHERE project_id = ?", BigDecimal.class, projectId);
        return own.isEmpty() ? defaultPool() : own.get(0);
    }

    /** Whether any project has its own incentive amount (so a zero Pay rules amount doesn't mean "none"). */
    public boolean hasProjectPools() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM project_incentive_pools WHERE amount > 0", Integer.class);
        return n != null && n > 0;
    }

    public Split split(Long projectId) {
        return split(projectId, participants(projectId));
    }

    private Split split(Long projectId, Set<Long> team) {
        Map<Long, BigDecimal> paidByEmployee = new HashMap<>();
        jdbc.query("SELECT employee_id, amount FROM project_completion_incentives WHERE project_id = ?", rs -> {
            paidByEmployee.merge(rs.getLong("employee_id"), rs.getBigDecimal("amount"), BigDecimal::add);
        }, projectId);
        Map<Long, BigDecimal> paid = new HashMap<>();
        if (!paidByEmployee.isEmpty()) {
            for (Long uid : team) {
                Long employeeId = employeeIdOf(uid);
                if (employeeId != null && paidByEmployee.containsKey(employeeId)) paid.put(uid, paidByEmployee.get(employeeId));
            }
        }
        BigDecimal paidTotal = paidByEmployee.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<Long, BigDecimal> fixed = new HashMap<>();
        jdbc.query("SELECT user_id, amount FROM project_incentive_shares WHERE project_id = ?", rs -> {
            fixed.put(rs.getLong("user_id"), rs.getBigDecimal("amount"));
        }, projectId);
        BigDecimal pool = pool(projectId);
        return new Split(pool, defaultPool(), paidTotal, divide(pool, paidTotal, team, paid, fixed));
    }

    private Long employeeIdOf(Long userId) {
        return userRepository.findById(userId)
                .filter(u -> u.getEmail() != null)
                .flatMap(u -> employeeRepository.findByEmailIgnoreCaseAndIsDeletedFalse(u.getEmail()))
                .map(Employee::getId)
                .orElse(null);
    }

    /** The split as the screen shows it; {@code addUserId} previews the team with that person added. */
    @Transactional(readOnly = true)
    public Map<String, Object> view(Long projectId, Long addUserId) {
        Set<Long> team = participants(projectId);
        if (addUserId != null) team.add(addUserId);
        Split s = split(projectId, team);
        List<Map<String, Object>> members = new ArrayList<>();
        for (Map.Entry<Long, Share> en : s.shares().entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", en.getKey());
            m.put("name", userRepository.findById(en.getKey()).map(User::getName).orElse("Employee"));
            m.put("amount", en.getValue().amount());
            m.put("fixed", en.getValue().fixed());
            m.put("paid", en.getValue().paid());
            members.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pool", s.pool());
        out.put("defaultPool", s.defaultPool());
        out.put("paidTotal", s.paidTotal());
        out.put("members", members);
        return out;
    }

    /**
     * Replaces the project's total and fixed amounts. People not listed in {@code fixed} share evenly. Once
     * anything differs from Pay rules the total is pinned, so a later Pay rules change can't shift it.
     */
    @Transactional
    public void save(Long projectId, BigDecimal pool, Map<Long, BigDecimal> fixed, User by) {
        BigDecimal total = pool != null ? pool : defaultPool();
        if (total.signum() < 0) throw new IllegalArgumentException("The project incentive can't be negative.");
        Split now = split(projectId);
        Map<Long, BigDecimal> keep = new LinkedHashMap<>();
        BigDecimal committed = now.paidTotal();
        for (Map.Entry<Long, BigDecimal> en : fixed.entrySet()) {
            Share current = now.shares().get(en.getKey());
            if (current == null || current.paid() || en.getValue() == null) continue;
            if (en.getValue().signum() < 0) throw new IllegalArgumentException("An incentive amount can't be negative.");
            BigDecimal amount = en.getValue().setScale(2, RoundingMode.HALF_UP);
            keep.put(en.getKey(), amount);
            committed = committed.add(amount);
        }
        if (!keep.isEmpty() && committed.compareTo(total) > 0) {
            throw new IllegalArgumentException("The amounts add up to ₹" + committed.stripTrailingZeros().toPlainString()
                    + ", more than the project incentive of ₹" + total.stripTrailingZeros().toPlainString()
                    + ". Raise the project incentive or lower an amount.");
        }
        Long byId = by == null ? null : by.getId();
        jdbc.update("DELETE FROM project_incentive_shares WHERE project_id = ?", projectId);
        keep.forEach((userId, amount) -> jdbc.update(
                "INSERT INTO project_incentive_shares (project_id, user_id, amount, updated_by) VALUES (?,?,?,?)",
                projectId, userId, amount, byId));
        jdbc.update("DELETE FROM project_incentive_pools WHERE project_id = ?", projectId);
        if (!keep.isEmpty() || total.compareTo(defaultPool()) != 0) {
            jdbc.update("INSERT INTO project_incentive_pools (project_id, amount, updated_by) VALUES (?,?,?)",
                    projectId, total, byId);
        }
    }

    /** A person taken off the project loses their fixed amount; the rest is shared again. */
    public void clearShare(Long projectId, Long userId) {
        jdbc.update("DELETE FROM project_incentive_shares WHERE project_id = ? AND user_id = ?", projectId, userId);
    }
}
