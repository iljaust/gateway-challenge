# Component diagram

The gateway is one Spring Boot service with two ports. The API port serves merchants behind
HTTP Basic. The management port serves probes and metrics without credentials and must stay on
a private network.

```mermaid
flowchart LR
  merchant([Merchant])
  ops([Probes and Prometheus])

  subgraph gateway [Payment gateway]
    direction LR
    subgraph api [API port 8090]
      security[Security filter chain<br/>HTTP Basic, LogContextFilter]
      controller[PaymentGatewayController]
      errors[CommonExceptionHandler<br/>Problem Details]
    end
    service[PaymentGatewayService]
    metrics[PaymentMetrics]
    repository[PaymentsRepository<br/>JdbcClient]
    bankClient[HttpBankClient<br/>RestClient, JDK HttpClient]
    subgraph mgmt [Management port 8091]
      actuator[Actuator<br/>health, prometheus]
    end
  end

  db[(PostgreSQL<br/>payments)]
  bank[Bank simulator<br/>Mountebank]
  merchant -- " POST / GET /api/v1/payments " --> security
  security --> controller
  controller --> service
  controller -. exceptions .-> errors
  service --> repository
  service --> bankClient
  service --> metrics
  repository -- SQL --> db
  bankClient -- " POST /payments, 2 s connect, 8 s read " --> bank
  ops --> actuator
  actuator -- readiness --> db
  metrics -. meters .-> actuator
```

| Component                  | Role                                                                                                            |
|----------------------------|-----------------------------------------------------------------------------------------------------------------|
| Security filter chain      | Authenticates the merchant and puts its ID in the log context. A second chain permits the management endpoints. |
| `PaymentGatewayController` | Validates the body and the key, and builds the HTTP response.                                                   |
| `PaymentGatewayService`    | Runs the payment flow and decides between new, replay, 409 and 422.                                             |
| `PaymentsRepository`       | Explicit SQL; each statement commits on its own.                                                                |
| `HttpBankClient`           | Calls the bank and maps every answer, or its absence, to a `BankResult`. Does not follow redirects.             |
| `CommonExceptionHandler`   | Maps exceptions to RFC 9457 Problem Details.                                                                    |
| `PaymentMetrics`           | Counts payments by outcome and times bank calls.                                                                |
| Actuator                   | Liveness, readiness (PostgreSQL only) and Prometheus metrics.                                                   |
