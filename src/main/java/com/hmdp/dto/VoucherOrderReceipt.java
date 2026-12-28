package com.hmdp.dto;

import lombok.Value;

@Value
public class VoucherOrderReceipt {
    String orderId;
    int status;
    Integer stock;
}
