package vn.anpay.backend.catalog.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.*;
import org.springframework.web.bind.annotation.*;
import vn.anpay.backend.catalog.dto.CatalogDtos;
import vn.anpay.backend.catalog.repository.*;
import vn.anpay.backend.common.api.ApiResponse;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class CatalogController {
    private final CatalogProviderRepository providers;
    private final CatalogProductRepository products;
    private final PromotionRepository promos;
    private final PartnerLinkRepository partners;
    private final boolean utilityDemoEnabled;

    public CatalogController(CatalogProviderRepository a, CatalogProductRepository b, PromotionRepository c,
            PartnerLinkRepository d,
            @Value("${UTILITY_PAYMENT_DEMO_ENABLED:false}") boolean utilityDemoEnabled) {
        providers = a;
        products = b;
        promos = c;
        partners = d;
        this.utilityDemoEnabled = utilityDemoEnabled;

    }

    @GetMapping("/catalog/providers")
    ApiResponse<List<CatalogDtos.Provider>> providers() {
        return ApiResponse.ok(providers.findByActiveTrue().stream()
                .map(x -> new CatalogDtos.Provider(x.id, x.code, x.name, x.category)).toList());

    }

    @GetMapping("/catalog/products")
    ApiResponse<Page<CatalogDtos.Product>> products(@RequestParam(required = false) String category,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var p = PageRequest.of(page, Math.min(size, 100), Sort.by("name"));
        var pageData = category == null || category.isBlank() ? products.findByActiveTrue(p)
                : products.findByActiveTrueAndCategoryIgnoreCase(category, p);
        return ApiResponse.ok(pageData.map(x -> new CatalogDtos.Product(x.id, x.code, x.providerId, x.category, x.name,
                x.description, x.price, x.discount, x.validFrom, x.validUntil)));

    }

    @GetMapping("/promotions")
    ApiResponse<List<CatalogDtos.Promo>> promotions() {
        return ApiResponse.ok(promos.findByActiveTrue().stream()
                .filter(promotion -> utilityDemoEnabled || !promotion.code.startsWith("ANPAY_DEMO_"))
                .map(promotion -> new CatalogDtos.Promo(promotion.id, promotion.code, promotion.title,
                        promotion.description, promotion.category, promotion.validFrom, promotion.validUntil))
                .toList());

    }

    @GetMapping("/catalog/promotions")
    ApiResponse<List<CatalogDtos.CatalogPromotion>> catalogPromotions() {
        var promotions = promos.findAvailableAt(Instant.now()).stream()
                .map(promotion -> new CatalogDtos.CatalogPromotion(
                        promotion.id, promotion.code, promotion.title,
                        promotion.description, promotion.category,
                        promotion.validFrom, promotion.validUntil, promotion.demoBenefit))
                .toList();
        return ApiResponse.ok(promotions);
    }

    @GetMapping("/partners")ApiResponse<List<CatalogDtos.Partner>> partners() {
        return ApiResponse.ok(partners.findByActiveTrue().stream().map(x->new CatalogDtos.Partner(x.id,x.name,x.webUrl,x.androidDeepLink,x.iosDeepLink,x.fallbackUrl)).toList());

    }

}
