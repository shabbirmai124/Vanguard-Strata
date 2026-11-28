package io.vanguard.strata.contracts

/**
 * Strongly typed domain error hierarchy shared across client and server boundaries.
 */
sealed interface StrataError {
    val message: String

    data class Validation(
        val field: String,
        override val message: String
    ) : StrataError

    data class CryptographicTamper(
        val expectedHash: String,
        val actualHash: String,
        override val message: String
    ) : StrataError

    data class MediaIntegrity(
        val photoSha256: String,
        override val message: String
    ) : StrataError

    data class Conflict(
        override val message: String,
        val serverRecord: InspectionLedgerRecord
    ) : StrataError

    data class Unauthorized(
        override val message: String,
        val familyRevoked: Boolean = false
    ) : StrataError

    data class Forbidden(
        val requiredRole: UserRole,
        override val message: String
    ) : StrataError

    data class NetworkUnavailable(
        override val message: String
    ) : StrataError

    data class ServerFailure(
        val statusCode: Int,
        override val message: String
    ) : StrataError

    data class StorageFailure(
        val operation: String,
        override val message: String
    ) : StrataError

    data class NotFound(
        val entity: String,
        val identifier: String,
        override val message: String = "$entity '$identifier' was not found"
    ) : StrataError
}

/**
 * Functional result wrapper preventing raw exceptions from crossing repository boundaries.
 */
sealed interface StrataResult<out D, out E : StrataError> {
    data class Success<out D>(val data: D) : StrataResult<D, Nothing>
    data class Failure<out E : StrataError>(val error: E) : StrataResult<Nothing, E>
}

inline fun <D, E : StrataError, R> StrataResult<D, E>.map(transform: (D) -> R): StrataResult<R, E> =
    when (this) {
        is StrataResult.Success -> StrataResult.Success(transform(data))
        is StrataResult.Failure -> this
    }

inline fun <D, E : StrataError, F : StrataError> StrataResult<D, E>.mapError(
    transform: (E) -> F
): StrataResult<D, F> = when (this) {
    is StrataResult.Success -> this
    is StrataResult.Failure -> StrataResult.Failure(transform(error))
}

inline fun <D, E : StrataError, R> StrataResult<D, E>.flatMap(
    transform: (D) -> StrataResult<R, @UnsafeVariance E>
): StrataResult<R, E> = when (this) {
    is StrataResult.Success -> transform(data)
    is StrataResult.Failure -> this
}

fun <D, E : StrataError> StrataResult<D, E>.getOrNull(): D? = when (this) {
    is StrataResult.Success -> data
    is StrataResult.Failure -> null
}

inline fun <D, E : StrataError, R> StrataResult<D, E>.fold(
    onSuccess: (D) -> R,
    onFailure: (E) -> R
): R = when (this) {
    is StrataResult.Success -> onSuccess(data)
    is StrataResult.Failure -> onFailure(error)
}
