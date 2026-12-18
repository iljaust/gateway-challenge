package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.model.BankPaymentRequest;

public interface BankClient {

  BankResult authorize(BankPaymentRequest request);
}
