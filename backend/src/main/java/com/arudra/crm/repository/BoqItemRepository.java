package com.arudra.crm.repository;

import com.arudra.crm.entity.BoqItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BoqItemRepository extends JpaRepository<BoqItem, Long> {
    List<BoqItem> findByBoqId(Long boqId);

    List<BoqItem> findByBoqIdAndStatus(Long boqId, String status);

    /**
     * Follows an item's lineage onto a given revision. Cloning a BOQ mints new item rows but
     * carries {@code originItemId} through unchanged, so this is how a work package linked to a
     * pre-revision item finds its counterpart on the current revision.
     */
    Optional<BoqItem> findFirstByBoqIdAndOriginItemId(Long boqId, Long originItemId);

    /** Every category name typed on a quote sheet, with how many sheets use it — most used first. */
    @org.springframework.data.jpa.repository.Query("SELECT TRIM(bi.category), COUNT(DISTINCT bi.boq.id) FROM BoqItem bi "
            + "WHERE bi.category IS NOT NULL AND TRIM(bi.category) <> '' AND (bi.isDeleted IS NULL OR bi.isDeleted = false) "
            + "AND (bi.boq.isDeleted IS NULL OR bi.boq.isDeleted = false) "
            + "GROUP BY TRIM(bi.category) ORDER BY COUNT(DISTINCT bi.boq.id) DESC")
    List<Object[]> categoryUsage();
}
