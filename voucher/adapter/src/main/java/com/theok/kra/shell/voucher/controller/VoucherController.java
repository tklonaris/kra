package com.theok.kra.shell.voucher.controller;

import com.theok.kra.core.voucher.domain.RedemptionOutcome;
import com.theok.kra.core.voucher.domain.RedemptionStatus;
import com.theok.kra.core.voucher.dto.VoucherDetails;
import com.theok.kra.shell.voucher.commands.VoucherCreationCommands;
import com.theok.kra.shell.voucher.commands.VoucherRedemptionCommands;
import com.theok.kra.shell.voucher.queries.VoucherQueries;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/vouchers")
public class VoucherController {
  private final VoucherCreationCommands creationCommands;
  private final VoucherRedemptionCommands redemptionCommands;
  private final VoucherQueries queries;

  public VoucherController(
      VoucherCreationCommands creationCommands,
      VoucherRedemptionCommands redemptionCommands,
      VoucherQueries queries) {
    this.creationCommands = creationCommands;
    this.redemptionCommands = redemptionCommands;
    this.queries = queries;
  }

  @PostMapping
  public ResponseEntity<VoucherDetails> create(@Valid @RequestBody CreateVoucherRequest request) {
    var voucher =
        creationCommands.create(new VoucherCreationCommands.CreateSpec(request.initialCapacity()));
    return ResponseEntity.status(HttpStatus.CREATED).body(voucher);
  }

  @GetMapping("/{id}")
  public VoucherDetails details(@PathVariable UUID id) {
    var voucher = queries.details(id);
    if (voucher == null) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Voucher not found");
    }
    return voucher;
  }

  @PostMapping("/{id}/redemptions")
  public ResponseEntity<RedemptionOutcome> redeem(
      @PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID requestId) {
    var outcome =
        redemptionCommands.redeem(new VoucherRedemptionCommands.RedeemSpec(requestId, id));
    return outcome.status() == RedemptionStatus.SUCCEEDED
        ? ResponseEntity.ok(outcome)
        : ResponseEntity.status(httpStatus(outcome)).body(outcome);
  }

  private HttpStatus httpStatus(RedemptionOutcome outcome) {
    return switch (outcome.rejectionReason()) {
      case CAPACITY_EXHAUSTED, IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
      case VOUCHER_NOT_FOUND -> HttpStatus.NOT_FOUND;
      case null ->
          throw new IllegalStateException("A rejected redemption must have a rejection reason");
    };
  }

  public record CreateVoucherRequest(@Positive int initialCapacity) {}
}
