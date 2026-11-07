package io.dfox.commerce.validation


import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.get
import com.github.michaelbull.result.getError
import kotlin.to

/** Each of several errors from one check, as [ValidationErrors] holds them, is reported on its own */
fun <T, R>collect(
    results: List<Result<T, ValidationError>>,
    collector: (parameters: List<T>) -> R
): Result<R, List<ValidationError>> {
    val (params, errors) = results.fold(mutableListOf<T>() to mutableListOf<ValidationError>()) { acc, result ->
        val (params, errors) = acc
        if (result.isOk) {
            params.add(result.get()!!)
        } else {
            when (val error = result.getError()!!) {
                is ValidationErrors -> errors.addAll(error.errors)
                else -> errors.add(error)
            }
        }
        acc
    }
    return if (errors.isEmpty()) {
        Ok(collector(params))
    }
    else {
        Err(errors.toList())
    }
}

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    collector: (r1: R1, r2: R2) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>
    )) { params ->
        collector(params[0] as R1, params[1] as R2)
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    r14: Result<R14, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13, r14: R14) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>,
        r14 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13,
            params[13] as R14
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14, R15, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    r14: Result<R14, ValidationError>,
    r15: Result<R15, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13, r14: R14, r15: R15) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>,
        r14 as Result<Any, ValidationError>,
        r15 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13,
            params[13] as R14,
            params[14] as R15
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14, R15, R16, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    r14: Result<R14, ValidationError>,
    r15: Result<R15, ValidationError>,
    r16: Result<R16, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13, r14: R14, r15: R15, r16: R16) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>,
        r14 as Result<Any, ValidationError>,
        r15 as Result<Any, ValidationError>,
        r16 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13,
            params[13] as R14,
            params[14] as R15,
            params[15] as R16
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14, R15, R16, R17, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    r14: Result<R14, ValidationError>,
    r15: Result<R15, ValidationError>,
    r16: Result<R16, ValidationError>,
    r17: Result<R17, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13, r14: R14, r15: R15, r16: R16, r17: R17) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>,
        r14 as Result<Any, ValidationError>,
        r15 as Result<Any, ValidationError>,
        r16 as Result<Any, ValidationError>,
        r17 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13,
            params[13] as R14,
            params[14] as R15,
            params[15] as R16,
            params[16] as R17
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14, R15, R16, R17, R18, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    r14: Result<R14, ValidationError>,
    r15: Result<R15, ValidationError>,
    r16: Result<R16, ValidationError>,
    r17: Result<R17, ValidationError>,
    r18: Result<R18, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13, r14: R14, r15: R15, r16: R16, r17: R17, r18: R18) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>,
        r14 as Result<Any, ValidationError>,
        r15 as Result<Any, ValidationError>,
        r16 as Result<Any, ValidationError>,
        r17 as Result<Any, ValidationError>,
        r18 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13,
            params[13] as R14,
            params[14] as R15,
            params[15] as R16,
            params[16] as R17,
            params[17] as R18
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14, R15, R16, R17, R18, R19, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    r14: Result<R14, ValidationError>,
    r15: Result<R15, ValidationError>,
    r16: Result<R16, ValidationError>,
    r17: Result<R17, ValidationError>,
    r18: Result<R18, ValidationError>,
    r19: Result<R19, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13, r14: R14, r15: R15, r16: R16, r17: R17, r18: R18, r19: R19) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>,
        r14 as Result<Any, ValidationError>,
        r15 as Result<Any, ValidationError>,
        r16 as Result<Any, ValidationError>,
        r17 as Result<Any, ValidationError>,
        r18 as Result<Any, ValidationError>,
        r19 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13,
            params[13] as R14,
            params[14] as R15,
            params[15] as R16,
            params[16] as R17,
            params[17] as R18,
            params[18] as R19
        )
    }

@Suppress("UNCHECKED_CAST")
fun <R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14, R15, R16, R17, R18, R19, R20, R>collect(
    r1: Result<R1, ValidationError>,
    r2: Result<R2, ValidationError>,
    r3: Result<R3, ValidationError>,
    r4: Result<R4, ValidationError>,
    r5: Result<R5, ValidationError>,
    r6: Result<R6, ValidationError>,
    r7: Result<R7, ValidationError>,
    r8: Result<R8, ValidationError>,
    r9: Result<R9, ValidationError>,
    r10: Result<R10, ValidationError>,
    r11: Result<R11, ValidationError>,
    r12: Result<R12, ValidationError>,
    r13: Result<R13, ValidationError>,
    r14: Result<R14, ValidationError>,
    r15: Result<R15, ValidationError>,
    r16: Result<R16, ValidationError>,
    r17: Result<R17, ValidationError>,
    r18: Result<R18, ValidationError>,
    r19: Result<R19, ValidationError>,
    r20: Result<R20, ValidationError>,
    collector: (r1: R1, r2: R2, r3: R3, r4: R4, r5: R5, r6: R6, r7: R7, r8: R8, r9: R9, r10: R10, r11: R11, r12: R12, r13: R13, r14: R14, r15: R15, r16: R16, r17: R17, r18: R18, r19: R19, r20: R20) -> R
): Result<R, List<ValidationError>> =
    collect(listOf(
        r1 as Result<Any, ValidationError>,
        r2 as Result<Any, ValidationError>,
        r3 as Result<Any, ValidationError>,
        r4 as Result<Any, ValidationError>,
        r5 as Result<Any, ValidationError>,
        r6 as Result<Any, ValidationError>,
        r7 as Result<Any, ValidationError>,
        r8 as Result<Any, ValidationError>,
        r9 as Result<Any, ValidationError>,
        r10 as Result<Any, ValidationError>,
        r11 as Result<Any, ValidationError>,
        r12 as Result<Any, ValidationError>,
        r13 as Result<Any, ValidationError>,
        r14 as Result<Any, ValidationError>,
        r15 as Result<Any, ValidationError>,
        r16 as Result<Any, ValidationError>,
        r17 as Result<Any, ValidationError>,
        r18 as Result<Any, ValidationError>,
        r19 as Result<Any, ValidationError>,
        r20 as Result<Any, ValidationError>
    )) { params ->
        collector(
            params[0] as R1,
            params[1] as R2,
            params[2] as R3,
            params[3] as R4,
            params[4] as R5,
            params[5] as R6,
            params[6] as R7,
            params[7] as R8,
            params[8] as R9,
            params[9] as R10,
            params[10] as R11,
            params[11] as R12,
            params[12] as R13,
            params[13] as R14,
            params[14] as R15,
            params[15] as R16,
            params[16] as R17,
            params[17] as R18,
            params[18] as R19,
            params[19] as R20
        )
    }
