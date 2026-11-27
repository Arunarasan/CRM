package com.arudra.crm.controller;

import com.arudra.crm.entity.InventoryCategory;
import com.arudra.crm.service.InventoryCategoryService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/inventory/categories")
public class InventoryCategoryController {

    private static final String READ = "hasAuthority('ROLE_ADMIN') or hasAuthority('INVENTORY_READ')";
    private static final String WRITE = "hasAuthority('ROLE_ADMIN') or hasAuthority('INVENTORY_WRITE')";

    private final InventoryCategoryService categoryService;
    private final com.arudra.crm.repository.BoqItemRepository boqItemRepository;

    public InventoryCategoryController(InventoryCategoryService categoryService,
                                       com.arudra.crm.repository.BoqItemRepository boqItemRepository) {
        this.categoryService = categoryService;
        this.boqItemRepository = boqItemRepository;
    }

    /**
     * Category names already used on quote sheets ({name, quotes}), most used first, one entry per name
     * ignoring capitals (the most common spelling wins). Lets the quote's "New category" picker offer
     * categories that were typed on earlier quotes but never saved to the catalogue.
     */
    @GetMapping("/used-on-quotes")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or hasAuthority('INVENTORY_READ') or hasAuthority('BOQ_READ')")
    public ResponseEntity<List<java.util.Map<String, Object>>> usedOnQuotes() {
        java.util.Map<String, java.util.Map<String, Object>> byKey = new java.util.LinkedHashMap<>();
        for (Object[] row : boqItemRepository.categoryUsage()) {
            String name = (String) row[0];
            long quotes = ((Number) row[1]).longValue();
            java.util.Map<String, Object> m = byKey.get(name.toLowerCase());
            if (m == null) {
                m = new java.util.LinkedHashMap<>();
                m.put("name", name);
                m.put("quotes", quotes);
                byKey.put(name.toLowerCase(), m);
            } else {
                m.put("quotes", (Long) m.get("quotes") + quotes);   // rows arrive most-used first
            }
        }
        List<java.util.Map<String, Object>> out = new java.util.ArrayList<>(byKey.values());
        out.sort((a, b) -> Long.compare((Long) b.get("quotes"), (Long) a.get("quotes")));
        return ResponseEntity.ok(out);
    }

    @GetMapping
    @PreAuthorize(READ)
    public ResponseEntity<List<InventoryCategory>> getAll() {
        return ResponseEntity.ok(categoryService.getAll());
    }

    /** Categories page: each category with product count, quote usage and parent. */
    @GetMapping("/summary")
    @PreAuthorize(READ)
    public ResponseEntity<List<java.util.Map<String, Object>>> summary() {
        return ResponseEntity.ok(categoryService.summary());
    }

    @GetMapping("/roots")
    @PreAuthorize(READ)
    public ResponseEntity<List<InventoryCategory>> getRootCategories() {
        return ResponseEntity.ok(categoryService.getRootCategories());
    }

    @PostMapping
    @PreAuthorize(WRITE)
    public ResponseEntity<InventoryCategory> create(@RequestBody InventoryCategory category) {
        return ResponseEntity.ok(categoryService.create(category));
    }

    @PutMapping("/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<InventoryCategory> update(@PathVariable Long id, @RequestBody InventoryCategory category) {
        return ResponseEntity.ok(categoryService.update(id, category));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        categoryService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
