package com.agrimax.marketplace.controller;

import com.agrimax.common.dto.ApiResponse;
import com.agrimax.common.exception.BadRequestException;
import com.agrimax.marketplace.entity.SellPost;
import com.agrimax.marketplace.service.SellPostService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/marketplace")
@RequiredArgsConstructor
public class SellPostController {

    private final SellPostService sellPostService;

    @GetMapping("/posts")
    public ResponseEntity<ApiResponse<List<SellPost>>> getActivePosts() {
        return ResponseEntity.ok(ApiResponse.success(
                sellPostService.getActivePosts(), "Posts loaded", "پوسٹس لوڈ ہوگئیں"));
    }

    @GetMapping("/my-posts")
    public ResponseEntity<ApiResponse<List<SellPost>>> getMyPosts(Principal principal) {
        UUID userId = UUID.fromString(principal.getName());
        return ResponseEntity.ok(ApiResponse.success(
                sellPostService.getPostsBySeller(userId), "Your posts loaded", "آپ کی پوسٹس لوڈ ہوگئیں"));
    }

    @PostMapping("/posts")
    @PreAuthorize("hasRole('FARMER') or hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<SellPost>> createPost(
            @RequestBody Map<String, Object> body, Principal principal) {
        UUID sellerId = UUID.fromString(principal.getName());
        Object cropIdObj = body.get("cropId");
        Object qtyObj = body.get("quantity");
        Object priceObj = body.get("askingPrice") != null ? body.get("askingPrice") : body.get("price");

        if (cropIdObj == null || qtyObj == null || priceObj == null) {
            throw new BadRequestException("cropId, quantity, and askingPrice are required");
        }

        UUID cropId;
        BigDecimal quantity;
        BigDecimal askingPrice;
        try {
            cropId = UUID.fromString(cropIdObj.toString());
            quantity = new BigDecimal(qtyObj.toString());
            askingPrice = new BigDecimal(priceObj.toString());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Invalid cropId, quantity, or askingPrice format");
        }

        if (quantity.compareTo(BigDecimal.ZERO) <= 0 || askingPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Quantity and askingPrice must be greater than 0");
        }

        String unit = body.get("unit") != null ? body.get("unit").toString() : "kg";
        SellPost post = sellPostService.createPost(sellerId, cropId, quantity, unit, askingPrice);
        return ResponseEntity.ok(ApiResponse.success(
                post, "Sell post created", "فصل کی پوسٹ لگا دی گئی"));
    }
}
