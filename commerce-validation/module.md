# Module commerce-validation

Validation functions that return a `Result`, and the errors they return. Every value object's factory is built from them, as `Sku.of` is, and `collect` reports every problem with multi-field input at once. It depends on nothing but `kotlin-result`, so the domain can use it without taking in anything else.

# Package io.dfox.commerce.validation

Each check takes a value and returns it, sometimes cleaned up, or the [ValidationError] that says what's wrong with it. Checks are chained with `andThen` to make a value object's factory, as `Sku.of` does, and `collect` runs a factory's checks together, so every problem is reported at once.
