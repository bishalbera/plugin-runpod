package io.kestra.plugin.runpod.validation;

import io.kestra.core.models.property.Property;
import jakarta.validation.MessageInterpolator;
import jakarta.validation.Validation;
import lombok.AllArgsConstructor;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IntegerRangeValidatorTest {
    @Test
    void validatesLiteralBoundsButDefersExpressions() {
        try (var factory = Validation.byDefaultProvider().configure()
            .messageInterpolator(new MessageInterpolator() {
                @Override
                public String interpolate(String template, Context context) {
                    return template;
                }

                @Override
                public String interpolate(String template, Context context, Locale locale) {
                    return template;
                }
            }).buildValidatorFactory()) {
            var validator = factory.getValidator();
            assertEquals(1, validator.validate(new Configuration(Property.ofValue(0))).size());
            assertEquals(0, validator.validate(new Configuration(Property.ofValue(1))).size());
            assertEquals(0, validator.validate(new Configuration(Property.ofValue(1000))).size());
            assertEquals(1, validator.validate(new Configuration(Property.ofValue(1001))).size());
            assertEquals(0, validator.validate(new Configuration(Property.ofExpression("{{ inputs.limit }}"))).size());
        }
    }

    @AllArgsConstructor
    private static class Configuration {
        @IntegerRange(min = 1, max = 1000)
        private Property<Integer> limit;
    }
}
