package com.arudra.crm.controller;

import com.arudra.crm.dto.ApiResponse;
import com.arudra.crm.service.InvoiceShareService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Public, unauthenticated invoice link ({@code /api/public/**} is permitAll in SecurityConfig).
 * The token in the path is the only credential — it opens one invoice's read-only customer view.
 */
@RestController
@RequestMapping("/api/public/invoice")
public class PublicInvoiceController {

    private final InvoiceShareService shareService;

    public PublicInvoiceController(InvoiceShareService shareService) {
        this.shareService = shareService;
    }

    @GetMapping("/{token}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> view(@PathVariable String token) {
        return ResponseEntity.ok(ApiResponse.success(shareService.view(token)));
    }
}
