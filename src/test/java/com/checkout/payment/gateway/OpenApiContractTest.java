package com.checkout.payment.gateway;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.checkout.payment.gateway.support.IntegrationTest;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.wiremock.spring.InjectWireMock;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real responses against docs/openapi.yaml: documented status codes, field names, JSON types,
 * enum spellings and Location. Deliberately not a full schema validator.
 */
@IntegrationTest
@AutoConfigureMockMvc
class OpenApiContractTest {

  private static final String PAYMENTS = "/api/v1/payments";
  private static final String PAYMENT = "/api/v1/payments/{id}";
  private static final String REQUEST_BODY = """
      {
        "card_number": "4111110000000123",
        "expiry_month": 4,
        "expiry_year": 2027,
        "currency": "GBP",
        "amount": 1050,
        "cvv": "012"
      }
      """;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static Map<String, Object> contract;

  @Autowired
  private MockMvc mvc;
  @InjectWireMock("bank")
  private WireMockServer bank;

  @BeforeAll
  static void readContract() throws IOException {
    try (Reader reader = Files.newBufferedReader(Path.of("docs/openapi.yaml"))) {
      contract = new Yaml().load(reader);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("bankAnswers")
  void createdAndRetrievedPaymentsAreDescribedByTheContract(String outcome,
      ResponseDefinitionBuilder bankAnswer) throws Exception {
    bank.stubFor(post("/payments").willReturn(bankAnswer));

    MockHttpServletResponse created = mvc.perform(MockMvcRequestBuilders.post(PAYMENTS)
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andReturn().getResponse();

    Map<String, Object> payment = body(created);
    assertConforms("POST " + created.getStatus(), payment,
        documentedSchema(PAYMENTS, "post", created, "application/json"));
    String location = created.getHeader(HttpHeaders.LOCATION);
    assertThat(location).isEqualTo(PAYMENT.replace("{id}", (String) payment.get("id")));

    MockHttpServletResponse retrieved = mvc.perform(get(location)
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andReturn().getResponse();

    assertConforms("GET " + retrieved.getStatus(), body(retrieved),
        documentedSchema(PAYMENT, "get", retrieved, "application/json"));
  }

  static Stream<Object[]> bankAnswers() {
    return Stream.of(
        new Object[] {"authorized", okJson("""
            {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
            """)},
        new Object[] {"issuer_declined", okJson("""
            {"authorized": false, "authorization_code": ""}
            """)},
        new Object[] {"bank_unavailable", aResponse().withStatus(503)});
  }

  @Test
  void rejectedRequestIsTheDocumentedRejectedProblem() throws Exception {
    MockHttpServletResponse rejected = mvc.perform(MockMvcRequestBuilders.post(PAYMENTS)
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY.replace("\"GBP\"", "\"JPY\"")))
        .andReturn().getResponse();

    Map<String, Object> problem = body(rejected);
    Map<String, Object> response = assertDocumented(PAYMENTS, "post", rejected,
        "application/problem+json");
    Map<String, Object> media = media(response, "application/problem+json");
    assertConforms("RejectedProblem", problem, map(resolve(media.get("schema"))));
    Map<String, Object> example =
        map(map(map(media.get("examples")).get("rejected")).get("value"));
    assertThat(problem).containsEntry("type", example.get("type"))
        .containsEntry("title", example.get("title"));
  }

  @Test
  void documentedPaymentExamplesFollowTheDocumentedSchema() {
    map(map(contract.get("components")).get("examples")).forEach((name, example) ->
        assertConforms(name, map(map(example).get("value")), schema("PaymentResponse")));
  }

  private Map<String, Object> documentedSchema(String path, String method,
      MockHttpServletResponse actual, String contentType) {
    Map<String, Object> response = assertDocumented(path, method, actual, contentType);
    return map(resolve(media(response, contentType).get("schema")));
  }

  /** Returns the documented response for the actual status, with the actual content type. */
  private Map<String, Object> assertDocumented(String path, String method,
      MockHttpServletResponse actual, String contentType) {
    Map<String, Object> responses = map(map(map(map(contract.get("paths")).get(path))
        .get(method)).get("responses"));
    String status = String.valueOf(actual.getStatus());
    assertThat(responses).as("%s %s documents %s", method, path, status).containsKey(status);
    Map<String, Object> response = map(resolve(responses.get(status)));
    assertThat(actual.getContentType()).isEqualTo(contentType);
    media(response, contentType);
    if (actual.getHeader(HttpHeaders.LOCATION) != null) {
      assertThat(map(response.get("headers"))).containsKey(HttpHeaders.LOCATION);
    }
    return response;
  }

  private static void assertConforms(String name, Map<String, Object> value,
      Map<String, Object> schema) {
    Map<String, Object> object = flattenAllOf(schema);
    Map<String, Object> properties = map(object.get("properties"));
    assertThat(value.keySet()).as("%s fields", name).isSubsetOf(properties.keySet());
    List<?> required = (List<?>) object.getOrDefault("required", List.of());
    assertThat(value.keySet()).as("%s required fields", name).containsAll(cast(required));
    value.forEach((field, fieldValue) ->
        assertValue(name + "." + field, fieldValue, map(resolve(properties.get(field)))));
  }

  private static void assertValue(String name, Object value, Map<String, Object> schema) {
    switch ((String) schema.get("type")) {
      case "string" -> assertThat(value).as(name).isInstanceOf(String.class);
      case "integer" -> assertThat(value).as(name).isInstanceOfAny(Integer.class, Long.class);
      case "array" -> {
        assertThat(value).as(name).isInstanceOf(List.class);
        for (Object item : (List<?>) value) {
          assertConforms(name + "[]", map(item), map(resolve(schema.get("items"))));
        }
      }
      default -> throw new AssertionError(name + ": unexpected type " + schema.get("type"));
    }
    if (schema.containsKey("enum")) {
      assertThat(value).as(name).isIn((List<?>) schema.get("enum"));
    }
  }

  private static Map<String, Object> flattenAllOf(Map<String, Object> schema) {
    if (!schema.containsKey("allOf")) {
      return schema;
    }
    Map<String, Object> properties = new LinkedHashMap<>();
    List<Object> required = new ArrayList<>();
    for (Object part : (List<?>) schema.get("allOf")) {
      Map<String, Object> flat = flattenAllOf(map(resolve(part)));
      properties.putAll(map(flat.getOrDefault("properties", Map.of())));
      required.addAll((List<?>) flat.getOrDefault("required", List.of()));
    }
    return Map.of("properties", properties, "required", required);
  }

  private static Map<String, Object> schema(String name) {
    return map(map(map(contract.get("components")).get("schemas")).get(name));
  }

  private static Map<String, Object> media(Map<String, Object> response, String contentType) {
    Map<String, Object> content = map(response.get("content"));
    assertThat(content).as("documented content types").containsKey(contentType);
    return map(content.get(contentType));
  }

  /** Follows a local {@code $ref} such as {@code #/components/schemas/Problem}. */
  private static Object resolve(Object node) {
    if (!(node instanceof Map<?, ?> map) || !map.containsKey("$ref")) {
      return node;
    }
    Object target = contract;
    for (String segment : ((String) map.get("$ref")).substring(2).split("/")) {
      target = map(target).get(segment);
    }
    assertThat(target).as("%s resolves", map.get("$ref")).isNotNull();
    return resolve(target);
  }

  private static Map<String, Object> map(Object node) {
    assertThat(node).isInstanceOf(Map.class);
    return cast(node);
  }

  @SuppressWarnings("unchecked")
  private static <T> T cast(Object value) {
    return (T) value;
  }

  private static Map<String, Object> body(MockHttpServletResponse response) throws Exception {
    return cast(JSON.readValue(response.getContentAsString(), Map.class));
  }
}
