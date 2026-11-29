package com.theok.kra.shell.voucher.persistence.entity;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("voucher")
public record VoucherEntity(@Id UUID id, int initialCapacity, int remaining) {}
