package com.arudra.crm.repository;

import com.arudra.crm.entity.Lead;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface LeadRepository extends JpaRepository<Lead, Long>, JpaSpecificationExecutor<Lead> {
    
    @Query("SELECT l FROM Lead l WHERE " +
           "LOWER(l.name) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(l.email) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(l.companyName) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(l.status) LIKE LOWER(CONCAT('%', :search, '%'))")
    Page<Lead> searchLeads(@Param("search") String search, Pageable pageable);

    @Query("SELECT COUNT(l) FROM Lead l WHERE l.createdAt >= :from")
    long countCreatedSince(@Param("from") java.time.LocalDateTime from);

    @Query("SELECT COUNT(l) FROM Lead l WHERE l.nextFollowUpDate IS NOT NULL AND l.nextFollowUpDate <= :today "
            + "AND l.status NOT IN ('Lost', 'Cancelled', 'Completed', 'On Hold', 'Project Confirmed', 'Project Started')")
    long countNeedingFollowUp(@Param("today") java.time.LocalDate today);

    @Query("SELECT l.status, COUNT(l) FROM Lead l GROUP BY l.status")
    java.util.List<Object[]> countLeadsByStatus();

    @Query("SELECT l FROM Lead l WHERE l.nextFollowUpDate = :today")
    java.util.List<Lead> findLeadsForFollowUp(@Param("today") java.time.LocalDate today);
    
    /**
     * Every live lead of a customer: the ones converted to it, plus not-yet-converted ones carrying its
     * email or one of its numbers (last 10 digits, since numbers are stored in every format).
     */
    String OF_CUSTOMER = " FROM leads l JOIN customers c ON c.id = :customerId "
            + "WHERE l.is_deleted = 0 AND (l.converted_customer_id = c.id OR (l.converted_customer_id IS NULL AND ("
            + "(TRIM(COALESCE(c.email, '')) <> '' AND LOWER(TRIM(l.email)) = LOWER(TRIM(c.email))) "
            + "OR EXISTS (SELECT 1 FROM "
            + "(SELECT phone AS num, id FROM customers UNION ALL SELECT alternate_phone, id FROM customers "
            + " UNION ALL SELECT whatsapp_number, id FROM customers) n "
            + "WHERE n.id = c.id AND CHAR_LENGTH(REGEXP_REPLACE(COALESCE(n.num, ''), '[^0-9]', '')) >= 10 "
            + "AND RIGHT(REGEXP_REPLACE(n.num, '[^0-9]', ''), 10) IN ("
            + "RIGHT(REGEXP_REPLACE(COALESCE(l.mobile_number, ''), '[^0-9]', ''), 10), "
            + "RIGHT(REGEXP_REPLACE(COALESCE(l.alternate_mobile, ''), '[^0-9]', ''), 10), "
            + "RIGHT(REGEXP_REPLACE(COALESCE(l.whatsapp_number, ''), '[^0-9]', ''), 10))))))";

    @Query(value = "SELECT l.*" + OF_CUSTOMER + " ORDER BY l.id DESC", nativeQuery = true)
    java.util.List<Lead> findAllOfCustomer(@Param("customerId") Long customerId);

    // Employee portal: leads a field employee raised (they own via lead_owner_id) — the
    // "own leads only" scope for the create-only self-service lead flow.
    java.util.List<Lead> findByLeadOwnerIdAndIsDeletedFalseOrderByIdDesc(Long ownerId);

    /** Leads whose collector reward a payslip paid — released again when that payslip is deleted. */
    java.util.List<Lead> findByLeadRewardSalaryRecordId(Long salaryRecordId);

    @Query(value = "SELECT l.*" + OF_CUSTOMER + " ORDER BY l.id DESC",
            countQuery = "SELECT COUNT(*)" + OF_CUSTOMER, nativeQuery = true)
    Page<Lead> findPageOfCustomer(@Param("customerId") Long customerId, Pageable pageable);

    // --- Lead number generation (LEAD-000001 pattern) ---
    @Query("SELECT l.leadNumber FROM Lead l WHERE l.leadNumber LIKE 'LEAD-%' ORDER BY l.leadNumber DESC")
    java.util.List<String> findLatestLeadNumbers(Pageable pageable);

    // --- Dashboard counts (all exclude soft-deleted leads) ---
    long countByIsDeletedFalse();

    long countByIsDeletedFalseAndCreatedAtBetween(java.time.LocalDateTime start, java.time.LocalDateTime end);

    // Period-scoped conversion stats: leads created in a window, and how many of that cohort converted / were lost.
    long countByIsDeletedFalseAndCreatedAtBetweenAndIsConvertedTrue(java.time.LocalDateTime start, java.time.LocalDateTime end);

    long countByIsDeletedFalseAndCreatedAtBetweenAndStatusIgnoreCase(java.time.LocalDateTime start, java.time.LocalDateTime end, String status);

    long countByIsDeletedFalseAndLeadTemperatureIgnoreCaseAndIsConvertedFalse(String temperature);

    long countByIsDeletedFalseAndIsConvertedTrue();

    long countByIsDeletedFalseAndStatusIgnoreCase(String status);

    long countByIsDeletedFalseAndStatusIn(java.util.Collection<String> statuses);

    long countByIsDeletedFalseAndNextFollowUpDateAndIsConvertedFalse(java.time.LocalDate date);

    long countByIsDeletedFalseAndNextFollowUpDateBeforeAndIsConvertedFalseAndStatusNotIn(
            java.time.LocalDate date, java.util.Collection<String> statuses);

    java.util.List<Lead> findByIsDeletedFalseAndNextFollowUpDateAndIsConvertedFalse(java.time.LocalDate date);

    java.util.List<Lead> findByIsDeletedFalseAndNextFollowUpDateBeforeAndIsConvertedFalseAndStatusNotIn(
            java.time.LocalDate date, java.util.Collection<String> statuses);

    // --- Reports ---
    @Query("SELECT COALESCE(l.leadSource, 'Unknown'), COUNT(l), " +
           "SUM(CASE WHEN l.isConverted = true THEN 1 ELSE 0 END), " +
           "SUM(CASE WHEN l.status = 'Lost' THEN 1 ELSE 0 END), " +
           "COALESCE(SUM(l.estimatedBudget), 0) " +
           "FROM Lead l WHERE l.isDeleted = false " +
           "GROUP BY COALESCE(l.leadSource, 'Unknown') ORDER BY COUNT(l) DESC")
    java.util.List<Object[]> aggregateBySource();

    @Query("SELECT u.id, u.name, COUNT(l), " +
           "SUM(CASE WHEN l.isConverted = true THEN 1 ELSE 0 END), " +
           "SUM(CASE WHEN l.status = 'Lost' THEN 1 ELSE 0 END), " +
           "COALESCE(SUM(l.estimatedBudget), 0) " +
           "FROM Lead l JOIN l.assignedSalesExecutive u WHERE l.isDeleted = false " +
           "GROUP BY u.id, u.name ORDER BY COUNT(l) DESC")
    java.util.List<Object[]> aggregateByExecutive();

    @Query("SELECT FUNCTION('DATE_FORMAT', l.createdAt, '%Y-%m'), COUNT(l), " +
           "SUM(CASE WHEN l.isConverted = true THEN 1 ELSE 0 END) " +
           "FROM Lead l WHERE l.isDeleted = false AND l.createdAt >= :from " +
           "GROUP BY FUNCTION('DATE_FORMAT', l.createdAt, '%Y-%m') " +
           "ORDER BY FUNCTION('DATE_FORMAT', l.createdAt, '%Y-%m')")
    java.util.List<Object[]> aggregateMonthly(@Param("from") java.time.LocalDateTime from);

    @Query("SELECT COALESCE(l.lostReason, 'Unspecified'), COUNT(l) " +
           "FROM Lead l WHERE l.isDeleted = false AND l.status = 'Lost' " +
           "GROUP BY COALESCE(l.lostReason, 'Unspecified') ORDER BY COUNT(l) DESC")
    java.util.List<Object[]> aggregateLostReasons();

    @Query("SELECT AVG(CAST(FUNCTION('DATEDIFF', l.convertedDate, l.createdAt) AS Integer)) " +
           "FROM Lead l WHERE l.isDeleted = false AND l.isConverted = true AND l.convertedDate IS NOT NULL")
    Double averageSalesCycleDays();

    @Query("SELECT l.status, COUNT(l), " +
           "COALESCE(SUM(COALESCE(l.expectedProjectValue, l.estimatedBudget)), 0) " +
           "FROM Lead l WHERE l.isDeleted = false AND l.isConverted = false " +
           "AND l.status NOT IN :closedStatuses GROUP BY l.status")
    java.util.List<Object[]> aggregateOpenPipeline(
            @Param("closedStatuses") java.util.Collection<String> closedStatuses);

    @Query("SELECT COALESCE(l.stage, 'New Lead'), COUNT(l) FROM Lead l WHERE l.isDeleted = false " +
           "GROUP BY COALESCE(l.stage, 'New Lead')")
    java.util.List<Object[]> countLeadsByStage();

    /**
     * Newest live lead whose mobile / alternate / WhatsApp number ends in the given 10 digits —
     * numbers are stored in every format (+91…, spaces, dashes), so only the digits are compared.
     */
    @Query(value = "SELECT * FROM leads WHERE is_deleted = 0 AND ("
            + "RIGHT(REGEXP_REPLACE(COALESCE(mobile_number, ''), '[^0-9]', ''), 10) = :digits "
            + "OR RIGHT(REGEXP_REPLACE(COALESCE(alternate_mobile, ''), '[^0-9]', ''), 10) = :digits "
            + "OR RIGHT(REGEXP_REPLACE(COALESCE(whatsapp_number, ''), '[^0-9]', ''), 10) = :digits) "
            + "ORDER BY id DESC LIMIT 1", nativeQuery = true)
    java.util.Optional<Lead> findLatestByPhoneDigits(@Param("digits") String digits);
}