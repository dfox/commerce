# #181. Validate with kotlin-functional-validation

**Status:** Proposed · Build

## Overview

`commerce-validation` is a small library of checks that return a `Result`, and kotlin-functional-validation (`io.dfox:functional-validation`, in `../kotlin-functional-validation`) grew out of it. The library has nearly every check we use, under the same names and shapes, so swapping it in would let us delete the module and point the docs at a library that explains the approach at length. The question is whether the swap reads as well in a teaching example as the code we have.

Most of it moves unchanged apart from the package, from `io.dfox.commerce.validation` to `io.dfox.validation`: `required`, `matches`, `notNegative`, `maxDecimalPlaces`, `maxWholeDigits`, `uuid`, `FieldInvalid`, `Field` and the typed `collect` overloads, which the library generates, so `CollectOverloads.kt` and its coverage exclusion go. Three errors are renamed: `MissingKey` to `KeyMissing`, `NoLanguage` to `LanguageMissing`, and `MalformedLanguageTag(tag)` to `InvalidLanguageTag(actual)`. The API's `FieldProblem` codes stay as they are, so the frontend doesn't change. `forField` becomes the library's `field(name, result)`.

The larger change is that we carry several errors as `List<ValidationError>`, with `ValidationErrors` and `asOneError()` to nest them, where the library has `Invalid`, which `collect` takes directly. So `asOneError()` goes, the factories that return `Result<_, List<ValidationError>>` return `Result<_, Invalid>`, and the service errors holding a list of errors (`AdminServiceError.InvalidProduct` and `InvalidAttribute`, `ProductFamilyServiceError.InvalidValues` and `InvalidProduct`, `InvalidProductFamilyText`) hold an `Invalid`. `ProductTranslations.of` and `AttributeNames.of`, which gather errors in a mutable list by hand, become a `collect`. `FieldProblem.toApi`'s recursion becomes `flatten()`, and `Routing.productFilter` tags its errors with `field("attribute", …)`.

Some of ours stays local. `money` is a domain rule, with its cap on digits and its scaling to the currency, so it becomes part of `Money.of`. The library's `languageTag` keeps extensions such as a calendar, which ours strips, so the two call sites add `stripExtensions()`.

## Acceptance criteria

- [ ] `commerce-validation` is gone, and nothing imports `io.dfox.commerce.validation`
- [ ] The API's `FieldProblem` codes are unchanged, so the frontend's code and tests don't change
- [ ] Each repeated language tag is still reported under its own field
- [ ] Lengths are still counted in code points
- [ ] `Money.of` checks a price's digits and scales it to the currency, and language tags still lose extensions such as a calendar
- [ ] No factory or service error carries a `List<ValidationError>`: they carry an `Invalid`
- [ ] `docs/design/domain.md#validation`, the diagram in `docs/design/errors.md`, `commerce-core/module.md` and the README's module table describe the library

## Steps

Steps marked *(by hand)* are done by the user, or in another repo, and not by the loop.

- [ ] *(by hand)* Add `uniqueKey` and its error to the library: a check that a key appears once among the keys, failing with the key, so each repeated language tag is reported under its own field as now
- [ ] *(by hand)* Propose making the library's `ValidationError` sealed, with an open subtype for users' own errors (see Decisions)
- [ ] Add `includeBuild("../kotlin-functional-validation")` to `settings.gradle.kts` and depend on `io.dfox:functional-validation` from `commerce-core` with `api`
- [ ] Move `commerce-core`, `commerce-http` and `commerce-messaging` onto the library, and their tests, which mostly change imports and `Err(listOf(…))` to `Err(Invalid(…))`
- [ ] Delete `commerce-validation`, from `settings.gradle.kts`, the README's module table and the coverage exclusion in `commerce-app/build.gradle.kts`
- [ ] Give Dokka an external link to the library's API docs, so `[ValidationError]` resolves
- [ ] Update `docs/design/domain.md#validation`, the diagram in `docs/design/errors.md` and `commerce-core/module.md`
- [ ] *(by hand)* Before keeping the swap, release 0.1.0 to Maven Central and replace the `includeBuild`, since CI has no copy of the library's repo
- [ ] Bump Kotlin to the library's version, 2.5.0, or build the library for 2.4

## Decisions

- *2026-12-15: try the swap with a temporary `includeBuild`, to see whether it's worth keeping, before releasing the library.*
- *2026-12-15: losing the sealed `ValidationError` is acceptable, as the cost of a library more general than this application. A subtype that brings back exhaustive matching would still be welcome: the library's own errors under a sealed `ValidationError`, with one open interface beneath it for users' errors, so a `when` lists each library error and one branch for the rest.*
- *2026-12-15: keep lengths counted in code points, as the library counts them, so an emoji is one character. The frontend doesn't check lengths itself: it shows the server's `MaxLengthExceeded`, which carries both counts. If it ever checks a length, it counts with `[...text].length`, not `text.length` or the `maxlength` attribute, which count UTF-16 units.*
- *2026-12-15: `uniqueKey` goes in the library rather than staying in commerce.*
