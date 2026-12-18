package com.checkout.payment.gateway.model;

public record BankPaymentResponse(Boolean authorized, String authorizationCode) {
}
