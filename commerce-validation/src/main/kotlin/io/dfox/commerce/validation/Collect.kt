package io.dfox.commerce.validation

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.onOk

/**
 * Runs several checks and reports every problem they find at once, rather than only the first, so
 * someone filling in a form sees everything to fix. Each of several errors from one check, as
 * [ValidationErrors] holds them, is reported on its own.
 *
 * @param results the checks, each of one value
 * @param collector makes the result from the checks' values, in the order of [results]
 * @return what [collector] makes, if every check passed, or every error the checks found
 */
fun <T, R> collect(
    results: List<Result<T, ValidationError>>,
    collector: (parameters: List<T>) -> R
): Result<R, List<ValidationError>> {
    val params = mutableListOf<T>()
    val errors = mutableListOf<ValidationError>()
    results.forEach { result ->
        result
            .onOk { value -> params.add(value) }
            .onErr { error ->
                when (error) {
                    is ValidationErrors -> errors.addAll(error.errors)
                    else -> errors.add(error)
                }
            }
    }
    return if (errors.isEmpty()) {
        Ok(collector(params))
    }
    else {
        Err(errors.toList())
    }
}
