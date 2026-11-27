package com.arudra.crm.service;

import com.arudra.crm.entity.InventoryCategory;
import com.arudra.crm.repository.InventoryCategoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class InventoryCategoryService {

    @Autowired
    private InventoryCategoryRepository categoryRepository;

    @Autowired
    private com.arudra.crm.repository.ProductRepository productRepository;

    @Autowired
    private com.arudra.crm.repository.BoqItemRepository boqItemRepository;

    /**
     * Inventory → Categories page: every catalogue category with its parent, how many live products
     * use it (as category or sub-category), how many quotes use its name, and whether it has
     * sub-categories. Sorted by name.
     */
    public java.util.List<java.util.Map<String, Object>> summary() {
        java.util.Map<Long, Long> products = new java.util.HashMap<>();
        for (Object[] r : productRepository.countByCategory()) products.merge((Long) r[0], ((Number) r[1]).longValue(), Long::sum);
        for (Object[] r : productRepository.countBySubCategory()) products.merge((Long) r[0], ((Number) r[1]).longValue(), Long::sum);
        java.util.Map<String, Long> quotes = new java.util.HashMap<>();
        for (Object[] r : boqItemRepository.categoryUsage()) quotes.merge(((String) r[0]).toLowerCase(), ((Number) r[1]).longValue(), Long::sum);

        java.util.List<InventoryCategory> all = categoryRepository.findAll().stream()
                .filter(c -> !Boolean.TRUE.equals(c.getIsDeleted())).toList();
        java.util.Set<Long> parents = new java.util.HashSet<>();
        all.forEach(c -> { if (c.getParent() != null) parents.add(c.getParent().getId()); });

        java.util.List<java.util.Map<String, Object>> out = new java.util.ArrayList<>();
        for (InventoryCategory c : all) {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", c.getId());
            m.put("name", c.getName());
            m.put("code", c.getCode());
            m.put("description", c.getDescription());
            m.put("parentId", c.getParent() != null ? c.getParent().getId() : null);
            m.put("parentName", c.getParent() != null ? c.getParent().getName() : null);
            m.put("products", products.getOrDefault(c.getId(), 0L));
            m.put("quotes", c.getName() == null ? 0L : quotes.getOrDefault(c.getName().trim().toLowerCase(), 0L));
            m.put("hasChildren", parents.contains(c.getId()));
            out.add(m);
        }
        out.sort(java.util.Comparator.comparing(m -> String.valueOf(m.get("name")).toLowerCase()));
        return out;
    }

    /** Name is required and unique (ignoring capitals and spaces at the ends). */
    private String checkedName(String name, Long selfId) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) throw new IllegalArgumentException("Category name is required.");
        if (n.length() > 100) throw new IllegalArgumentException("Category name is too long (100 characters max).");
        boolean taken = categoryRepository.findAll().stream()
                .anyMatch(c -> !Boolean.TRUE.equals(c.getIsDeleted()) && !c.getId().equals(selfId)
                        && c.getName() != null && c.getName().trim().equalsIgnoreCase(n));
        if (taken) throw new IllegalArgumentException("A category named \"" + n + "\" already exists.");
        return n;
    }

    public List<InventoryCategory> getAll() {
        return categoryRepository.findAll();
    }

    /** Top-level categories only; each has its children nested via the lazy `parent` back-reference on the frontend tree builder. */
    public List<InventoryCategory> getRootCategories() {
        return categoryRepository.findAll().stream()
                .filter(c -> c.getParent() == null)
                .toList();
    }

    public InventoryCategory get(Long id) {
        return categoryRepository.findById(id).orElseThrow();
    }

    public InventoryCategory create(InventoryCategory category) {
        category.setName(checkedName(category.getName(), null));
        return categoryRepository.save(category);
    }

    public InventoryCategory update(Long id, InventoryCategory details) {
        InventoryCategory category = get(id);
        if (details.getParent() != null && id.equals(details.getParent().getId())) {
            throw new IllegalArgumentException("A category can't be its own parent.");
        }
        category.setName(checkedName(details.getName(), id));
        category.setDescription(details.getDescription());
        category.setCode(details.getCode());
        category.setParent(details.getParent());
        // Project work defaults: only touched when sent, so older edit forms don't wipe them.
        if (details.getWorkSteps() != null) category.setWorkSteps(details.getWorkSteps().isBlank() ? null : details.getWorkSteps());
        if (details.getInstallSteps() != null) category.setInstallSteps(details.getInstallSteps().isBlank() ? null : details.getInstallSteps());
        return categoryRepository.save(category);
    }

    public void delete(Long id) {
        boolean hasChildren = categoryRepository.findAll().stream()
                .anyMatch(c -> c.getParent() != null && c.getParent().getId().equals(id));
        if (hasChildren) {
            throw new IllegalStateException("Cannot delete a category that has sub-categories; move or delete them first.");
        }
        long used = 0;
        for (Object[] r : productRepository.countByCategory()) if (id.equals(r[0])) used += ((Number) r[1]).longValue();
        for (Object[] r : productRepository.countBySubCategory()) if (id.equals(r[0])) used += ((Number) r[1]).longValue();
        if (used > 0) {
            throw new IllegalStateException(used + " product" + (used == 1 ? " uses" : "s use")
                    + " this category. Move " + (used == 1 ? "it" : "them") + " to another category first.");
        }
        categoryRepository.deleteById(id);
    }
}
