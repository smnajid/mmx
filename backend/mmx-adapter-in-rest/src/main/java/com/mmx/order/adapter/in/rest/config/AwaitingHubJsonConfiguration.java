package com.mmx.order.adapter.in.rest.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.mmx.order.adapter.in.rest.generated.model.OrderDetailsResponse;
import com.mmx.order.adapter.in.rest.generated.model.OrderSummaryResponse;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.OffsetDateTime;

/**
 * Leaves the awaiting-hub keys out of order responses when the order is not awaiting its TradingHub.
 *
 * <p>The contract's {@code x-field-extra-annotation} is not enough: the generator puts it on the field but also
 * puts {@code @JsonInclude(USE_DEFAULTS)} on the getter, which wins. A mix-in overrides the getter. It is
 * deliberately limited to these two properties: other nullable fields keep their explicit {@code null}.
 */
@Configuration
public class AwaitingHubJsonConfiguration {

    @Bean
    JsonMapperBuilderCustomizer omitAbsentAwaitingHubFields() {
        return builder -> builder
                .addMixIn(OrderSummaryResponse.class, AwaitingHubFieldsMixIn.class)
                .addMixIn(OrderDetailsResponse.class, AwaitingHubFieldsMixIn.class);
    }

    private interface AwaitingHubFieldsMixIn {

        @JsonInclude(JsonInclude.Include.NON_NULL)
        OffsetDateTime getAwaitingHubSince();

        @JsonInclude(JsonInclude.Include.NON_NULL)
        String getHubResponseOverdueAfter();
    }
}
