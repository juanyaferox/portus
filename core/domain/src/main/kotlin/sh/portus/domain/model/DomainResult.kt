package sh.portus.domain.model

sealed interface DomainResult<out T, out E> {
    data class Success<out T>(val value: T) : DomainResult<T, Nothing>
    data class Failure<out E>(val error: E) : DomainResult<Nothing, E>

    val isSuccess: Boolean get() = this is Success
    val isFailure: Boolean get() = this is Failure

    fun getOrNull(): T? = (this as? Success)?.value
    fun errorOrNull(): E? = (this as? Failure)?.error

    companion object {
        fun <T> ok(value: T): DomainResult<T, Nothing> = Success(value)
        fun <E> err(error: E): DomainResult<Nothing, E> = Failure(error)
    }
}

inline fun <T, E, R> DomainResult<T, E>.map(transform: (T) -> R): DomainResult<R, E> = when (this) {
    is DomainResult.Success -> DomainResult.Success(transform(value))
    is DomainResult.Failure -> this
}

inline fun <T, E, R> DomainResult<T, E>.flatMap(
    transform: (T) -> DomainResult<R, E>,
): DomainResult<R, E> = when (this) {
    is DomainResult.Success -> transform(value)
    is DomainResult.Failure -> this
}

inline fun <T, E, F> DomainResult<T, E>.mapError(transform: (E) -> F): DomainResult<T, F> = when (this) {
    is DomainResult.Success -> this
    is DomainResult.Failure -> DomainResult.Failure(transform(error))
}

inline fun <T, E> DomainResult<T, E>.onSuccess(block: (T) -> Unit): DomainResult<T, E> {
    if (this is DomainResult.Success) block(value)
    return this
}

inline fun <T, E> DomainResult<T, E>.onFailure(block: (E) -> Unit): DomainResult<T, E> {
    if (this is DomainResult.Failure) block(error)
    return this
}

inline fun <T, E, R> DomainResult<T, E>.fold(
    onSuccess: (T) -> R,
    onFailure: (E) -> R,
): R = when (this) {
    is DomainResult.Success -> onSuccess(value)
    is DomainResult.Failure -> onFailure(error)
}
