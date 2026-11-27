package com.arudra.crm.controller;

import com.arudra.crm.service.TimelineService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** The unified lead → project timeline (newest first). */
@RestController
@RequestMapping("/api/timeline")
public class TimelineController {

    private final TimelineService timelineService;

    public TimelineController(TimelineService timelineService) {
        this.timelineService = timelineService;
    }

    /** Everything about the lead, continuing into its project once converted. */
    @GetMapping("/lead/{leadId}")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or hasAuthority('LEAD_READ')")
    public ResponseEntity<List<Map<String, Object>>> forLead(@PathVariable Long leadId) {
        return ResponseEntity.ok(timelineService.forLead(leadId));
    }

    /** The project's events, starting with the history of the lead it came from. */
    @GetMapping("/project/{projectId}")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or hasAuthority('PROJECT_READ')")
    public ResponseEntity<List<Map<String, Object>>> forProject(@PathVariable Long projectId) {
        return ResponseEntity.ok(timelineService.forProject(projectId));
    }
}
