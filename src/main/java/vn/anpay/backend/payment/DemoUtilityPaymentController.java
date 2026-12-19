package vn.anpay.backend.payment;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import vn.anpay.backend.common.api.ApiResponse;
import vn.anpay.backend.common.security.SecurityUtil;
import vn.anpay.backend.payment.DemoUtilityPaymentService.Order;
import vn.anpay.backend.payment.DemoUtilityPaymentService.Quote;
import vn.anpay.backend.payment.DemoUtilityPaymentService.Result;
import vn.anpay.backend.transfer.dto.ConfirmTransferRequest;

@RestController
@RequestMapping("/api/v1/payments/utility-demo")
public class DemoUtilityPaymentController {
    private final DemoUtilityPaymentService service;

    public DemoUtilityPaymentController(DemoUtilityPaymentService service) {
        this.service = service;
    }

    @PostMapping("/quote")
    public ApiResponse<Quote> quote(@Valid @RequestBody Order order) {
        return ApiResponse.ok(service.quote(order));
    }

    @PostMapping("/prepare")
    public ApiResponse<Result> prepare(@RequestHeader("Idempotency-Key") UUID key,
                                       @Valid @RequestBody Order order) {
        return ApiResponse.ok(service.prepare(SecurityUtil.userId(), key, order));
    }

    @PostMapping("/{id}/renew")
    public ApiResponse<Result> renew(@PathVariable UUID id) {
        return ApiResponse.ok(service.renew(SecurityUtil.userId(), id));
    }

    @PostMapping("/{id}/confirm")
    public ApiResponse<Result> confirm(@PathVariable UUID id, @Valid @RequestBody ConfirmTransferRequest proof) {
        return ApiResponse.ok(service.confirm(SecurityUtil.userId(), id, proof));
    }
}
