package io.kestra.plugin.runpod.validation;

import io.kestra.core.models.property.Property;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** Kestra 1.3.x has no Bean Validation value extractor for Property<Integer>. */
public final class IntegerRangeValidator implements ConstraintValidator<IntegerRange, Property<Integer>> {
    private long min;
    private long max;

    @Override
    public void initialize(IntegerRange constraint) {
        min = constraint.min();
        max = constraint.max();
    }

    @Override
    public boolean isValid(Property<Integer> property, ConstraintValidatorContext context) {
        if (property == null) {
            return true;
        }
        var text = property.toString();
        if (text == null) {
            return false;
        }
        var source = text.trim();
        if (source.contains("{{") || source.contains("{%")) {
            return true; // No RunContext is available during Bean Validation.
        }
        try {
            var value = Long.parseLong(source);
            return value >= min && value <= max;
        } catch (NumberFormatException error) {
            return false;
        }
    }
}
