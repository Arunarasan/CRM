package com.arudra.crm.service;

import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/** Who can be @mentioned in a task's team chat, and the alert each mentioned person gets. */
@Service
public class TaskMentionService {

    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskAssignmentRepository assignmentRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationService notificationService;

    /** The project's managers and everyone on its tasks; for a task with no project, the people on that task. */
    public List<User> mentionable(Task task) {
        Map<Long, User> out = new LinkedHashMap<>();
        Project p = task.getProject();
        List<Task> tasks = List.of(task);
        if (p != null) {
            add(out, p.getProjectManager());
            add(out, p.getAssistantManager());
            tasks = taskRepository.findByProjectId(p.getId());
        } else {
            add(out, task.getAssignedEmployee());
        }
        for (Task t : tasks) {
            if (Boolean.TRUE.equals(t.getIsDeleted()) || "CANCELLED".equals(t.getStatus())) continue;
            for (TaskAssignment a : assignmentRepository.findByTaskId(t.getId())) {
                if (!"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus())) add(out, a.getEmployee());
            }
        }
        return new ArrayList<>(out.values());
    }

    private static void add(Map<Long, User> out, User u) {
        if (u != null) out.putIfAbsent(u.getId(), u);
    }

    /** The requested ids that really are on this team, as the stored comma-separated value (null if none). */
    public String clean(Task task, String csv) {
        if (csv == null || csv.isBlank()) return null;
        Set<String> wanted = Arrays.stream(csv.split(",")).map(String::trim).collect(Collectors.toSet());
        String ids = mentionable(task).stream().map(u -> String.valueOf(u.getId()))
                .filter(wanted::contains).collect(Collectors.joining(","));
        return ids.isEmpty() ? null : ids;
    }

    public void notifyMentioned(Task task, TaskComment comment, User author) {
        if (comment.getMentionedUserIds() == null) return;
        String text = comment.getContent() == null ? "" : comment.getContent();
        if (text.length() > 140) text = text.substring(0, 137) + "…";
        String where = task.getProject() != null ? task.getProject().getProjectName() : task.getTaskName();
        for (String raw : comment.getMentionedUserIds().split(",")) {
            Long id = Long.valueOf(raw);
            if (author != null && id.equals(author.getId())) continue;
            User u = userRepository.findById(id).orElse(null);
            if (u == null) continue;
            boolean admin = u.getRoles().stream().anyMatch(r -> "ROLE_ADMIN".equals(r.getName()));
            String url = admin && task.getProject() != null
                    ? "/projects/" + task.getProject().getId() : "/employee/tasks/" + task.getId();
            notificationService.dispatch((author == null ? "Someone" : author.getName()) + " mentioned you — " + where,
                    text, "TASK", id, url);
        }
    }
}
