package com.arudra.crm.repository;

import com.arudra.crm.entity.Product;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ProductRepository extends JpaRepository<Product, Long> {
    // LEFT JOIN so products without a category still match name/code searches (the old
    // implicit p.category.name path inner-joined and silently excluded them).
    @Query("SELECT p FROM Product p LEFT JOIN p.category c WHERE " +
           "LOWER(p.name) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(p.sku) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(p.materialCode) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(p.barcode) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(p.brand) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(c.name) LIKE LOWER(CONCAT('%', :search, '%'))")
    Page<Product> searchProducts(@Param("search") String search, Pageable pageable);

    /** Active products in a category or one of its direct sub-categories, optionally narrowed by a search. */
    @Query("SELECT p FROM Product p LEFT JOIN p.category c LEFT JOIN c.parent pc LEFT JOIN p.subCategory sc WHERE " +
           "(c.id = :categoryId OR pc.id = :categoryId OR sc.id = :categoryId) AND (p.status IS NULL OR p.status <> 'INACTIVE') AND " +
           "(:search IS NULL OR LOWER(p.name) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(p.sku) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(p.brand) LIKE LOWER(CONCAT('%', :search, '%')))")
    Page<Product> findInCategory(@Param("categoryId") Long categoryId, @Param("search") String search, Pageable pageable);

    /** Active products with exactly this name (case and outer spaces ignored), oldest first. */
    @Query("SELECT p FROM Product p WHERE LOWER(TRIM(p.name)) = LOWER(TRIM(:name)) " +
           "AND (p.status IS NULL OR p.status <> 'INACTIVE') ORDER BY p.id")
    java.util.List<Product> findActiveByName(@Param("name") String name);

    java.util.Optional<Product> findFirstByMaterialCodeIgnoreCaseOrSkuIgnoreCaseOrBarcodeOrQrCode(
            String materialCode, String sku, String barcode, String qrCode);

    /** Live products per main category: [categoryId, count]. */
    @Query("SELECT p.category.id, COUNT(p) FROM Product p WHERE p.category IS NOT NULL "
            + "AND (p.isDeleted IS NULL OR p.isDeleted = false) GROUP BY p.category.id")
    java.util.List<Object[]> countByCategory();

    /** Live products per sub-category: [categoryId, count]. */
    @Query("SELECT p.subCategory.id, COUNT(p) FROM Product p WHERE p.subCategory IS NOT NULL "
            + "AND (p.isDeleted IS NULL OR p.isDeleted = false) GROUP BY p.subCategory.id")
    java.util.List<Object[]> countBySubCategory();
}
