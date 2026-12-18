package com.checkout.payment.gateway.configuration;

import java.io.IOException;
import java.util.Map;
import org.springframework.boot.http.converter.autoconfigure.ServerHttpMessageConvertersCustomizer;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

/**
 * JSON values must have the type the API documents. A fractional amount is unreadable rather than
 * truncated, and a number is not accepted as text (or text as a number), so card data is taken
 * exactly as sent. A field named twice is unreadable too: Jackson would otherwise keep the last
 * value, so which amount is charged, or whether the bank authorized, would depend on field order.
 */
@Configuration(proxyBeanMethods = false)
public class JacksonConfiguration {

  @Bean
  JsonMapperBuilderCustomizer strictTypes() {
    return builder -> builder
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .withCoercionConfig(LogicalType.Textual, text -> text
            .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
            .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
            .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail));
  }

  /**
   * Jackson's parse errors quote the value they could not read, such as a card number sent as a
   * JSON number, and Spring logs that message at DEBUG. The error is replaced by one that names
   * nothing that was sent; its cause is dropped for the same reason. It takes the place of Boot's
   * JSON converter for requests; Boot's customizer runs first, at order 0.
   */
  @Bean
  ServerHttpMessageConvertersCustomizer jsonErrorsWithoutValues(JsonMapper jsonMapper) {
    return converters -> converters.withJsonConverter(
        new JacksonJsonHttpMessageConverter(jsonMapper) {
          @Override
          public Object read(ResolvableType type, HttpInputMessage inputMessage,
              Map<String, Object> hints) throws IOException {
            try {
              return super.read(type, inputMessage, hints);
            } catch (HttpMessageNotReadableException e) {
              throw new HttpMessageNotReadableException("JSON parse error", inputMessage);
            }
          }
        });
  }
}
