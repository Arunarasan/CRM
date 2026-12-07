package com.arudra.crm.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * What the Bundles screens (and a scan of the sticker code) show. List rows leave
 * {@link #items}/{@link #events}/{@link #siblings} null; the detail view fills them.
 */
public class BundleView {
    public Long id;
    public String code;
    public String groupCode;
    public Integer bundleNo;
    public Integer bundleTotal;
    public String status;
    public String nextStatus;          // the next step in the flow (null when terminal)
    public String workType;
    public String resourceType;
    public Long resourceId;
    public String assigneeName;
    public LocalDate dueDate;
    public boolean overdue;
    public String priority;
    public String handoverMode;        // PICKUP / DELIVERY / INSTALL
    public Long installTaskId;
    public String installerName;       // who installs it (the installation task's assignee)
    public String rackLocation;
    public String notes;
    public LocalDateTime packedAt;
    public LocalDateTime deliveredAt;
    public String deliveredTo;
    public LocalDateTime createdAt;

    public Long invoiceId;
    public String invoiceNumber;
    public LocalDate invoiceDate;
    public String invoiceStatus;
    public BigDecimal invoiceTotal;
    public BigDecimal amountPaid;
    public BigDecimal balanceDue;      // live from the bill — what is still owed at handover
    public Long customerId;
    public String customerName;
    public String customerPhone;

    public int itemCount;
    public BigDecimal totalQuantity;
    /** Products already with the customer (part delivery). */
    public int deliveredCount;
    /** Undelivered products that are made and can go out now. */
    public int readyCount;
    /** Detail view only: undelivered products in the bill's OTHER orders (0 = this order's last one ends the bill). */
    public int otherPendingOnBill;

    public List<Item> items;
    public List<Event> events;
    public List<Sibling> siblings;

    public static class Item {
        public Long id;
        public Long invoiceItemId;
        public Long productId;
        public String description;
        public BigDecimal quantity;
        public String unit;
        public String workSpec;
        public String notes;
        public String photoUrls;
        /** The catalogue product's own image, for items billed from a product. */
        public String productImageUrl;
        public boolean done;
        public int progress;
        /** Made and still in the shop. */
        public boolean ready;
        public LocalDateTime deliveredAt;
    }

    public static class Event {
        public Long id;
        public String fromStatus;
        public String toStatus;
        public String userName;
        public String note;
        public String photoUrl;
        public String audioUrl;
        public LocalDateTime at;
    }

    public static class Sibling {
        public Long id;
        public String code;
        public Integer bundleNo;
        public String status;
    }
}
